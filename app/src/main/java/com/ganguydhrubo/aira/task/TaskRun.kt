package com.ganguydhrubo.aira.task

import android.graphics.Bitmap
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.ganguydhrubo.aira.BuildConfig
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.browser.UserBrowser
import com.ganguydhrubo.aira.cap.phone.PhoneServices
import com.ganguydhrubo.aira.cap.phone.display.AgentDisplay
import com.ganguydhrubo.aira.cap.phone.display.PhoneViewport
import com.ganguydhrubo.aira.cap.phone.display.PipInput
import com.ganguydhrubo.aira.cap.phone.display.phoneViewport
import com.ganguydhrubo.aira.cap.sandbox.AndroidSandbox
import com.ganguydhrubo.aira.cap.sandbox.SandboxDirs
import com.ganguydhrubo.aira.cap.sandbox.SandboxState
import com.ganguydhrubo.aira.cap.sandbox.WorkspaceKey
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.chat.SharedFile
import com.ganguydhrubo.aira.chat.WorkspaceResolver
import com.ganguydhrubo.aira.core.action.ConfirmChoice
import com.ganguydhrubo.aira.core.agent.AgentLoop
import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.JudgedOutcome
import com.ganguydhrubo.aira.core.agent.LearnGate
import com.ganguydhrubo.aira.core.agent.NoticeTurn
import com.ganguydhrubo.aira.core.agent.OutcomeJudge
import com.ganguydhrubo.aira.core.agent.RunOutcome
import com.ganguydhrubo.aira.core.agent.StopSummary
import com.ganguydhrubo.aira.core.agent.TaskStages
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import com.ganguydhrubo.aira.core.run.ChildAgentRunner
import com.ganguydhrubo.aira.core.model.ModelSession
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.record.RunSink
import com.ganguydhrubo.aira.core.run.ResourceScope
import com.ganguydhrubo.aira.core.run.ChannelPeer
import com.ganguydhrubo.aira.core.run.Delivery
import com.ganguydhrubo.aira.core.run.RunInbox
import com.ganguydhrubo.aira.core.run.RunOrigin
import com.ganguydhrubo.aira.core.run.RunProvenance
import com.ganguydhrubo.aira.core.model.usage.DeepSeekPriceCache
import com.ganguydhrubo.aira.core.model.usage.RunUsageTally
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.memory.MemoryRuntime
import com.ganguydhrubo.aira.record.RunHandle
import com.ganguydhrubo.aira.record.RunStore
import com.ganguydhrubo.aira.knowledge.FileRouteStore
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.settings.ProviderStore
import com.ganguydhrubo.aira.settings.RunApproval
import com.ganguydhrubo.aira.settings.imageModel
import com.ganguydhrubo.aira.settings.ttsModel
import com.ganguydhrubo.aira.settings.videoModel
import com.ganguydhrubo.aira.takeover.Takeover
import com.ganguydhrubo.aira.voice.model.settingsProtocol
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Routing of sound restore on the overlay: only a takeover that really hands the app to the user is handled; the takeover target exists from the moment the task starts running,
 * so it must not return early just because it is non-null. Waiting for takeover, web takeover or having no takeover target all fall to the ordinary phone audio path.
 */
internal fun restorePipSound(takeover: Takeover?, restorePhone: () -> Unit) {
    if (takeover?.unmute() != true) restorePhone()
}

/** Routing of re-muting on the overlay, with the same conditions as [restorePipSound]. */
internal fun mutePipSound(takeover: Takeover?, mutePhone: () -> Unit) {
    if (takeover?.muteBack() != true) mutePhone()
}

/** Resolve file-transcription exposure when phone tools are assembled; a stale voice selection only removes this tool. */
internal fun taskTranscribePort(
    origin: RunOrigin,
    stt: com.ganguydhrubo.aira.voice.model.SttSelectionController,
    legacyPort: () -> com.ganguydhrubo.aira.core.cap.transcribe.TranscribePort?,
    migratedPort: () -> com.ganguydhrubo.aira.core.cap.transcribe.TranscribePort,
): com.ganguydhrubo.aira.core.cap.transcribe.TranscribePort? {
    if (origin != RunOrigin.Ui) return null
    if (!stt.migrated) return legacyPort()
    return try {
        if (stt.batchModel() == null) null else migratedPort()
    } catch (_: com.ganguydhrubo.aira.voice.model.VoiceModelError) {
        null
    }
}

private val deepSeekPrices by lazy { DeepSeekPriceCache(ProviderStore.modelHttp) }

/**
 * All the state of one task: virtual screen, loop, gate, takeover, mute, watching. [TaskService] manages only the service lifecycle, intent dispatch and notifications.
 * This task's own flows are written synchronously to the service's outward flows only when it is the "displayed" task ([service.taskState.shownRun]);
 * writes from other tasks (when running in parallel), or from an old task replaced by a new one, land only in their own copy and do not overwrite the displayed one.
 * [scope] is the service's scope: side coroutines hang under it, are not cancelled together with the task coroutine, and are cancelled by [execute] at wrap-up.
 * [slot] decides its notification ID and button request codes; when [parallel] is true (switch parallelTasks) it checks, before opening an app, whether another task is using it.
 */
class TaskRun(
    val conversationId: String,
    val goal: String,
    internal val service: TaskService,
    private val scope: CoroutineScope,
    val slot: Int = 0,
    val parallel: Boolean = false,
) : ScreenControl {
    override val manualControl = com.ganguydhrubo.aira.core.run.ManualControl()
    internal data class ManualTarget(val port: com.ganguydhrubo.aira.core.screen.uistate.ScreenPort, val identity: String, val width: Int, val height: Int, val inputWidth: Int, val inputHeight: Int)
    private var manualTarget: ManualTarget? = null
    internal var manualTargetNow: (suspend () -> ManualTarget?)? = null

    /** Takeover only for the actual picture currently running; when there is already a home screen takeover or no picture, input is not opened. */
    override suspend fun beginScreenControl(): Boolean {
        if (stopPressed || job?.isActive != true || !manualControl.begin()) return false
        return try {
            val target = manualTargetNow?.invoke()
            if (target == null) { manualControl.end(); false }
            else { manualTarget = target; loop?.state?.value?.let(::publish); true }
        } catch (e: CancellationException) { withContext(NonCancellable) { manualControl.end() }; throw e }
        catch (_: Exception) { manualControl.end(); false }
    }

    private suspend fun endScreenControl() {
        manualTarget = null
        manualControl.end()
        loop?.state?.value?.let(::publish)
    }

    override suspend fun continueAfterScreenControl() {
        val waitingTakeover = takeover?.stage?.value == Takeover.Stage.Waiting
        endScreenControl()
        if (waitingTakeover) takeover?.handBack()
    }

    private suspend fun manualInput(width: Int, height: Int, act: suspend (ManualTarget) -> com.ganguydhrubo.aira.core.screen.uistate.ActionResult): Boolean {
        val version = manualControl.version
        return manualControl.userInput {
            if (manualControl.version != version) return@userInput false
            val current = manualTargetNow?.invoke() ?: return@userInput false
            val target = manualTarget ?: return@userInput false
            if (target.identity != current.identity || width != current.width || height != current.height ||
                target.width != width || target.height != height || target.inputWidth != current.inputWidth || target.inputHeight != current.inputHeight) return@userInput false
            try { target.port.checkAppAccess(); act(target) is com.ganguydhrubo.aira.core.screen.uistate.ActionResult.Ok }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { false }
        } ?: false
    }

    @Volatile internal var activePhoneDisplay: AgentDisplay? = null
    private var appliedViewport: Pair<Int, PhoneViewport>? = null

    override suspend fun resizeScreen(width: Int, height: Int): Boolean {
        if (width < 64 || height < 64 || job?.isActive != true) return false
        // The web's phone/desktop viewport is managed by the browser itself; here the background phone screen is adjusted.
        if (runState._webOpen.value) return false
        val display = activePhoneDisplay ?: return false
        val viewport = phoneViewport(width, height, service.resources.displayMetrics.densityDpi)
        if (appliedViewport == (display.displayId to viewport)) return true
        return manualControl.reconfigure {
            withContext(NonCancellable) {
                if (runState._webOpen.value || job?.isActive != true || activePhoneDisplay !== display || takeover?.handedOver == true) return@withContext false
                if (!display.resize(viewport.width, viewport.height, viewport.dpi)) return@withContext false
                appliedViewport = display.displayId to viewport
                manualTarget = manualTarget?.takeIf { it.identity == "phone:${display.displayId}" }?.copy(
                    width = display.previewWidth, height = display.previewHeight, inputWidth = display.width, inputHeight = display.height)
                // Before the first frame of the new Surface, input on the old picture is not accepted; the task is still on the same displayId.
                withTimeoutOrNull(2_000) { display.frames.filterNotNull().first() }
                true
            }
        }
    }

    override suspend fun touchScreen(width: Int, height: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long, swipe: Boolean): Boolean {
        if (width <= 0 || height <= 0 || x1 !in 0 until width || x2 !in 0 until width || y1 !in 0 until height || y2 !in 0 until height) return false
        return manualInput(width, height) { target ->
            val start = controlPoint(x1, y1, width, height, target.inputWidth, target.inputHeight)
            val end = controlPoint(x2, y2, width, height, target.inputWidth, target.inputHeight)
            if (swipe) target.port.swipe(start.first, start.second, end.first, end.second, durationMs.coerceIn(50, 2_000))
            else target.port.tapXY(start.first, start.second)
        }
    }

    override suspend fun screenBack(width: Int, height: Int) = manualInput(width, height) { it.port.back() }
    override suspend fun screenText(width: Int, height: Int, text: String) = manualInput(width, height) { it.port.typeText(null, null, text) }
    internal val chipStages = TaskStages {
        try { service.refreshNotifications(this) } catch (e: RuntimeException) {
            // The action already ran. A notification failure must never turn it into a failed tool call.
            Log.w(TAG, "could not refresh stage notification", e)
        }
    }
    internal var provenance = RunProvenance()
    internal var triggerWindowKey: String? = null
    internal var triggerActionGoal: String? = null
    /** The original text of the condition the user wrote when a condition check runs; the conversation and notifications show it, and do not show the generated check target [goal]. */
    internal var triggerCondition: String? = null
    internal var triggerThreadId: String? = null
    internal var mcpExternalId: String? = null
    internal var workflowAttemptId: String? = null
    /** The supplementary note attached when the foreground assigns work; as it enters the task context it is Aira's note, not the user's verbatim words. Null if there is none. */
    internal var brief: String? = null
    internal var channelPeer: ChannelPeer? = null
    internal var channelMessageId: String? = null
    /** The time at which the main loop gave its outcome; the time between it and the result actually being sent is used to locate channel return delay. */
    @Volatile internal var resultReadyAtMs = 0L
        private set
    internal val conditionCheck get() = triggerActionGoal != null
    @Volatile internal var children: ChildAgentRunner? = null
    /** The external MCP server connected in this task; the session is closed when it ends. */
    @Volatile internal var mcpConnections: com.ganguydhrubo.aira.settings.McpConnections? = null

    /**
     * All external MCP endpoints connected in this task, handed to toolDispatcher as this one set. When other sources (later extensions, etc.) also provide such endpoints, they are added here,
     * without adding another parameter to toolDispatcher; whatever each source connects must belong to the task's ResourceScope and be closed together at wrap-up.
     */
    internal fun mcpEndpoints(): List<com.ganguydhrubo.aira.core.cap.mcp.McpConnection> = buildList {
        mcpConnections?.let { addAll(it.connections) }
    }
    /** The sandbox workspace used by this task (conversations in the same project share `p:<projectId>`, and the others keep the conversation workspace). */
    internal val workspaceKey: WorkspaceKey by lazy { WorkspaceResolver.resolveFor(service, conversationId) }

    /** Its own copy; when displayed it is written synchronously to the service's outward copy. At [show] the whole copy is copied over. */
    /** The switches for the model source, evaluation hooks and screen picture given by the app. */
    internal val env = TaskEnvironment.of(service)
    /** The outward session ID of this conversation: the models built in this run (main, light, vision, and side calls such as verification, intent judgement and the stop account) all use it. */
    internal val session = ModelSession.of(conversationId)
    /** Built once at the start of execute; main/light/vision, fallback and failure hints all read only this one. */
    @Volatile internal var modelSnapshot: TaskModelSnapshot? = null
        private set
    /** The phone service given by the app (shared shell connection, the "go to settings" hint), memory, experience routes, and recovery after an abnormal exit. */
    internal val phoneServices = PhoneServices.of(service)
    internal val memoryRuntime = MemoryRuntime.of(service)
    internal val routeStore = FileRouteStore.shared(service)
    internal val recovery = TaskRecovery.of(service)

    /** The UI-visible state of this task (14 Mirrored state flows + publish lock + end flag). */
    internal val runState = TaskRunState(service, conversationId, env) { service.taskState.shownRun === this }

    /** Mute and other restore records are separated by it, and each task records its own. */
    override val key: String = UUID.randomUUID().toString()
    internal val inbox = RunInbox()
    /** Sending, receiving, destination and withdrawal of steers. */
    private val steerCoordinator = SteerCoordinator(
        service, conversationId, runState, inbox,
        loop = { loop }, stopPressed = { stopPressed }, mcpExternalId = { mcpExternalId },
    )
    /** Lifecycle control and user interaction (cancel, takeover, Q&A, confirmation, wrap-up). */
    private val runControl = TaskRunControl(
        service, conversationId, scope, runState, inbox,
        loop = { loop }, gate = { gate }, takeover = { takeover },
        children = { children }, job = { job },
        cancelRequested = { cancelRequested }, setCancelRequested = { cancelRequested = it },
        shownRef = { service.taskState.shownRun === this },
        publish = ::publish,
        key = key,
        setStopPressed = { stopPressed = it },
    )
    /** Account and learning after wrap-up. */
    private val runTeardown = RunTeardown(
        service, conversationId, goal, runState,
        kit = { kit }, env = env, memoryRuntime = memoryRuntime, snapshot = { modelSnapshot },
        routeStore = routeStore,
        workflowAttemptId = { workflowAttemptId }, noticeTainted = { noticeTainted }, provenance = { provenance },
    )
    /** Phone-side runtime (overlay sound, mute, target watching, browser page touch pause). */
    internal val phoneRuntime = PhoneRuntime(
        service, conversationId, scope, runState,
        publish = ::publish,
        phone = { phone }, takeover = { takeover }, gate = { gate },
        handoverRef = { handoverRef }, sideScope = { sideScope }, sandbox = { sandbox },
        setMuteFailedFor = { muteFailedFor = it },
        workspaceKey = { workspaceKey },
    )

    val state: StateFlow<TaskState> get() = runState.state
    val runId: StateFlow<String?> get() = runState.runId
    /** Files exported by this task; saved into the conversation with this turn when it ends. */
    val sharedFiles: StateFlow<List<SharedFile>> get() = runState.sharedFiles
    /** Audio generated by this task and left in the workspace; saved into the conversation with this turn when it ends. */
    val audios: StateFlow<List<com.ganguydhrubo.aira.core.chat.GeneratedAudio>> get() = runState.audios
    /** Images generated by this task and left in the workspace; saved into the conversation with this turn when it ends. */
    val photos: StateFlow<List<com.ganguydhrubo.aira.core.chat.GeneratedPhoto>> get() = runState.photos
    val videos: StateFlow<List<com.ganguydhrubo.aira.core.chat.GeneratedVideo>> get() = runState.videos
    val takeoverStage: StateFlow<Takeover.Stage> get() = runState.takeoverStage
    val frames: StateFlow<Bitmap?> get() = runState.frames
    /** The personal assistant's thumbnail takes only the phone picture this task is permitted to show. */
    val phoneFrames: StateFlow<Bitmap?> get() = runState.phoneFrames
    /** The activity of this task so far (what was actually done); the floating capsule's card is taken per task, not only from the displayed one. */
    val activities: StateFlow<List<RunEvent.Activity>> get() = runState.activities
    /** Virtual screen ID of this task; the screen is built only when a system command, an event tool or the first app open is used, and it is -1 before that and after release. */
    val displayId: StateFlow<Int> get() = runState.displayId
    /** Direct operation port of this task's small window; present only once the screen is built, and back to null after release. */
    val pipInput: StateFlow<PipInput?> get() = runState.pipInput
    /** Whether the user has restored the sound of this task's small-window target; the UI uses it to show the button as "Restore sound" or "Mute". */
    val pipSoundOn: StateFlow<Boolean> get() = runState.pipSoundOn
    /** Whether the built-in browser is in use right now (the tool's surface is the web); false when not used or after the task ends. */
    val webOpen: StateFlow<Boolean> get() = runState.webOpen
    /** The steers inserted while this task runs and where they went; the floating capsule's conversation card is taken per task. */
    val steers: StateFlow<List<SteerNote>> get() = runState.steers

    /** Make the UI show this task: become the displayed task, and copy its own items to the service's outward flows. */
    fun show() = synchronized(service.taskState.shownLock) {
        service.taskState.shownRun = this
        runState.copyOut()
    }

    /** The coroutine that runs [execute], filled in after the service starts it. */
    @Volatile var job: Job? = null
        internal set(v) {
            field = v
            if (cancelRequested) v?.cancel()
        }
    @Volatile private var cancelRequested = false
    /** The user tapped stop: steers not yet handed to the model are voided together, and not treated as the next thing. */
    @Volatile internal var stopPressed = false
    @Volatile internal var loop: AgentLoop? = null
    val activeAsk: Delivery.Ask? get() = runControl.activeAsk
    @Volatile internal var gate: TaskGate? = null
    @Volatile var takeover: Takeover? = null
        internal set
    @Volatile var muteFailedFor: String? = null
        private set
    @Volatile private var awake: KeepAwake? = null
    /**
     * When tasks are still queued at wrap-up: first take a screen lock on behalf of the successor and then release its own; the service hands it to the one released, and that one releases it after it starts running and takes its own share;
     * if there is no successor, or it ended without starting, the service releases it. Otherwise, releasing here would turn the screen off on the spot if it is already past the system's screen-off time,
     * and the successor's taking of the lock cannot light the screen, so it would stop at waiting for unlock as soon as it starts. Releasing twice does not count extra (see [SharedWakeLock]).
     */
    @Volatile internal var wakeHandoff: WakeLockPort? = null
    /** The shell process is gone, and the virtual screen and the apps on it are gone with it; the task cannot carry on. */
    @Volatile var shellDied = false
        internal set
    /** The connected phone side; the overlay's sound restore uses it to find the current target app, and it is cleared at wrap-up. */
    @Volatile internal var phone: PhoneSide? = null
    fun cancel() {
        runControl.cancel()
        if (manualControl.state.value != com.ganguydhrubo.aira.core.run.ManualControl.State.Automatic) {
            scope.launch { manualControl.close() }
        }
    }

    fun resume() {
        if (manualControl.state.value == com.ganguydhrubo.aira.core.run.ManualControl.State.Manual) {
            scope.launch { continueAfterScreenControl() }
            return
        }
        runControl.resume()
    }
    private fun takeoverAction(action: suspend (Takeover) -> Boolean) {
        val current = takeover ?: return
        scope.launch {
            manualControl.end {
                action(current).also { if (it) manualTarget = null }
            }
        }
    }

    fun takeOver(waitKey: Int?) = takeoverAction { it.handOver(waitKey) }
    fun handBack(waitKey: Int?) = takeoverAction { it.handBack(waitKey) }
    fun finishedMyself(waitKey: Int?) = takeoverAction { it.finishedMyself(waitKey) }
    fun skip(waitKey: Int?) = takeoverAction { it.skip(waitKey) }
    fun putAside(waitKey: Int?) = takeoverAction { it.putAside(waitKey) }

    /** Sound switch on the overlay: if sound was restored, pressing again mutes it back; if not, pressing once restores it (repeated taps retry the real action); does nothing when there is no phone side or target app. */
    fun togglePipSound() = phoneRuntime.togglePipSound()

    /** Answer a question; when it is no longer waiting (answered after the timeout, or already answered) call [tooLate] to tell the user this answer was not used. */
    fun answer(text: String, tooLate: () -> Unit) = runControl.answer(text, tooLate)

    /** The channel has already checked the question ID; it is still answered through the same inbox, so as not to bypass the run lifecycle. */
    suspend fun answerFromChannel(text: String, askId: String): Boolean = runControl.answerFromChannel(text, askId)

    /** A new instruction replaces an ordinary question not yet answered; the old task wraps up as cancelled, and the queued new instruction then runs. */
    fun cancelAsk(askId: String): Boolean = runControl.cancelAsk(askId)

    /** A new verbatim message in the same conversation while a task is running is handed to the next model step; during the preparation stage it is also queued in the Inbox first. */
    fun steer(text: String, messageId: String = UUID.randomUUID().toString()) = steerCoordinator.steer(text, messageId)

    /** A remote append belongs only to the current task; it is mutually exclusive with state publishing, and the inbox then atomically checks whether the task has already ended/been cancelled. */
    fun steerRemote(text: String): String? = steerCoordinator.steerRemote(text)

    /** Withdraw a message inserted on the phone that the model has not taken yet; returns false if it was already taken, the task has finished, or it was appended from the computer (the inbox refuses), and the destination is unchanged. */
    fun withdrawSteer(messageId: String): Boolean = steerCoordinator.withdrawSteer(messageId)

    /** A steer from the phone can turn into the next task; a remote steer can only be used for the current task, and any not consumed are voided, without changing the source or permissions. */
    fun handoffUnconsumed(cancelled: Boolean = stopPressed) = steerCoordinator.handoffUnconsumed(cancelled)

    /** The capability groups (phone, web, sandbox) this task really used; recorded into this turn, and expanded in advance at the start of the next turn. */
    @Volatile var usedGroups: List<String> = emptyList()
        private set

    fun joinedSteers(): List<String> = steerCoordinator.joinedSteers()

    /** One-to-one with [joinedSteers]: the part of the reply each steer cut off, or an empty string if it cut off nothing. */
    fun joinedInterrupted(): List<String> = steerCoordinator.joinedInterrupted()

    /** One-to-one with [joinedSteers]: the part of the reply already finished before each steer was handed to the model, or an empty string if none. */
    fun joinedFinished(): List<String> = steerCoordinator.joinedFinished()

    /** The two things the UI follows in run events: what was actually done, and the steers already handed to the model. */
    internal val liveEvents = object : RunSink {
        override fun event(e: RunEvent) {
            when {
                e is RunEvent.Activity -> synchronized(service.taskState.shownLock) {
                    val n = synchronized(runState.activityLog) { runState.activityLog += e; runState.activityLog.size }
                    runState._activities.value = runState.logView(n)
                }
                e is RunEvent.State && e.name == "reply_interrupted" -> steerCoordinator.onInterrupted(e.detail)
                e is RunEvent.State && e.name == "reply_finished_before_steer" -> steerCoordinator.onFinished(e.detail)
                e is RunEvent.State && e.name == "steer_received" -> steerCoordinator.onSteerReceived(e.detail)
            }
        }
    }

    /** The buttons of notifications and cards both carry the declaration [key] they belong to; a tap on an old notification or card that has been replaced does not count. */
    fun confirm(choice: ConfirmChoice, key: Int?) = runControl.confirm(choice, key)

    /**
     * The task's terminal state: written only after [execute] wraps up, not through [publish]. Whether or not the displayed one is itself, first record this run's ID
     * under its own conversation ([TaskService.endedRunIds]), which the UI takes by conversation when it receives the ended state; when displayed it also writes [TaskService.endedRunId].
     */
    fun end(end: TaskState) = runControl.end(end)

    /** Queued because it is over the parallel limit; [dequeue] when released to start running. */
    fun queue(position: Int) = runControl.queue(position)
    fun dequeue() = runControl.dequeue()

    /** This task's sandbox: one per task (the export quota is counted per task), and the workspace is this conversation's. */
    internal val sandbox by lazy { AndroidSandbox(service, SandboxState.get(service), onShared = ::addShared) }

    internal val audioSettings by lazy { com.ganguydhrubo.aira.settings.VoiceSettings.get(service) }

    /** A task that has not migrated keeps its original one-time port decision; only the directory choice after migration needs dynamic refresh. */
    private val legacyTranscribePort by lazy {
        val voiceModels = com.ganguydhrubo.aira.voice.model.VoiceModelEnvironment.get(service)
        val choice = com.ganguydhrubo.aira.voice.SpeechSettings.get(service).choice.value as? com.ganguydhrubo.aira.voice.SpeechChoice.Provider
            ?: return@lazy null
        ProviderStore.get(service).provider(choice.providerId) ?: return@lazy null
        com.ganguydhrubo.aira.media.AndroidTranscribePort(service, conversationId, choice, voiceModels.stt) { workspaceKey }
    }

    /** The transcription port after migration: both the directory and execution follow the current batch STT, and when the configuration becomes invalid only the transcription tool becomes unavailable. */
    internal val transcribePort: com.ganguydhrubo.aira.core.cap.transcribe.TranscribePort?
        get() {
            if (provenance.origin != RunOrigin.Ui) return null
            val voiceModels = com.ganguydhrubo.aira.voice.model.VoiceModelEnvironment.get(service)
            return taskTranscribePort(
                provenance.origin,
                voiceModels.stt,
                legacyPort = { legacyTranscribePort },
                migratedPort = {
                    com.ganguydhrubo.aira.media.AndroidTranscribePort(service, conversationId, null, voiceModels.stt) { workspaceKey }
                },
            )
        }

    /**
     * This task's audio port: built only when the user has configured and turned on a sound model and this is a task started on the phone.
     * Schedules, remote, subtasks and condition checks do not have it, so the audio tools are not sent to the model either.
     */
    internal val imageSettings by lazy { com.ganguydhrubo.aira.settings.ImageModelSettings.get(service) }

    /** This task's image port: built only when the user has configured and turned on an image model and this is a task started on the phone. */
    internal val imagePort by lazy {
        val state = imageSettings.state.value
        val choice = state.choice
        if (!state.enabled || choice == null || provenance.origin != RunOrigin.Ui) null
        else imageSettings.capabilities()?.let { caps ->
            com.ganguydhrubo.aira.settings.ProviderStore.get(service).imageModel(choice, caps)?.let { model ->
                com.ganguydhrubo.aira.media.AndroidImagePort(service, conversationId, model, caps, onGenerated = runState::addPhoto, onSaved = runState::addSaved)
            }
        }
    }

    /** Copy an image in the workspace to a content URI other apps can read (for sharing); null when out of bounds, not an image, or too large. */
    internal suspend fun shareWorkspaceImage(path: String): com.ganguydhrubo.aira.media.ShareableFile? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val trimmed = path.trim()
        val prefix = com.ganguydhrubo.aira.core.workspace.SandboxPaths.WORKSPACE + "/"
        if (!trimmed.startsWith(prefix)) return@withContext null
        val rel = trimmed.removePrefix(prefix)
        if (rel.isEmpty() || rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return@withContext null
        val dirs = com.ganguydhrubo.aira.cap.sandbox.SandboxDirs(service)
        val bytes = dirs.tree.shared {
            dirs.gate.openRead(dirs.workspace(com.ganguydhrubo.aira.chat.WorkspaceResolver.resolveFor(service, conversationId)), rel).use { g ->
                if (g.size > 20L * 1024 * 1024) null else g.read(0, g.size.toInt())
            }
        } ?: return@withContext null
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        val mime = opts.outMimeType?.takeIf { it.startsWith("image/") } ?: return@withContext null
        com.ganguydhrubo.aira.media.ShareFileExporter(service).save(bytes, mime, trimmed.substringAfterLast('/'))
    }

    /**
     * Copy a video in the workspace to a content URI other apps can read (for sharing), going through the same [com.ganguydhrubo.aira.media.ShareFileExporter] as images;
     * it reads and writes at the same time and does not read the whole video into memory. Null when out of bounds, not a video, or too large.
     */
    internal suspend fun shareWorkspaceVideo(path: String): com.ganguydhrubo.aira.media.ShareableFile? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val trimmed = path.trim()
        val prefix = com.ganguydhrubo.aira.core.workspace.SandboxPaths.WORKSPACE + "/"
        if (!trimmed.startsWith(prefix)) return@withContext null
        val rel = trimmed.removePrefix(prefix)
        if (rel.isEmpty() || rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return@withContext null
        val mime = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(trimmed.substringAfterLast('.', "").lowercase())
            ?.takeIf { it.startsWith("video/") } ?: return@withContext null
        val dirs = com.ganguydhrubo.aira.cap.sandbox.SandboxDirs(service)
        dirs.tree.shared {
            dirs.gate.openRead(dirs.workspace(com.ganguydhrubo.aira.chat.WorkspaceResolver.resolveFor(service, conversationId)), rel).use { g ->
                if (g.size > com.ganguydhrubo.aira.media.AndroidVideoPort.MAX_BYTES) null
                else com.ganguydhrubo.aira.media.ShareFileExporter(service).save(g.input(), mime, trimmed.substringAfterLast('/'))
            }
        }
    }

    /** This task's video port: given only to tasks started on the phone (viewing/saving video makes sense only for the user's own files on the device). */
    internal val videoPort by lazy {
        if (provenance.origin != RunOrigin.Ui) null
        else com.ganguydhrubo.aira.media.AndroidVideoPort(service, conversationId)
    }

    internal val videoSettings by lazy { com.ganguydhrubo.aira.settings.VideoSettings.get(service) }

    /**
     * This task's video generation port: built only when the user has turned on video generation, the chosen provider can still generate video, and this is a task started on the phone.
     * Which provider and which protocol is decided by [com.ganguydhrubo.aira.settings.videoModel] according to the provider's declaration; when the choice does not match it is not built, and the tool does not appear.
     */
    internal val videoGenerationPort by lazy {
        val state = videoSettings.state.value
        if (!state.enabled || provenance.origin != RunOrigin.Ui) null
        else com.ganguydhrubo.aira.settings.ProviderStore.get(service).videoModel(state.choice)?.let { model ->
            com.ganguydhrubo.aira.media.AndroidVideoGenerationPort(
                service, conversationId, model,
                com.ganguydhrubo.aira.settings.ProviderStore.modelHttp,
                onProgress = { stage -> statusNote(tr(videoStageText(stage))) },
                onGenerated = ::addVideo,
            )
        }
    }

    internal val audioPort by lazy {
        val state = audioSettings.state.value
        if (!state.enabled || provenance.origin != RunOrigin.Ui) null
        else {
            val voiceModels = com.ganguydhrubo.aira.voice.model.VoiceModelEnvironment.get(service)
            if (voiceModels.tts.migrated) migratedAudioPort(voiceModels, state) else legacyAudioPort(state)
        }
    }

    private fun legacyAudioPort(state: com.ganguydhrubo.aira.settings.VoiceSettingsState): com.ganguydhrubo.aira.media.AndroidAudioPort? {
        val choice = state.choice ?: return null
        return audioSettings.capabilities()?.let { caps ->
            com.ganguydhrubo.aira.settings.ProviderStore.get(service).ttsModel(choice, caps)?.let { model ->
                buildAudioPort(model, caps, choice.voice, choice.speed)
            }
        }
    }

    private fun migratedAudioPort(
        voiceModels: com.ganguydhrubo.aira.voice.model.VoiceModelEnvironment,
        state: com.ganguydhrubo.aira.settings.VoiceSettingsState,
    ): com.ganguydhrubo.aira.media.AndroidAudioPort? {
        val ref = voiceModels.tts.current() ?: return null
        return try {
            val protocol = voiceModels.tts.requireModel(ref).model.tts?.protocol
                ?.let { it.settingsProtocol() } ?: return null
            val caps = audioSettings.capabilities(protocol)
            val model = voiceModels.tts.createSpeaker(service, ref, caps)
            buildAudioPort(model, caps, state.voice, state.speed)
        } catch (_: com.ganguydhrubo.aira.voice.model.VoiceModelError) {
            null
        }
    }

    private fun buildAudioPort(
        model: com.ganguydhrubo.aira.core.model.TtsModel,
        caps: com.ganguydhrubo.aira.core.model.TtsCapabilities,
        defaultVoice: String,
        defaultSpeed: Float,
    ): com.ganguydhrubo.aira.media.AndroidAudioPort =
        com.ganguydhrubo.aira.media.AndroidAudioPort(
            service, conversationId, model, caps, onSaved = ::addSavedAudio,
            onGenerated = ::addAudio, defaultVoice = defaultVoice.ifBlank { null }, defaultSpeed = defaultSpeed,
            onSpeak = { response -> (service.application as com.ganguydhrubo.aira.AiraApp).voicePlayer.play(response.bytes, response.mime) },
            resolveWorkspace = { workspaceKey },
        )

    /** The sandbox exported a file (share_file or `aira share`). */
    fun addShared(f: SharedFile) = runState.addShared(f)

    /** The audio capability generated a piece of audio (called back by the port when it is written into the workspace). */
    fun addAudio(a: com.ganguydhrubo.aira.core.chat.GeneratedAudio) = runState.addAudio(a)

    /** The audio capability saved a piece of audio into the music library: treat it as a file exported in this turn, and a card appears in the chat. */
    fun addSavedAudio(s: com.ganguydhrubo.aira.core.model.SavedAudio) = runState.addSavedAudio(s)

    fun addVideo(v: com.ganguydhrubo.aira.core.chat.GeneratedVideo) = runState.addVideo(v)

    fun addSaved(s: com.ganguydhrubo.aira.core.cap.image.SavedImage) = runState.addSaved(s)

    fun clearTakeoverStage() = runState.clearTakeoverStage()

    /** The state to show right now; empty once wrapped up, and the notification is no longer redrawn. */
    fun shownState(): TaskState? = runState.shownState()

    /** When the task failed because of the model and the main model has not passed its test at that provider yet, hint to "Test again" at that provider (see [RetestHint]). When tests have swapped the main model, the configuration in settings is not looked at. */
    private fun withRetestHint(end: TaskState): TaskState {
        if (end !is TaskState.Failed || env.modelFactory !== TaskEnvironment.defaultModelFactory) return end
        return RetestHint.apply(end, modelSnapshot?.retestProvider) { tr(R.string.fail_model_untested, it) }
    }

    /** Wrap-up of execute; split into a separate function to shrink execute's suspend state machine (an oversized suspend function is rejected by the ART verifier). */
    private suspend fun cleanup(c: RunAssembly) {
        withContext(NonCancellable) { manualControl.close() }
        manualTarget = null
        manualTargetNow = null
        activePhoneDisplay = null
        if (resultReadyAtMs == 0L) resultReadyAtMs = SystemClock.elapsedRealtime()
        handoffUnconsumed()
        c.side.cancel()
        runState._frames.value = null
        runState._phoneFrames.value = null
        runState._webOpen.value = false
        synchronized(runState.publishLock) { runState.ended = true }
        if (awake != null && service.hasQueuedRuns()) wakeHandoff = service.wakeLock.lease().also { it.acquire() }
        awake?.close()
        awake = null
        c.shellDeath?.let { d -> runCatching { c.shellBinder?.unlinkToDeath(d, 0) } }
        loop = null
        children = null
        // Close early: the later wrap-up has to wait for the screen and web; it is closed once more when resources closes (only once, no repeat)
        mcpConnections?.close()
        mcpConnections = null
        c.mcpEvents?.close()
        c.liveFeed?.close()
        c.approval?.let { c.approvalControl.end(it) }
        gate = null
        takeover = null
        handoverRef = null
        sideScope = null
        // Return the borrowed page to the browser page (before the web set is closed)
        withContext(Dispatchers.Main + NonCancellable) { runCatching { UserBrowser.existing()?.loans?.end(key) } }
        withContext(Dispatchers.IO + NonCancellable) {
            // Whichever earlier step throws, the screen and web display are still released (in reverse order of building)
            try {
                // First settle what happens to the apps on Aira's screen (kept ones are moved behind the home screen, ones making sound are closed) and release the screen, then restore mute: kept ones do not suddenly make sound
                val apps = phone?.takeIf { !shellDied }?.let { p ->
                    p.display.current?.let { d -> AppsAfterTaskEnd.finish(p.shell, d.displayId, c.afterTask) }
                }
                c.record?.let { r ->
                    apps?.let { r.event(RunEvent.State(System.currentTimeMillis(), "apps_after_task", it.detail)) }
                    val cost = c.tally.deepSeekCost?.let { usage ->
                        val table = if (usage.hasUsage()) {
                            withTimeoutOrNull(2_000L) { deepSeekPrices.prices() }.also {
                                if (it == null) Log.d(TAG, "DeepSeek price list is not available yet")
                            }
                        } else null
                        usage.estimate(table)
                    }
                    r.event(c.tally.event(System.currentTimeMillis(), cost))
                    r.close()
                    if (BuildConfig.DEBUG) c.runStore?.mirrorToExternal(r.runId)
                }
                // If restoring throws, the "running" registration must still be removed, otherwise this record would never belong to recovery
                try { c.mute?.restoreAll() } finally { recovery.endRun(key) }
                c.watcher?.close()
            } finally {
                try { c.resources.close() } finally { c.smsLogin?.close() }
            }
        }
        phone = null
        // Clear after the screen is released and before the end is reported outward: by the time the UI sees the task end there is no screen left
        runState._displayId.value = -1
        runState._pipInput.value = null
        runState._pipSoundOn.value = false
        runState._appShown.value = false
        if (c.connection != null) phoneServices.sharedShell.release()
        // The relock duty is attached only if this run unlocked the phone; if other tasks are still running, wait, and when all end, lock back here (returns at once when there is no duty)
        withContext(Dispatchers.Main + NonCancellable) { service.finishTaskRelock(this@TaskRun) }
    }

    suspend fun execute(priorTurns: List<Turn>): TaskState {
        // At every start (UI, schedule and channel alike) re-read the conversation it belongs to (a sub-conversation sent out by the foreground follows the foreground conversation); after that the whole run uses only this one immutable routing.
        val choice = withContext(Dispatchers.IO) {
            runCatching { ConversationStore.shared(service).runMainChoice(conversationId) }.getOrNull()
        }
        val snapshot = env.modelSnapshot(service, session, choice).also { modelSnapshot = it }
        noticeTainted = NoticeTurn.tainted(priorTurns)
        phone = null
        val a = RunAssembly(
            traces = (service.application as AiraApp).detailedTraces,
            // One reported token budget is shared by the whole run; subtasks reuse the one in the coroutine context and do not open a separate allowance.
            tokenBudget = if (conditionCheck) null else FeatureFlags.get(service).taskTokenBudget(),
            showCost = FeatureFlags.get(service).showTaskCost(),
            approvalControl = (service.application as AiraApp).approvalControl,
            // Side coroutines during the task (helper connection state, mute and move-away watching, state publishing); cancelled together when the task ends
            side = CoroutineScope(
                scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]) +
                    CoroutineExceptionHandler { _, e -> Log.w(TAG, "task side job failed", e) },
            ),
        )
        sideScope = a.side
        try {
            // If the user turned off keep-screen-on under "While working", do not take the wake lock; at the start take it according to the state right now (preparing):
            // the screen also stays on during the preparation before the first steps and during inference, such as opening the model, reading knowledge, choosing a route and judging intent
            awake = if (FeatureFlags.get(service).keepScreenOn()) KeepAwake(service.wakeLock.lease(), a.side).also { it.onState(runState._state.value) } else null
            // The share the previous task held for this one: release it once this one has taken its own
            wakeHandoff?.release()
            wakeHandoff = null
            val m = assembleModels(snapshot) ?: return TaskState.Failed(tr(R.string.fail_no_main_model), FailKind.Environment)
            val ph = assemblePhone(a)
            val taskGate = assembleGate(ph)
            val rec = assembleRecord(a)
            val mem = assembleMemory(m, ph)
            // When the system has no WebView there are no web tools
            val web = assembleWeb(a, ph)
            if (conditionCheck && web == null) return TaskState.Failed(tr(R.string.fail_no_web), FailKind.Environment)
            lendPage(a, m, ph, web)
            val pr = assemblePrompt(a, priorTurns)
            val t = assembleTools(a, m, ph, mem, rec, pr, web)
            val agent = assembleAgent(a, m, ph, taskGate, mem, rec, pr, web, t, priorTurns)
            assembleTakeover(a, agent, ph, t)
            val end = withContext(a.tally) { agent.run(pr.runSpec, inbox) }
            resultReadyAtMs = SystemClock.elapsedRealtime()
            return end.also { manualControl.awaitAutomatic(); usedGroups = agent.usedGroups.toList() }.let(::localizeTaskFailure).let(::withRetestHint)
        } finally {
            cleanup(a)
        }
    }

    @Volatile internal var handoverRef: Takeover? = null
    @Volatile private var sideScope: CoroutineScope? = null

    /** What is needed to judge the outcome and learn after the task wraps up; filled in within [execute]. */
    @Volatile internal var kit: LearnKit? = null

    /** The text being written at the time of stopping (the visible text the model request had already streamed out); taken before wrap-up, because after wrap-up the state turns into the terminal state. */
    fun draftText(): String? = runState.draftText()

    /** Whether there is anything to account for after a stop: at least one thing was done, or text had already been written when it stopped. */
    fun hasStopMaterial(draft: String?): Boolean = runState.hasStopMaterial(draft)

    /** Breakpoint account after a real failure: built only from the record, does not ask the model again, and does not rewrite a short failure reason into success. */
    suspend fun checkpointSummary(): String? = runTeardown.checkpointSummary()

    /**
     * After the user stops: write a few lines of account from what was already done in this run (see [StopSummary]), reading only the run record and operating nothing more.
     * The light model is preferred, the main model if none is set; with no model, an error or a timeout it is built directly from the record. Null when there is nothing to account for.
     */
    suspend fun stopSummary(draft: String?): String? = runTeardown.stopSummary(draft)

    /**
     * Called after the result is handed to the user (does not slow down or change the answer handed over): judge the outcome of the answer against what the user asked ([OutcomeJudge], light model preferred),
     * record it into the run record and this turn of the conversation; only successful ones ([LearnGate]) record a route and mark a replayed route as successful.
     * Abandoned, failed and cancelled runs are not judged (the outcome is already clear) and return null; if it cannot be judged it is [RunOutcome.Unknown].
     */
    suspend fun settleOutcome(end: TaskState, conversations: ConversationStore): JudgedOutcome? = runTeardown.settleOutcome(end, conversations)

    /**
     * Called after the result notification is sent: record the result of the personal skills used, extract memory, draft skills, attach the notice to this turn's result card and save it into the conversation.
     * It runs in a process-level scope and is not interrupted when the service exits.
     */
    /** Whether this conversation has a notice reminder at the start of the work (see [NoticeTurn]); [execute] decides it at the very start from all the stored turns. */
    @Volatile internal var noticeTainted = false

    suspend fun learnAfter(end: TaskState, outcome: RunOutcome?, conversations: ConversationStore) = runTeardown.learnAfter(end, outcome, conversations)

    private fun videoStageText(stage: com.ganguydhrubo.aira.core.model.VideoJobStage): Int = when (stage) {
        com.ganguydhrubo.aira.core.model.VideoJobStage.Submitted -> R.string.task_video_submitted
        com.ganguydhrubo.aira.core.model.VideoJobStage.Queued -> R.string.task_video_queued
        com.ganguydhrubo.aira.core.model.VideoJobStage.Running -> R.string.task_video_running
    }

    /** Write the description of a background step onto the task card (the note of the current step); do not touch when not working (paused/ended). */
    private fun statusNote(text: String) {
        val s = state.value as? TaskState.Running ?: return
        publish(s.copy(note = text))
    }

    internal fun publish(state: TaskState) {
        // After being moved away and before the gate stops it, the loop may still be inferring: show paused outward first
        // Do not send the terminal state reported by the loop itself outward: the terminal state is written only by [end] after the run ID is recorded, otherwise the UI would receive the end first and not get the ID
        if (!TaskService.loopMayPublish(state)) return
        val shown = when {
            state is TaskState.Running && manualControl.state.value in setOf(com.ganguydhrubo.aira.core.run.ManualControl.State.Requesting, com.ganguydhrubo.aira.core.run.ManualControl.State.Manual) ->
                TaskState.Held(TaskGate.paused(tr(R.string.gate_user_on_page)))
            state is TaskState.Running && gate?.movedAwayPending == true -> TaskState.Held(TaskGate.paused(TaskGate.MOVED_AWAY))
            // The user operates on the lent page: show paused before the gate too
            state is TaskState.Running && gate?.userOnPagePending == true -> TaskState.Held(TaskGate.paused(TaskGate.USER_ON_PAGE))
            else -> state
        }
        synchronized(runState.publishLock) {
            if (runState.ended) return
            runState.setState(shown)
            awake?.onState(state)
        }
        service.refreshNotifications(this)
    }

    /** The note at the top of the web takeover UI: the words of the takeover reason, and for payment it also carries the item, amount and address. */
    internal fun takeoverMessage(state: TaskState): String? = runControl.takeoverMessage(state)

    internal companion object {
        /** Interval at which picture-in-picture takes the picture when on the web UI. */
        const val WEB_FRAME_MS = 500L
        const val SHELL_WAIT_MS = 15_000L
        const val DISPLAY_RETRY_MS = 1_000L
        val WAITING_DISPLAY: String get() = tr(R.string.task_waiting_display)
        const val A11Y_WAIT_MS = 5_000L
        val NO_PHONE_HELPER: String get() = tr(R.string.task_no_phone_helper)
        val NO_PHONE_HELPER_USB: String get() = tr(R.string.task_no_phone_helper_usb)
        val NO_PHONE_HELPER_SHIZUKU: String get() = tr(R.string.task_no_phone_helper_shizuku)
        const val TAG = "AiraTask"
    }
}

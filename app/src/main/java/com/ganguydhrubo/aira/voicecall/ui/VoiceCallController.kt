package com.ganguydhrubo.aira.voicecall.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.calls.CallRealtimeSession
import com.ganguydhrubo.aira.calls.CallVoiceProfile
import com.ganguydhrubo.aira.calls.CallVoiceProtocol
import com.ganguydhrubo.aira.calls.VolcRealtimeClient
import com.ganguydhrubo.aira.calls.VolcRealtimeConfig
import com.ganguydhrubo.aira.calls.VolcRealtimeCredentials
import com.ganguydhrubo.aira.calls.VolcRealtimeException
import com.ganguydhrubo.aira.core.agent.Turn as ChatTurn
import com.ganguydhrubo.aira.core.frontdesk.DeskPersona
import com.ganguydhrubo.aira.core.frontdesk.DeskPrompt
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskPhase
import com.ganguydhrubo.aira.core.frontdesk.DeskToolSet
import com.ganguydhrubo.aira.core.frontdesk.DeskTools
import com.ganguydhrubo.aira.core.frontdesk.LlmBrain
import com.ganguydhrubo.aira.core.frontdesk.opening
import com.ganguydhrubo.aira.frontdesk.DeskRegistry
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.browser.ui.findActivity
import com.ganguydhrubo.aira.voice.cascade.CallUse
import com.ganguydhrubo.aira.voice.cascade.CascadeEngine
import com.ganguydhrubo.aira.voice.model.CallEngine
import com.ganguydhrubo.aira.voice.model.VoiceModelEnvironment
import com.ganguydhrubo.aira.voice.model.VoiceModelError
import com.ganguydhrubo.aira.voicecall.AndroidVoiceCallAudio
import com.ganguydhrubo.aira.voicecall.EndReason
import com.ganguydhrubo.aira.voicecall.VoiceCallAudioRoute
import com.ganguydhrubo.aira.voicecall.VoiceCallFeed
import com.ganguydhrubo.aira.voicecall.ECHO_WINDOW_CAPACITY_CHARS
import com.ganguydhrubo.aira.voicecall.RingBuffer
import com.ganguydhrubo.aira.voicecall.VoiceCallRequest
import com.ganguydhrubo.aira.voicecall.VoiceCallSession
import com.ganguydhrubo.aira.voicecall.VOICECALL_IDLE_CUE
import com.ganguydhrubo.aira.voicecall.VoiceCallState
import com.ganguydhrubo.aira.voicecall.VoiceCallTranscript
import com.ganguydhrubo.aira.voicecall.VoiceDeskBridge
import com.ganguydhrubo.aira.voicecall.deskReportSpeech
import com.ganguydhrubo.aira.voicecall.typedDeskResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import android.graphics.Bitmap
import com.ganguydhrubo.aira.voicecall.VoiceCallTaskLink
import com.ganguydhrubo.aira.voicecall.VoiceCallConversation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

/**
 * What the page side holds for one call: the session, whether the front desk has a task in progress ([busy]), hands-free, the transcript, the conversation stream put on screen, and whether the page is shown right now;
 * [screens] are the task sessions that have a virtual screen (or web page) right now, and the task card uses them to show "View screen"; [frames] gives the live picture of that screen per task.
 */
@Stable
class VoiceCallHolder(
    val session: VoiceCallSession,
    val busy: StateFlow<Boolean>,
    val audioRoute: VoiceCallAudioRoute,
    val transcript: VoiceCallTranscript,
    val feed: VoiceCallFeed,
    val screens: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
    val frames: (String) -> StateFlow<Bitmap?>? = { null },
    /** The session this call continues: call records and jumping back to chat both follow it. */
    val conversationId: String = "",
) {
    /** The id of this call (the entry in the call records). */
    val callId: String get() = transcript.callId

    /** Which task's picture is being watched on the call page (a task session id); it keeps watching after being collapsed and lit again. */
    var watching by mutableStateOf<String?>(null)
}

/** Which stage the call page is in right now: the gate (no call yet) or in a call. */
sealed interface VoiceCallStage {
    data class Gate(val stage: VoiceCallGateStage) : VoiceCallStage
    data class InCall(val call: VoiceCallHolder) : VoiceCallStage
}

/**
 * Assembly and state control of the call page. All production dependencies are injected ([deps]); a call starts from [start]:
 * if credentials or permissions are missing it enters the gate first, and only when complete is the session built. The call continues this session's front desk: the front-desk tools the model calls are executed by [VoiceDeskBridge],
 * always launched in the call coroutine scope and never waited on in the session event loop; the reports of background tasks are handed back by the front desk to the call to be said aloud.
 */
@Stable
class VoiceCallController(
    internal val deps: VoiceCallDeps,
    private val micGranted: () -> Boolean,
    private val micPermanentlyDenied: () -> Boolean,
    private val markMicDenied: () -> Unit,
) {
    var stage by mutableStateOf<VoiceCallStage?>(null)
        private set

    /** Puts the call page on top (if it is in the page stack it goes back to it, if not it is pushed); the host handles navigation. */
    var showPage: () -> Unit = {}
    /** The call page leaves the page stack (back one page when it is on top); the host handles navigation. */
    var hidePage: () -> Unit = {}

    /** There is a call that has not ended (in the call, connecting, retrying after an error all count): other pages use it to show "In a call · Back to call" at the top. */
    val live: VoiceCallHolder?
        get() = (stage as? VoiceCallStage.InCall)?.call?.takeIf { it.session.state.value !is VoiceCallState.Ended }

    @Volatile private var currentRealtime: CallRealtimeSession? = null
    private var callScope: CoroutineScope? = null

    /** After migration both entry points resolve the active model through this one controller. */
    private val realtime = VoiceModelEnvironment.get(deps.context).realtime
    private val cascade = CascadeEngine(deps.context)

    /** Standard calls (listen → think → speak) need no realtime model; their gate is the cascade's readiness. */
    private fun standard(): Boolean = realtime.migrated && cascade.engine(CallUse.InApp) == CallEngine.Standard

    /** The active realtime profile; legacy reads the profile store, migrated reads the catalog. */
    private fun activeProfile(): CallVoiceProfile? {
        if (!realtime.migrated) return deps.profile()
        val ref = realtime.current() ?: return null
        return runCatching { realtime.profile(ref) }.getOrNull()
    }

    private fun activeCredentials(profile: CallVoiceProfile): VolcRealtimeCredentials? =
        if (realtime.migrated) runCatching { realtime.credentials() }.getOrNull()
        else deps.credentials(profile.id)

    /** Tears down the current call's coroutine scope (when a new call replaces it, a final-state call is collapsed, or the host leaves); the session itself is already in a final state or the caller lands a final state first. */
    private fun cancelCallScope() {
        callScope?.cancel()
        callScope = null
        currentRealtime = null
    }

    /** Entry (earpiece button / capsule menu / direct-open extra): a live call is only lit again, and a final-state one is replaced with a new call. */
    fun start() {
        val current = stage
        if (current is VoiceCallStage.InCall && current.call.session.state.value !is VoiceCallState.Ended) {
            showPage()
            return
        }
        if (standard()) {
            if (cascade.blocker(CallUse.InApp) != null) {
                stage = VoiceCallStage.Gate(VoiceCallGateStage.NeedListenSpeak)
                return
            }
            when {
                micGranted() -> openCall()
                micPermanentlyDenied() -> stage = VoiceCallStage.Gate(VoiceCallGateStage.PermissionDenied)
                else -> stage = VoiceCallStage.Gate(VoiceCallGateStage.NeedPermission)
            }
            return
        }
        val profile = activeProfile()
        if (profile == null) {
            stage = VoiceCallStage.Gate(VoiceCallGateStage.NeedCredentials)
            return
        }
        // An in-app call uses only the two-way real-time voice protocol: other protocols cannot get in and do not fail silently, and the gate page explains and leads to configuration
        if (profile.protocol != CallVoiceProtocol.VOLC_DUPLEX) {
            stage = VoiceCallStage.Gate(VoiceCallGateStage.UnsupportedProtocol)
            return
        }
        if (!profile.credentialsConfigured || activeCredentials(profile) == null) {
            stage = VoiceCallStage.Gate(VoiceCallGateStage.NeedCredentials)
            return
        }
        when {
            micGranted() -> openCall()
            micPermanentlyDenied() -> stage = VoiceCallStage.Gate(VoiceCallGateStage.PermissionDenied)
            else -> stage = VoiceCallStage.Gate(VoiceCallGateStage.NeedPermission)
        }
    }

    /** The result of the system permission dialog: if granted it opens directly; if not granted and it will not ask again, it changes to "Go to settings". */
    fun onPermissionResult(granted: Boolean) {
        if (granted) {
            openCall()
        } else {
            markMicDenied()
            stage = VoiceCallStage.Gate(
                if (micPermanentlyDenied()) VoiceCallGateStage.PermissionDenied else VoiceCallGateStage.NeedPermission,
            )
        }
    }

    /** When coming back to the foreground, check again: if the permission was turned on in settings it opens directly. */
    fun onResume() {
        val current = stage
        if (current is VoiceCallStage.Gate && (current.stage == VoiceCallGateStage.NeedPermission || current.stage == VoiceCallGateStage.PermissionDenied) && micGranted()) openCall()
    }

    /** Collapse: the call page leaves the page stack. If the call is still alive it goes on (the foreground service keeps it alive); one that failed and does not retry lands Ended to wrap up; one already ended is torn down directly. */
    fun collapse() {
        when (val current = stage) {
            is VoiceCallStage.Gate -> stage = null
            is VoiceCallStage.InCall -> {
                hidePage()
                when (current.call.session.state.value) {
                    is VoiceCallState.Ended -> {
                        stage = null
                        cancelCallScope()
                    }
                    is VoiceCallState.Failed -> {
                        // Collapsed without retrying after a failure: land a final state to wrap up, and tear the page down along with it (if only end without closing the page, the user would have to tap once more)
                        current.call.session.end(EndReason.Hangup)
                        stage = null
                        cancelCallScope()
                    }
                    else -> Unit
                }
            }
            null -> Unit
        }
    }

    /**
     * A task card on the call page was tapped: the call goes on, the "run process" of that task is opened on top of the call page, and returning from there goes back to the call page;
     * one that has not started running (queued) or whose run cannot be found falls back to opening that task's session.
     */
    fun openTask(taskId: String, phase: DeskTaskPhase) {
        val run = VoiceCallTaskLink.runFor(phase, deps.liveRun(taskId)) { deps.turns(taskId) }
        if (run == null) deps.openConversation(taskId) else deps.openRun(run)
    }

    /** The host is leaving: a call not ended is hung up, and the transcript is fully written inside close under NonCancellable. */
    fun teardown() {
        val current = stage as? VoiceCallStage.InCall ?: return
        if (current.call.session.state.value !is VoiceCallState.Ended) current.call.session.end(EndReason.Hangup)
        stage = null
        cancelCallScope()
        // After the page is destroyed the state collection goes with it: the write-back is the backstop here. First wait for the session to wrap up (the last stretch of transcript settles into the aggregation first),
        // close is idempotent and NonCancellable, so what was written is not written again and it is written in full even if the scope is cancelled.
        val session = current.call.session
        val transcript = current.call.transcript
        // It must hang on a scope that outlives the page: teardown fires only when the composition is destroyed, and at that time deps.scope is being cancelled,
        // so a function body launched there never gets its turn to run, and join would also drop close by throwing on the parent scope's cancellation
        deps.appScope.launch {
            session.awaitFinished()
            transcript.close()
        }
    }

    private fun openCall() {
        cancelCallScope()
        val standard = standard()
        val profile = if (standard) null else activeProfile()
        if (!standard && (profile == null || profile.protocol != CallVoiceProtocol.VOLC_DUPLEX)) {
            stage = VoiceCallStage.Gate(VoiceCallGateStage.UnsupportedProtocol)
            return
        }
        // The call continues the session that started it (when sitting in a task session it goes back to its front-desk session); when there is no session one is taken, and tasks and transcript both hang under it.
        val conversation = VoiceCallConversation.pick(deps.conversationId(), deps.deskParent, deps.newConversation)
        // Saving as you speak: once a turn is finished it is written into the session (hung on the app-level scope, so it is fully written even when the call page is gone)
        val transcript = VoiceCallTranscript(
            conversationId = { conversation },
            appendTurn = deps.appendTurn,
            writeScope = deps.appScope,
            recordCall = deps.recordCall,
        )
        val desk = deps.desks.desk(conversation)
        // The call page starts blank every time and holds only this call; the whole conversation is in the chat page
        val feed = VoiceCallFeed()
        val echoWindow = RingBuffer<String>(ECHO_WINDOW_CAPACITY_CHARS)
        val gate = VoiceCallRequest(echoWindow)
        val executor = deps.desks.executor(conversation, gate)
        val bridge = VoiceDeskBridge(desk, executor, { currentRealtime }, ::deskReportSpeech, onSpoken = echoWindow::append)
        // The session's callbacks must tell the session back (the typed result is shown): declared first, built below
        lateinit var session: VoiceCallSession
        val idleMinutes = VoiceModelEnvironment.get(deps.context).catalog.state.value.selections.idleMinutes
        val callScope = CoroutineScope(SupervisorJob(deps.scope.coroutineContext[kotlinx.coroutines.Job]) + Dispatchers.Default)
        this.callScope = callScope
        session = VoiceCallSession(
            scope = callScope,
            audio = AndroidVoiceCallAudio(deps.context),
            foregroundResumed = deps.foregroundResumed,
            connect = connect@{
                if (standard) {
                    return@connect try {
                        cascade.open(
                            CallUse.InApp,
                            DeskPrompt.user(spoken = true, persona = deps.persona()),
                            DeskTools.specs(DeskToolSet.User).map(LlmBrain::toolSpec),
                            language = null,
                            prior = deps.turns(conversation),
                            background = deps.desks.background(conversation),
                            meter = deps.meter(conversation),
                        ).also { currentRealtime = it }
                    } catch (e: VoiceModelError) {
                        throw VolcRealtimeException(VolcRealtimeException.Kind.AUTH)
                    }
                }
                val profile = profile!!
                val credentials = activeCredentials(profile)
                    ?: throw VolcRealtimeException(VolcRealtimeException.Kind.AUTH)
                // The real-time model has no per-turn background note: at the opening the task board and relevant memory go into the instructions (memory is retrieved once by this session's latest user words),
                // and later changes are read out to it by the front desk's reports.
                val board = deps.desks.background(conversation).opening(deps.turns(conversation)).orEmpty().take(MAX_OPENING_BOARD_CHARS)
                VolcRealtimeClient(endpoint = profile.endpoint).connect(
                    credentials,
                    VolcRealtimeConfig(
                        systemPrompt = board,
                        speaker = profile.speaker,
                        model = profile.model,
                        agentTools = true,
                        protocol = profile.protocol,
                        deskPersona = deps.persona(),
                    ),
                ).also { currentRealtime = it }
            },
            greeting = tr(R.string.voicecall_greeting),
            echoWindow = echoWindow,
            // How long without new content before hanging up: the minutes set in "Call mode", and 0 means no auto hang-up
            idleMs = idleMinutes.takeIf { it > 0 }?.let { it * 60_000L },
            idleCue = VOICECALL_IDLE_CUE,
            idleLine = tr(R.string.voicecall_idle_line),
            requestGate = gate,
            onDeskCall = { callId, name, args ->
                callScope.launch {
                    val result = bridge.onFunctionCall(callId, name, args)
                    startedTask(result)?.let(transcript::onTask)
                }
            },
            onTypedText = { text ->
                callScope.launch {
                    // A real-time session takes no text: the typed text is dispatched as it is as a task, and the result is said locally in one sentence
                    val result = bridge.dispatchTyped(text)
                    startedTask(result)?.let(transcript::onTask)
                    typedDeskResult(result).let {
                        transcript.onAssistant(it)
                        feed.onAssistant(it, isFinal = true)
                    }
                    session.onLocalReply()
                }
            },
            onUserTranscript = { text, isFinal ->
                feed.onUser(text, isFinal)
                if (isFinal) transcript.onUser(text)
            },
            onAssistantTranscript = { text, isFinal ->
                feed.onAssistant(text, isFinal)
                if (isFinal) transcript.onAssistant(text)
            },
            onAssistantDraft = feed::onAssistantDraft,
        )
        // When there is an active session the service refuses a second call: destroy the new session at once, and do not let it take the audio
        val attached = runCatching { deps.attachService(session) }.getOrElse {
            session.end(EndReason.Hangup)
            return
        }
        if (!attached) {
            session.end(EndReason.Hangup)
            return
        }
        // Keep the front desk only while the call is alive; when it has ended (also when the page is hidden) let go, the chat page takes it back, and later reports no longer land on the fallback
        callScope.launch(start = CoroutineStart.UNDISPATCHED) {
            bridge.attachWhileLive(session.state)
            // By this time it has been replaced by the next call's, so its session is not touched
            if (this@VoiceCallController.callScope === callScope) currentRealtime = null
        }
        // The front desk's task board goes into the conversation stream: one card per task, with progress adding steps; task progress also counts as new content in the call, and the silence hang-up timer starts over
        callScope.launch {
            desk.active.collect {
                feed.onTasks(it)
                session.onActivity()
            }
        }
        val busy = desk.active
            .map { views -> views.any { it.state == DeskTaskPhase.Running || it.state == DeskTaskPhase.Queued } }
            .stateIn(callScope, SharingStarted.Eagerly, false)
        stage = VoiceCallStage.InCall(
            VoiceCallHolder(session, busy, VoiceCallAudioRoute(deps.context), transcript, feed, deps.screens, deps.frames, conversation),
        )
        showPage()
    }

    /** The id of the task that started or was queued in the dispatch result; null for other results. */
    private fun startedTask(result: kotlinx.serialization.json.JsonObject): String? {
        val status = (result["status"] as? JsonPrimitive)?.content
        if (status != "started" && status != "queued") return null
        return (result["task_id"] as? JsonPrimitive)?.content
    }

    private companion object {
        /** At most this many characters of the task board and memory go into the real-time session's opening instructions (the total length of the instructions has a cap). */
        const val MAX_OPENING_BOARD_CHARS = 4_000
    }
}

/** The call page's production dependencies; all are functions, and the host (the layer where ChatScreen sits) fills them from the app container. */
class VoiceCallDeps(
    val context: android.content.Context,
    val scope: CoroutineScope,
    /** The app-level scope (outliving the page): wrap-up that must run to the end after the page is destroyed uses it. */
    val appScope: CoroutineScope,
    val profile: () -> CallVoiceProfile,
    val credentials: (String) -> VolcRealtimeCredentials?,
    val foregroundResumed: StateFlow<Boolean>,
    /** The front desk of each session: the call continues the one of the session that started it. */
    val desks: DeskRegistry,
    val conversationId: () -> String?,
    /** When there is no starting session (the chat page is a blank new conversation, or started directly from the capsule) one session is taken, the chat page also stays on it; returns its id. */
    val newConversation: () -> String,
    /** Which front-desk session a task session dispatched by the front desk belongs to; null if it is not a task session. */
    val deskParent: (String) -> String? = { null },
    /** The turns a session already has; in standard mode the thinking model is given the earlier context at the opening. */
    val turns: (String) -> List<ChatTurn>,
    val appendTurn: suspend (String, ChatTurn) -> Unit,
    /** Records one call record for a session (one at connect, and the end added at hang-up). */
    val recordCall: suspend (String, com.ganguydhrubo.aira.chat.ConversationCall) -> Unit = { _, _ -> },
    val attachService: (VoiceCallSession) -> Boolean,
    /** The persona the front desk uses right now (name and persona layer), taken once at each connection. */
    val persona: () -> DeskPersona = { DeskPersona() },
    /** Opens a session (tapping a task card, going into its session when that task has no run to look at yet). */
    val openConversation: (String) -> Unit = {},
    /** Opens the "run process" of one run on top of the call page; returning from that page goes back to the call page. */
    val openRun: (runId: String) -> Unit = {},
    /** The call records of a session ([com.ganguydhrubo.aira.chat.ConversationCall]), updated once written. */
    val calls: (String) -> kotlinx.coroutines.flow.Flow<List<com.ganguydhrubo.aira.chat.ConversationCall>> = { kotlinx.coroutines.flow.flowOf(emptyList()) },
    /** Go to the place in the chat page's session where that call begins (tapping an entry in the call records). */
    val openCallRecord: (conversationId: String, callId: String) -> Unit = { _, _ -> },
    /** The run this task (session id) is running right now; null when none is running. */
    val liveRun: (String) -> String? = { null },
    /** The task sessions that have a virtual screen or web page right now. */
    val screens: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
    /** The live picture of that task's (session id) screen; null when none is running. */
    val frames: (String) -> StateFlow<Bitmap?>? = { null },
    /** The conversation usage meter; standard-mode calls are recorded into this conversation. */
    val meter: (String) -> com.ganguydhrubo.aira.core.model.usage.ConversationMeter? = { null },
)

/** The call controller: the host ([VoiceCallHost]) and the call page ([VoiceCallScreen]) share this one, placed outside navigation. */
@Composable
fun rememberVoiceCallController(deps: VoiceCallDeps): VoiceCallController {
    val context = LocalContext.current
    return remember(deps) {
        VoiceCallController(
            deps,
            micGranted = {
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            },
            micPermanentlyDenied = {
                val activity = context.findActivity()
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED &&
                    context.getSharedPreferences("voice_call", 0).getBoolean("mic_denied", false) &&
                    activity != null &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)
            },
            markMicDenied = {
                context.getSharedPreferences("voice_call", 0).edit().putBoolean("mic_denied", true).apply()
            },
        )
    }
}

/**
 * The call host (placed outside navigation, always present): opens (or returns to) a call following changes of [openSignal]; the gate's three buttons, permission receipts
 * and the re-check on coming back to the foreground are all wired. The call page itself is a page in the page stack ([VoiceCallScreen]), and [showPage]/[hidePage] connect to navigation.
 * The host does not know whether the foreground service is there - keeping alive is the service's business, and here only the session state is looked at.
 */
@Composable
fun VoiceCallHost(
    controller: VoiceCallController,
    openSignal: Int,
    onGoConfigure: (VoiceCallGateStage) -> Unit,
    showPage: () -> Unit,
    hidePage: () -> Unit,
) {
    val context = LocalContext.current
    SideEffect {
        controller.showPage = showPage
        controller.hidePage = hidePage
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        controller.onPermissionResult(granted)
    }
    LaunchedEffect(openSignal) { if (openSignal > 0) controller.start() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { controller.onResume() }
    DisposableEffect(controller) { onDispose { controller.teardown() } }

    // Call state progression: on connect it takes over the hands-free route and records this call, and in a final state it restores the route and writes back the transcript and call record (NonCancellable inside close)
    val call = (controller.stage as? VoiceCallStage.InCall)?.call
    LaunchedEffect(call) {
        if (call == null) return@LaunchedEffect
        call.session.state.collect { state ->
            when (state) {
                is VoiceCallState.Active -> {
                    call.audioRoute.begin()
                    call.transcript.onConnected(state.startedAt)
                }
                is VoiceCallState.Failed -> call.audioRoute.end()
                is VoiceCallState.Ended -> {
                    call.audioRoute.end()
                    call.transcript.close(state.reason.wire)
                }
                else -> Unit
            }
        }
    }

    val gate = controller.stage as? VoiceCallStage.Gate ?: return
    VoiceCallGate(
        gate.stage,
        onRequestPermission = { permission.launch(Manifest.permission.RECORD_AUDIO) },
        onOpenSettings = {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        },
        onGoConfigure = {
            controller.collapse()
            onGoConfigure(gate.stage)
        },
        onCollapse = controller::collapse,
    )
}

/**
 * The call page in the page stack: holds only this call. The back key and the top-left collapse are both back one page (the call goes on, and other pages show the "In a call" bar at the top);
 * tapping a task card opens the "run process" above it, and returning goes back here. When there is no call to show (process rebuilt, call already torn down) this page exits directly, and [onGone] connects to navigation.
 */
@Composable
fun VoiceCallScreen(controller: VoiceCallController, onGone: () -> Unit) {
    val call = (controller.stage as? VoiceCallStage.InCall)?.call
    if (call == null) {
        LaunchedEffect(Unit) { onGone() }
        return
    }
    BackHandler { controller.collapse() }
    val deps = controller.deps
    val calls by remember(call) { deps.calls(call.conversationId) }.collectAsState(emptyList())
    VoiceCallPage(
        call,
        onCollapse = controller::collapse,
        onOpenTask = { controller.openTask(it.taskId, it.phase) },
        calls = calls,
        onOpenRecord = { deps.openCallRecord(call.conversationId, it) },
    )
}

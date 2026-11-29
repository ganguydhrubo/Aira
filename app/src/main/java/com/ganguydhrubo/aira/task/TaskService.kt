package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.i18n.tr
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import com.ganguydhrubo.aira.core.action.ConfirmChoice
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.task.ConfirmationCopy
import com.ganguydhrubo.aira.task.ConfirmationNotifier
import com.ganguydhrubo.aira.core.agent.AgentLoop
import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.run.ChannelPeer
import com.ganguydhrubo.aira.core.run.Channel
import com.ganguydhrubo.aira.core.run.Delivery
import com.ganguydhrubo.aira.core.run.RunId
import com.ganguydhrubo.aira.core.run.SendOutcome
import com.ganguydhrubo.aira.core.run.ChannelInteraction
import com.ganguydhrubo.aira.core.run.RunProvenance
import com.ganguydhrubo.aira.core.run.RunOrigin
import com.ganguydhrubo.aira.core.run.Attendance
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.settings.AiraPause
import com.ganguydhrubo.aira.takeover.Takeover
import com.ganguydhrubo.aira.ui.MainActivity
import com.ganguydhrubo.aira.settings.ui.StatusCopy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import java.time.LocalTime
import com.ganguydhrubo.aira.core.cap.web.KeptPageClose

/**
 * This notification is still posted and still goes into the notification shade, but with no sound, no vibration and no heads-up banner: it uses the system's group alert rules (only the group summary alerts, this one is an ordinary notification in the group,
 * and the group has no summary), the same approach as the system's own "silent notifications"; no channel is switched and no new channel is created. Available from Android 8, so every system Aira supports can use it.
 */
internal fun Notification.Builder.alertQuietly(): Notification.Builder =
    setGroup(QUIET_GROUP).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)

internal fun Notification.Builder.applyScheduledQuietHours(context: Context): Notification.Builder =
    if (FeatureFlags.get(context).scheduledQuietHours().isQuietAt(LocalTime.now())) alertQuietly() else this

private const val QUIET_GROUP = "com.ganguydhrubo.aira.quiet"

/**
 * Foreground service: runs tasks on the Agent's virtual screen; the state and execution of a single task are in [TaskRun], and running tasks are registered in [TaskRegistry].
 * When the parallelTasks switch is off only one runs at a time, and tasks handed over from other conversations are queued behind (they are never dropped, wherever they come from);
 * when it is on, tasks of different conversations can run at the same time, each taking a virtual screen, with the limit in [ParallelCapability], and the excess is queued.
 * Each task has its own set of notifications (IDs and button request codes are separated by [TaskRun.slot], and buttons carry the conversation ID),
 * and the standing foreground notification is the progress notification of one of the tasks; when several tasks run at once it says "n tasks in progress".
 * While a task runs the screen stays on ([KeepAwake], changing no system setting or brightness); the target app is muted during the task (the original mode is persisted and restored at the next start after an abnormal exit),
 * the AgentLoop's gate is implemented by [TaskGate]: screen off/lock waits for unlock, and if an app is moved to the home screen or the phone operation helper disconnects it pauses until the user taps "Continue".
 * When the Agent asks for takeover or asks a question, a separate prominent notification is sent; see [Takeover] for the takeover flow.
 *
 * The foreground service type is specialUse: dataSync has a daily 6-hour cap on Android 15 and does not fit the meaning;
 * specialUse has no runtime limit, and only needs the subtype stated in the manifest.
 */
class TaskService : Service() {
    internal val taskState: TaskCenterState get() = (application as com.ganguydhrubo.aira.AiraApp).taskState
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** The switch read at the most recent start; when it is off the registry's limit is always 1. */
    @Volatile internal var parallel = false
    internal val center by lazy {
        val app = application as com.ganguydhrubo.aira.AiraApp
        val wsOf: (String) -> String = { id -> com.ganguydhrubo.aira.chat.WorkspaceResolver.resolveFor(app, id).wire }
        TaskCenter<TaskRun>(
            ::limit, { it.conversationId }, { it.key }, app.runStore,
            app.resources, app.followUpQueue,
            workspaceOf = { wsOf(it.conversationId) },
            resolveWorkspace = wsOf,
        ) { c, g ->
            TaskRun(c, g, this, scope, freeSlot(), parallel)
        }
    }
    internal val outbox get() = (application as com.ganguydhrubo.aira.AiraApp).outbox
    internal val localChannel by lazy { localDeliveryChannel(scheduled = false) }
    internal val scheduledLocalChannel by lazy { localDeliveryChannel(scheduled = true) }

    /** Which task the standing foreground notification belongs to; it stays after wrap-up until replaced by another task. */
    @Volatile internal var foreground: TaskRun? = null
    internal val notifyLock = Any()
    internal val workflowStarts = AtomicInteger()
    @Volatile internal var lastStartId = 0

    internal val clipLock get() = center.clipLock
    internal val takeoverQueue get() = center.takeoverQueue
    internal fun rememberRecord(run: TaskRun, recordId: String) = center.markRecord(run, recordId)
    /** The keep-screen-on lock shared by several tasks. */
    internal val wakeLock by lazy { SharedWakeLock(ScreenWakeLock(this)) }
    /** The CPU lock shared by several tasks (and dispatched workflow steps): keeps running with the screen off and in Doze; each holds one share, see [KeepAwake]. */
    internal val cpuWake by lazy { SharedWakeLock(CpuWakeLock(this, "Aira:run")) }

    internal fun reservePackage(pkg: String, runKey: String, stillUsed: () -> Boolean) = center.reserve(pkg, runKey, stillUsed)
    internal fun packageFree(pkg: String, runKey: String, stillUsed: () -> Boolean) = center.appFree(pkg, runKey, stillUsed)
    internal suspend fun awaitPackage(pkg: String, runKey: String, timeoutMs: Long, free: suspend () -> Boolean) =
        center.awaitApp(pkg, runKey, timeoutMs, free)

    internal fun interaction(threadId: String, source: ChannelPeer? = null): ChannelInteraction {
        val peer = source ?: ChannelPeer(LocalChannel.ID, "phone-owner", threadId)
        return ChannelInteraction(outbox, channelFor(peer), peer)
    }

    /** The page left in the background after the task ends (see [com.ganguydhrubo.aira.cap.web.PageKeeper]): while it is kept the service does not exit, and the foreground notification becomes its notification. */
    internal val keeper get() = (application as com.ganguydhrubo.aira.AiraApp).pageKeeper

    internal fun otherRunHasDisplay(run: TaskRun) = center.running().any { it !== run && it.displayId.value >= 0 }
    internal fun hasActiveRuns() = center.running().isNotEmpty()
    internal fun hasQueuedRuns() = center.queued().isNotEmpty()

    // ---------- Automatic relock after a task unlocks the phone ----------

    /** Relock duty: kept until the last running or queued task ends; stays attached until the system confirms it is locked. */
    internal val taskRelock = TaskRelock()
    internal val relockMutex = Mutex()

    internal val pocketGuard by lazy { com.ganguydhrubo.aira.pocket.PocketGuardManager(this) }

    internal fun publishRuns() {
        val r = center.runs()
        pocketGuard.setTasksActive(center.running().isNotEmpty())
        taskState._runs.value = r
        taskState._activeConversations.value = r.map { it.conversationId }
    }

    internal fun id(base: Int, run: TaskRun) = base + SLOT_STRIDE * run.slot

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        // The kept page changed: the notification changes with it; when it is closed and there is no task, leave the foreground and stop the service
        // Follow only "kept -> changed / closed": the "none" at the beginning does not count, so it does not race with a starting task to stop the service
        scope.launch {
            var had = false
            keeper.page.collect { p ->
                if (p == null && !had) return@collect
                had = p != null
                onKeptPage(p)
            }
        }
        // Runs that did not finish were already handled at app start; this is only one more pass (done once in the process), and it excludes the runs that are running right now
        if (!FeatureFlags.get(this).quitRequested()) {
            (application as com.ganguydhrubo.aira.AiraApp).runRecovery.recover(center.runs().map { RunId(it.key) }.toSet())
        }
    }

    internal fun waitKeyOf(intent: Intent) = intent.getIntExtra(EXTRA_WAIT_KEY, -1).takeIf { it >= 0 }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // A re-delivered old start request, a notification button or an external entry may reach here after a full exit: do not handle the action and do not let the service stay
        if (FeatureFlags.get(this).quitRequested()) {
            if (intent?.action == ACTION_START_TRIGGER) TriggerHandoffWake.release()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // A notification button carries the task ID and acts only on that task (it has no effect if the task has ended); an in-app button acts on the displayed task
        val run = if (intent?.hasExtra(EXTRA_RUN) == true) intent.getStringExtra(EXTRA_RUN)?.let(center::byKey) else taskState.shownRun
        when (intent?.action) {
            ACTION_START -> begin(intent.getStringExtra(EXTRA_GOAL).orEmpty(), intent.getStringExtra(EXTRA_CONVERSATION),
                messageId = intent.getStringExtra(EXTRA_MESSAGE_ID), brief = intent.getStringExtra(EXTRA_BRIEF))
            ACTION_ENQUEUE_FOLLOWUP -> {
                val thread = intent.getStringExtra(EXTRA_CONVERSATION)
                val text = intent.getStringExtra(EXTRA_GOAL).orEmpty()
                val id = intent.getStringExtra(EXTRA_MESSAGE_ID) ?: java.util.UUID.randomUUID().toString()
                val source = QueuedSource.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_SOURCE) }
                    ?: QueuedSource.Explicit
                if (thread != null && text.isNotBlank()) queueFollowUp(thread, text, id, source)
            }
            ACTION_DRAIN_FOLLOWUPS -> drainReady(intent.getStringExtra(EXTRA_CONVERSATION))
            // A task that starts running takes its own share of the CPU lock on the spot ([launch]); ones that are queued or not started because of pause also end here: the lock held up during dispatch can all be released
            ACTION_START_TRIGGER -> try {
                begin(intent.getStringExtra(EXTRA_GOAL).orEmpty(), intent.getStringExtra(EXTRA_CONVERSATION),
                    provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended),
                    triggerKey = intent.getStringExtra(EXTRA_TRIGGER_KEY),
                    triggerActionGoal = intent.getStringExtra(EXTRA_TRIGGER_ACTION),
                    triggerThreadId = intent.getStringExtra(EXTRA_TRIGGER_THREAD),
                    triggerCondition = intent.getStringExtra(EXTRA_TRIGGER_CONDITION))
            } finally { TriggerHandoffWake.release() }
            ACTION_START_WORKFLOW -> {
                workflowStarts.incrementAndGet()
                keepForeground()
                // Between the claim step and handing over to the task, the screen does not go to sleep either; once the step starts running the task's own share carries on
                val cpu = cpuWake.lease().also { it.acquire() }
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    val workflows = (application as com.ganguydhrubo.aira.AiraApp).workflows
                    val attemptId = intent.getStringExtra(EXTRA_WORKFLOW_ATTEMPT).orEmpty()
                    try {
                        val dispatch = withContext(Dispatchers.IO) {
                            workflows.store.claim(attemptId)?.also {
                                ConversationStore.shared(this@TaskService).setTitle(it.conversationId, it.step.title)
                            }
                        }
                        if (dispatch != null) {
                            if (teachingBlocks()) withContext(Dispatchers.IO) { workflows.complete(attemptId, false, "", "start_failed") }
                            else withContext(Dispatchers.Main) {
                                begin(getString(R.string.workflow_step_prompt, dispatch.step.instruction, dispatch.input, dispatch.previous),
                                    dispatch.conversationId, workflowAttemptId = dispatch.attemptId)
                            }
                        }
                    } catch (e: CancellationException) {
                        (application as com.ganguydhrubo.aira.AiraApp).workflowInterrupted(attemptId)
                        throw e
                    } catch (e: Exception) {
                        withContext(Dispatchers.IO) { workflows.complete(attemptId, false, "", "start_failed") }
                    } finally {
                        cpu.release()
                        if (workflowStarts.decrementAndGet() == 0 && !taskState._busy.value && keeper.page.value == null) stopSelf(lastStartId)
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_START_MCP -> intent.getStringExtra(EXTRA_MCP_ID)?.let { id ->
                if ((application as com.ganguydhrubo.aira.AiraApp).remoteTasks.claimStart(id)) {
                    begin(intent.getStringExtra(EXTRA_GOAL).orEmpty(), intent.getStringExtra(EXTRA_CONVERSATION),
                        provenance = RunProvenance(RunOrigin.Mcp,
                            Attendance.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_ATTENDANCE) } ?: Attendance.Unattended),
                        mcpExternalId = id)
                }
            }
            ACTION_START_CHANNEL -> {
                val peer = ChannelPeer(intent.getStringExtra(EXTRA_CHANNEL_ID).orEmpty(),
                    intent.getStringExtra(EXTRA_PEER_ID).orEmpty(), intent.getStringExtra(EXTRA_CONVERSATION).orEmpty())
                begin(intent.getStringExtra(EXTRA_GOAL).orEmpty(), peer.threadId,
                    provenance = RunProvenance(RunOrigin.Channel, Attendance.Reachable),
                    channelPeer = peer, channelMessageId = intent.getStringExtra(EXTRA_CHANNEL_MESSAGE_ID))
            }
            ACTION_CANCEL_MCP -> intent.getStringExtra(EXTRA_MCP_ID)?.let { id -> center.runs().firstOrNull { it.mcpExternalId == id } }
                ?.let { r -> if (center.cancelIfQueued(r)) cancelQueued(r) else r.cancel() }
            ACTION_CANCEL -> if (run != null && center.cancelIfQueued(run)) cancelQueued(run) else run?.cancel()
            ACTION_PAUSE_ALL -> stopForPause()
            ACTION_RESUME -> run?.resume()
            ACTION_TAKE_OVER -> run?.takeOver(waitKeyOf(intent))
            ACTION_HAND_BACK -> run?.handBack(waitKeyOf(intent))
            ACTION_FINISHED_MYSELF -> run?.finishedMyself(waitKeyOf(intent))
            ACTION_SKIP -> run?.skip(waitKeyOf(intent))
            ACTION_PUT_ASIDE -> run?.putAside(waitKeyOf(intent))
            ACTION_ANSWER -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REPLY)?.toString()
                    ?: intent.getStringExtra(EXTRA_ANSWER)
                if (!text.isNullOrBlank()) run?.answer(text.trim(), ::answerTooLate)
            }
            ACTION_CLOSE_KEPT_PAGE -> keeper.close(KeptPageClose.User)
            ACTION_APPROVE, ACTION_DECLINE -> {
                val key = if (intent.hasExtra(ConfirmationNotifier.EXTRA_REQUEST)) intent.getIntExtra(ConfirmationNotifier.EXTRA_REQUEST, 0) else null
                run?.confirm(if (intent.action == ACTION_APPROVE) ConfirmChoice.Once else ConfirmChoice.Deny, key)
            }
        }
        if (workflowStarts.get() == 0 && !taskState._busy.value && keeper.page.value == null) stopSelf(startId)
        return START_NOT_STICKY
    }

    /**
     * Redraw the notification according to the state right now. Many coroutines call it, so it is serialised and takes the latest state inside the lock:
     * otherwise a party holding an old state might send the notification again after the new state withdrew it.
     */
    internal fun refreshNotifications(run: TaskRun) {
        synchronized(notifyLock) {
            val shown = run.shownState() ?: return
            if (!shown.isActive() || center.isQueued(run)) return
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(id(ID_PROGRESS, run), progressNotification(run, shown))
            val attention = attentionNotification(run, shown)
            if (attention != null) nm.notify(id(ID_ATTENTION, run), attention) else nm.cancel(id(ID_ATTENTION, run))
        }
    }

    override fun onDestroy() {
        pocketGuard.close()
        TriggerHandoffWake.release()
        scope.cancel()
        // Without the service the process cannot be kept alive: the kept page is honestly closed and noted in the conversation
        keeper.close(KeptPageClose.AppExit)
        getSystemService(NotificationManager::class.java).cancel(ID_KEPT)
        if (center.runs().isNotEmpty()) {
            // After marking interrupted, clean up on the spot (schedule window, re-delivery, telling, writing into the conversation): the process is still alive, so do not wait for the next start; use the app-level scope so it finishes even without the service
            center.store.interruptUnfinished()
            val app = application as com.ganguydhrubo.aira.AiraApp
            center.runs().forEach { r -> r.workflowAttemptId?.let(app::workflowInterrupted) }
            center.runs().forEach { r -> r.mcpExternalId?.let { app.remoteTasks.ended(it, TaskState.Failed(tr(R.string.task_interrupted), FailKind.Interrupted), r.steers.value, r.runId.value, r.sharedFiles.value) } }
            (application as com.ganguydhrubo.aira.AiraApp).runRecovery.settleInterrupted()
            taskState._state.value = TaskState.Failed(tr(R.string.task_interrupted), FailKind.Interrupted)
            taskState._runs.value = emptyList()
            taskState._activeConversations.value = emptyList()
            taskState.shownRun = null
        }
        taskState._busy.value = false // even when wrap-up is cancelled it must not keep blocking new tasks
        runCatching { TriggerRuntime.recoverAfterServiceStop(this) }
            .onFailure { Log.w(TAG, "could not recover trigger windows after service stop", it) }
        super.onDestroy()
    }

    companion object {
        /** Create the notification channels; creating them again has no side effects. App-start recovery also uses it, so it does not depend on a service instance. */
        internal fun ensureChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            val names = mapOf(CHANNEL_PROGRESS to tr(R.string.channel_progress), CHANNEL_RESULT to tr(R.string.channel_result), CHANNEL_ATTENTION to tr(R.string.channel_attention))
            // The old result channel was created at a lower level and the app cannot raise it; use a new id and delete the old one so settings does not show an extra entry
            nm.deleteNotificationChannel(OLD_CHANNEL_RESULT)
            CHANNEL_IMPORTANCE.forEach { (id, importance) -> nm.createNotificationChannel(NotificationChannel(id, names.getValue(id), importance)) }
        }

        internal fun openApp(context: Context, threadId: String? = null): PendingIntent = PendingIntent.getActivity(
            context, threadId?.hashCode() ?: 0, openAppIntent(context, threadId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** Open Aira; when [threadId] is given go straight to that conversation. Shared by notifications and the floating capsule. */
        internal fun openAppIntent(context: Context, threadId: String? = null): Intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply { if (threadId != null) setIdentifier(threadId).putExtra(MainActivity.EXTRA_OPEN_CONVERSATION, threadId) }

        /** The next ID of a result notification when running in parallel (used in a cycle). */
        internal fun nextResultId() = ID_RESULT_FIRST + resultCount.getAndIncrement() % RESULT_IDS

        /**
         * Post results and hints as notifications (the one inside the service and the one used by app-start recovery are shared); [resultId] is the ID of the result notification.
         * When [ownResult] is false the result is not posted as a notification: the foreground is following this run and reports it (see [ownResultNotice]).
         */
        internal fun notifyDelivery(context: Context, delivery: Delivery, resultId: Int, scheduled: Boolean = false, ownResult: Boolean = true): SendOutcome {
            val nm = context.getSystemService(NotificationManager::class.java)
            when (delivery) {
                // When Aira is in the foreground (the user is looking at the chat page) the task-complete notification is not popped up, and the result is shown only in the app; the notification is kept only after switching to another app (#731).
                is Delivery.Result -> if (!MainActivity.foreground && ownResult) nm.notify(resultId, Notification.Builder(context, CHANNEL_RESULT)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(delivery.title)
                    .setContentText(delivery.text)
                    .setStyle(Notification.BigTextStyle().bigText(delivery.text))
                    .setContentIntent(openApp(context, delivery.threadId))
                    .setAutoCancel(true)
                    .apply { if (scheduled) applyScheduledQuietHours(context) }
                    .build())
                is Delivery.Notice -> nm.notify(nextResultId(), Notification.Builder(context, CHANNEL_RESULT)
                    .setSmallIcon(R.drawable.ic_notification).setContentTitle("Aira")
                    .setContentText(delivery.text).setContentIntent(openApp(context, delivery.threadId)).setAutoCancel(true)
                    .apply { if (scheduled) applyScheduledQuietHours(context) }
                    .build())
                is Delivery.Ask, is Delivery.Progress, is Delivery.Image -> {}
            }
            return SendOutcome.Delivered
        }

        /** The time limit for waiting for an answer to a follow-up question: handed to AgentLoop, and the number of minutes written on notifications and cards comes from here too. */
        const val INPUT_TIMEOUT_MS = AgentLoop.DEFAULT_INPUT_TIMEOUT_MS
        const val INPUT_TIMEOUT_MINUTES = INPUT_TIMEOUT_MS / 60_000
        const val ACTION_START = "com.ganguydhrubo.aira.task.START"
        const val ACTION_ENQUEUE_FOLLOWUP = "com.ganguydhrubo.aira.task.ENQUEUE_FOLLOWUP"
        const val ACTION_DRAIN_FOLLOWUPS = "com.ganguydhrubo.aira.task.DRAIN_FOLLOWUPS"
        const val ACTION_START_TRIGGER = "com.ganguydhrubo.aira.task.START_TRIGGER"
        internal const val ACTION_START_WORKFLOW = "com.ganguydhrubo.aira.task.START_WORKFLOW"
        internal const val EXTRA_WORKFLOW_ATTEMPT = "workflow_attempt"
        const val ACTION_START_MCP = "com.ganguydhrubo.aira.task.START_MCP"
        const val ACTION_START_CHANNEL = "com.ganguydhrubo.aira.task.START_CHANNEL"
        const val ACTION_CANCEL_MCP = "com.ganguydhrubo.aira.task.CANCEL_MCP"
        const val ACTION_CANCEL = "com.ganguydhrubo.aira.task.CANCEL"
        internal const val ACTION_PAUSE_ALL = "com.ganguydhrubo.aira.task.PAUSE_ALL"
        const val ACTION_RESUME = "com.ganguydhrubo.aira.task.RESUME"
        const val ACTION_TAKE_OVER = "com.ganguydhrubo.aira.task.TAKE_OVER"
        const val ACTION_HAND_BACK = "com.ganguydhrubo.aira.task.HAND_BACK"
        const val ACTION_FINISHED_MYSELF = "com.ganguydhrubo.aira.task.FINISHED_MYSELF"
        const val ACTION_SKIP = "com.ganguydhrubo.aira.task.SKIP"
        /** The system back key was pressed on the web takeover UI: leave it for now and go back to waiting for takeover. */
        const val ACTION_PUT_ASIDE = "com.ganguydhrubo.aira.task.PUT_ASIDE"
        /** The "which wait" carried by the takeover notification button, see [Takeover.waitKey]. */
        const val EXTRA_WAIT_KEY = "com.ganguydhrubo.aira.task.WAIT_KEY"
        const val ACTION_ANSWER = "com.ganguydhrubo.aira.task.ANSWER"
        const val ACTION_APPROVE = "com.ganguydhrubo.aira.task.APPROVE"
        /** Close the page left in the background after the task ends (the button on the notification). */
        const val ACTION_CLOSE_KEPT_PAGE = "com.ganguydhrubo.aira.task.CLOSE_KEPT_PAGE"
        const val ACTION_DECLINE = "com.ganguydhrubo.aira.task.DECLINE"
        /** From this many consecutive failures of a scheduled task (including this one), the result notification states the consecutive failures. */
        internal const val FAILURE_STREAK_NOTICE = 3
        internal const val EXTRA_GOAL = "goal"
        internal const val EXTRA_MESSAGE_ID = "message_id"
        internal const val EXTRA_BRIEF = "brief"
        internal const val EXTRA_SOURCE = "source"
        internal const val EXTRA_CONVERSATION = "conversation"
        internal const val EXTRA_TRIGGER_KEY = "trigger_key"
        internal const val EXTRA_TRIGGER_ACTION = "trigger_action"
        internal const val EXTRA_TRIGGER_THREAD = "trigger_thread"
        internal const val EXTRA_TRIGGER_CONDITION = "trigger_condition"
        internal const val EXTRA_MCP_ID = "mcp_id"
        internal const val EXTRA_ATTENDANCE = "attendance"
        internal const val EXTRA_CHANNEL_ID = "channel_id"
        internal const val EXTRA_PEER_ID = "peer_id"
        internal const val EXTRA_CHANNEL_MESSAGE_ID = "channel_message_id"
        internal const val EXTRA_ANSWER = "answer"
        /** The ID of the task the notification button belongs to ([TaskRun.key]). */
        const val EXTRA_RUN = "com.ganguydhrubo.aira.task.RUN"
        /** Wait at most this long for the user's answer to a confirmation, and when time is up treat it as not approved (the task does not hang forever when the user is away from the phone, and it never approves automatically). */
        const val CONFIRM_TIMEOUT_MS = 15 * 60_000L
        internal const val KEY_REPLY = "reply"
        const val CHANNEL_ATTENTION = "task_attention"
        const val CHANNEL_PROGRESS = "task_progress"
        const val CHANNEL_RESULT = "task_result_v2"
        internal const val OLD_CHANNEL_RESULT = "task_result"
        /** The level at which each notification channel was created; "needs you" (takeover, question, confirmation) and results pop up, and progress stays quiet. If the user lowers one later, the app cannot change it back. */
        internal val CHANNEL_IMPORTANCE = mapOf(
            CHANNEL_PROGRESS to NotificationManager.IMPORTANCE_LOW,
            CHANNEL_RESULT to NotificationManager.IMPORTANCE_HIGH,
            CHANNEL_ATTENTION to NotificationManager.IMPORTANCE_HIGH,
        )
        internal const val ID_PROGRESS = 1
        internal const val ID_RESULT = 2
        internal const val ID_ATTENTION = 3
        /** The standing notification of the page kept in the background (only one page globally, no slots). */
        internal const val ID_KEPT = 4
        /** The ID shared by the unlock guard and the relock failure warning (one globally, and the warning replaces the guard). */
        internal const val ID_RELOCK = 5
        /** Grace period of waiting for the home screen to be idle before relocking: if the user moved the home screen during the wait, lock only after this period with no further movement. */
        internal const val RELOCK_IDLE_GRACE_MS = 5_000L
        /** The number of times and the interval of waiting for the system to confirm after the relock action is sent. */
        internal const val RELOCK_POLL_TRIES = 20
        internal const val RELOCK_POLL_MS = 100L
        internal const val REQUEST_CLOSE_KEPT = 99
        /** The task notification ID and request code of slot n are both increased by n × this; the first slot is the same as when only one task runs. */
        internal const val SLOT_STRIDE = 100
        /** The range of result notification IDs when running in parallel, outside the slot IDs; used in a cycle, and at most this many are kept at once. */
        internal const val ID_RESULT_FIRST = 10_000
        internal const val RESULT_IDS = 1_000
        internal val resultCount = AtomicInteger()
        internal val TAKEOVER_QUEUED: String get() = tr(R.string.task_takeover_queued)
        internal const val TAG = "AiraTask"
        val TOO_OLD: String get() = tr(R.string.task_too_old)
        internal val PREPARING: String get() = tr(R.string.runtime_preparing)
        val SHELL_DIED: String get() = tr(R.string.task_shell_died)

        /** Which of the loop's states can be written out by publish. */
        internal fun loopMayPublish(state: TaskState) = state.isActive()

        /** Starts only the persisted, claimable workflow attempt named by this ID. */
        fun startWorkflow(context: Context, attemptId: String) {
            check(!FeatureFlags.get(context).quitRequested())
            context.startForegroundService(Intent(context, TaskService::class.java).setAction(ACTION_START_WORKFLOW)
                .putExtra(EXTRA_WORKFLOW_ATTEMPT, attemptId))
        }

        /**
         * Start a task; when another conversation is busy, queue it. When messageId is not null it is handled as a steer.
         * [goal] is the user's verbatim message; [brief] is the supplementary note attached when the foreground assigns work, which enters the task context as Aira's note and is not taken as the user's verbatim words.
         */
        fun start(context: Context, goal: String, conversationId: String? = null, messageId: String? = null, brief: String? = null) {
            if (FeatureFlags.get(context).quitRequested()) return
            context.startForegroundService(
                Intent(context, TaskService::class.java).setAction(ACTION_START)
                    .apply { startExtras(goal, conversationId, messageId, brief).forEach { (k, v) -> putExtra(k, v) } },
            )
        }

        /** The items carried by the request [start] sends; ones that are absent are not carried. */
        internal fun startExtras(goal: String, conversationId: String?, messageId: String?, brief: String?): List<Pair<String, String>> =
            listOfNotNull(EXTRA_GOAL to goal, conversationId?.let { EXTRA_CONVERSATION to it },
                messageId?.let { EXTRA_MESSAGE_ID to it }, brief?.let { EXTRA_BRIEF to it })

        /**
         * The user explicitly chose "queue": the caller first writes the verbatim message into the persistent ledger, and then lets the service claim it.
         * When starting the service in the background is blocked by the system, the queued item has also been saved safely and runs the next time the conversation is opened.
         * When [startIfIdle] is false it only writes to disk: the verbatim-message task is still waiting for a previous unrelated task to wrap up, and must not start ahead of it.
         */
        fun enqueueFollowUp(context: Context, conversationId: String, messageId: String, text: String,
            source: QueuedSource = QueuedSource.Explicit, startIfIdle: Boolean = true): Boolean {
            if (text.isBlank() || FeatureFlags.get(context).quitRequested() || AiraPause.get(context).paused()) return false
            val app = context.applicationContext as? com.ganguydhrubo.aira.AiraApp ?: return false
            val item = QueuedFollowUp(messageId, conversationId, text, System.currentTimeMillis(), source)
            if (!app.followUpQueue.add(item)) return false
            if (startIfIdle) runCatching {
                context.startService(
                    Intent(context, TaskService::class.java).setAction(ACTION_ENQUEUE_FOLLOWUP)
                        .putExtra(EXTRA_GOAL, text).putExtra(EXTRA_CONVERSATION, conversationId)
                        .putExtra(EXTRA_MESSAGE_ID, messageId).putExtra(EXTRA_SOURCE, source.name),
                )
            }
            return true
        }

        /** When a conversation is opened: if this conversation still has a queued next item and no task is running, let the service take one and start. */
        fun drainFollowUps(context: Context, conversationId: String) {
            if (FeatureFlags.get(context).quitRequested() || AiraPause.get(context).paused()) return
            val app = context.applicationContext as? com.ganguydhrubo.aira.AiraApp ?: return
            if (!app.followUpQueue.contains(conversationId)) return
            runCatching {
                context.startService(
                    Intent(context, TaskService::class.java).setAction(ACTION_DRAIN_FOLLOWUPS)
                        .putExtra(EXTRA_CONVERSATION, conversationId),
                )
            }
        }

        /** [checkGoal] is the read-only check target, [condition] is the user's original condition text for people to read; actions still use [goal]. */
        fun startTrigger(context: Context, goal: String, threadId: String, windowKey: String,
            checkGoal: String? = null, condition: String? = null) {
            if (FeatureFlags.get(context).quitRequested()) return
            val checking = checkGoal != null
            // Once the alarm broadcast ends the system no longer keeps the CPU on: keep it until the service has handled this start (see [TriggerHandoffWake])
            TriggerHandoffWake.hold(context)
            try {
                context.startForegroundService(Intent(context, TaskService::class.java).setAction(ACTION_START_TRIGGER)
                    .putExtra(EXTRA_GOAL, checkGoal ?: goal).putExtra(EXTRA_CONVERSATION, threadId)
                    .putExtra(EXTRA_TRIGGER_KEY, windowKey).putExtra(EXTRA_TRIGGER_THREAD, threadId)
                    .apply { if (checking) putExtra(EXTRA_TRIGGER_ACTION, goal).putExtra(EXTRA_TRIGGER_CONDITION, condition) })
            } catch (e: Exception) {
                TriggerHandoffWake.release()
                throw e
            }
        }

        /** A task handed over by a channel keeps the reply address; the message ID is persisted and de-duplicated by the registry. */
        fun startChannel(context: Context, peer: ChannelPeer, messageId: String, goal: String) {
            if (FeatureFlags.get(context).quitRequested()) return
            context.startForegroundService(Intent(context, TaskService::class.java).setAction(ACTION_START_CHANNEL)
                .putExtra(EXTRA_GOAL, goal).putExtra(EXTRA_CONVERSATION, peer.threadId)
                .putExtra(EXTRA_CHANNEL_ID, peer.channelId).putExtra(EXTRA_PEER_ID, peer.peerId)
                .putExtra(EXTRA_CHANNEL_MESSAGE_ID, messageId))
        }

        /** A task handed over by the computer ([RemoteTaskHub]): recorded in this [conversation], with the source recorded as MCP. */
        fun startMcp(context: Context, goal: String, conversation: String, externalId: String, attendance: Attendance) {
            if (FeatureFlags.get(context).quitRequested()) return
            context.startForegroundService(Intent(context, TaskService::class.java).setAction(ACTION_START_MCP)
                .putExtra(EXTRA_GOAL, goal).putExtra(EXTRA_CONVERSATION, conversation)
                .putExtra(EXTRA_MCP_ID, externalId).putExtra(EXTRA_ATTENDANCE, attendance.name))
        }

        fun cancelMcp(context: Context, externalId: String) {
            val state = (context.applicationContext as com.ganguydhrubo.aira.AiraApp).taskState
            if (state.runs.value.none { it.mcpExternalId == externalId }) return
            context.startService(Intent(context, TaskService::class.java).setAction(ACTION_CANCEL_MCP)
                .putExtra(EXTRA_MCP_ID, externalId))
        }

        /**
         * The user has just paused Aira (the marker is already written): the persistent queue is cleared; if the service still has tasks (running or queued), stop them all.
         * After that [pausedBlocks] at the service door blocks anything new from starting.
         */
        fun pauseAll(context: Context) {
            val app = context.applicationContext as? com.ganguydhrubo.aira.AiraApp ?: return
            app.followUpQueue.clear()
            if (app.taskState.runs.value.isEmpty()) return
            runCatching { context.startService(Intent(context, TaskService::class.java).setAction(ACTION_PAUSE_ALL)) }
        }

        /** [runKey] see [send]; an in-app button carries the task ID of the conversation on screen, so it never lands on another task. */
        fun cancel(context: Context, runKey: String? = null) = send(context, ACTION_CANCEL, runKey = runKey)

        /** The user tapped "Continue": the app that was moved away is moved back to Aira's screen. */
        fun resume(context: Context, runKey: String? = null) = send(context, ACTION_RESUME, runKey = runKey)

        /** "I'll handle it": move the app to the home screen and restore its sound. */
        fun takeOver(context: Context, waitKey: Int? = null, runKey: String? = null) = send(context, ACTION_TAKE_OVER, waitKey, runKey)

        /** "Done": move back to the virtual screen, mute again, and the Agent first reads the screen to verify before continuing. */
        fun handBack(context: Context, waitKey: Int? = null, runKey: String? = null) = send(context, ACTION_HAND_BACK, waitKey, runKey)

        /** "I finished it myself": move back to the virtual screen, and the Agent only verifies the result and ends. */
        fun finishedMyself(context: Context, waitKey: Int? = null, runKey: String? = null) =
            send(context, ACTION_FINISHED_MYSELF, waitKey, runKey)

        /** "Skip": do not handle this step; the Agent receives "no handback happened" and then changes approach or reports honestly. */
        fun skip(context: Context, waitKey: Int? = null, runKey: String? = null) = send(context, ACTION_SKIP, waitKey, runKey)

        fun putAside(context: Context, waitKey: Int? = null, runKey: String? = null) = send(context, ACTION_PUT_ASIDE, waitKey, runKey)

        /** Answer the Agent's question (ask_user). */
        fun answer(context: Context, text: String, runKey: String? = null) {
            if (!stateFor(context, runKey).isActive()) return
            context.startService(
                Intent(context, TaskService::class.java).setAction(ACTION_ANSWER).putExtra(EXTRA_ANSWER, text)
                    .apply { if (runKey != null) putExtra(EXTRA_RUN, runKey) },
            )
        }

        /** Approve the declaration with ID [key] ([ConfirmationNotifier.requestKey]); it does not count when it has already been replaced by another declaration. */
        fun approve(context: Context, key: Int, runKey: String? = null) = confirm(context, ACTION_APPROVE, key, runKey)

        /** Do not approve: the Agent does not try this operation again, reports the current situation and ends. */
        fun decline(context: Context, key: Int, runKey: String? = null) = confirm(context, ACTION_DECLINE, key, runKey)

        internal fun confirm(context: Context, action: String, key: Int, runKey: String?) {
            if (!stateFor(context, runKey).isActive()) return
            context.startService(
                Intent(context, TaskService::class.java).setAction(action).putExtra(ConfirmationNotifier.EXTRA_REQUEST, key)
                    .apply { if (runKey != null) putExtra(EXTRA_RUN, runKey) },
            )
        }

        /** The state of that task right now; Idle when the task is no longer there (the action is void). When [runKey] is empty it is the displayed task. */
        internal fun stateFor(context: Context, runKey: String?): TaskState {
            val state = (context.applicationContext as com.ganguydhrubo.aira.AiraApp).taskState
            return if (runKey == null) state.state.value else state.runs.value.firstOrNull { it.key == runKey }?.state?.value ?: TaskState.Idle
        }

        /** When [runKey] is empty it acts on the displayed task, otherwise only on that task. */
        internal fun send(context: Context, action: String, waitKey: Int? = null, runKey: String? = null) {
            if (!stateFor(context, runKey).isActive()) return
            context.startService(
                Intent(context, TaskService::class.java).setAction(action).apply {
                    if (waitKey != null) putExtra(EXTRA_WAIT_KEY, waitKey)
                    if (runKey != null) putExtra(EXTRA_RUN, runKey)
                },
            )
        }

        internal fun TaskState.isActive() = when (this) {
            TaskState.Idle, is TaskState.Succeeded, is TaskState.Failed, TaskState.Cancelled -> false
            else -> true
        }

        internal fun resultDelivery(deliveryId: String, threadId: String, end: TaskState, failureStreak: Int?): Delivery.Result {
            val (title, text) = describe(end)
            return if (failureStreak == null) Delivery.Result(deliveryId, threadId, text, title = title)
            else Delivery.Result(deliveryId, threadId, "$text\n${tr(R.string.trigger_failed_streak_hint)}",
                title = tr(R.string.trigger_failed_streak, failureStreak))
        }

        /** Title and body of the notification; [appLabel] changes the package name into the app name. */
        internal fun describe(state: TaskState, appLabel: (String) -> String = { it }): Pair<String, String> = when (state) {
            TaskState.Idle -> "Aira" to ""
            is TaskState.Running -> tr(R.string.task_running) to (state.progress?.let(StatusCopy::progress) ?: when {
                state.step == 0 -> state.note
                else -> tr(R.string.task_step_note, state.step, state.note).trimEnd(':', ' ')
            })
            is TaskState.Held -> when {
                state.reason == TaskGate.LOCKED -> tr(R.string.task_wait_unlock) to tr(R.string.task_wait_unlock_body)
                state.reason.queued -> tr(R.string.chat_queued) to state.reason.why
                state.reason.resumable -> tr(R.string.chat_paused) to state.reason.why
                else -> tr(R.string.chat_waiting_for_you) to state.reason.why
            }
            is TaskState.WaitingTakeover -> tr(R.string.takeover_title) to state.message
            is TaskState.WaitingInput -> tr(R.string.input_title) to state.prompt
            is TaskState.WaitingConfirmation -> ConfirmationCopy.title(state.request) to ConfirmationCopy.body(state.request, appLabel(state.request.app))
            is TaskState.Succeeded ->
                if (!state.doubtful) tr(R.string.task_done) to state.answer
                else tr(R.string.chat_unverified) to (state.note?.let { tr(R.string.task_reason, it) + "\n" }.orEmpty() + state.answer)
            is TaskState.Failed -> tr(R.string.task_not_done) to state.reason
            TaskState.Cancelled -> tr(R.string.task_stopped) to tr(R.string.task_stopped_body)
        }
    }
}

package com.ganguydhrubo.aira.core.frontdesk

import com.ganguydhrubo.aira.core.agent.TaskState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The stage a task is in, in the front desk's eyes. */
enum class DeskTaskPhase { Running, Queued, NeedsYou, Done, Failed, Cancelled }

/** For tasks in progress or needing your attention, record at most this many recent progress notes. */
const val DESK_RECENT_LINES = 3

/** For a task's whole run record at most this many steps (for viewing when the progress bar is expanded); earlier ones are dropped. */
const val DESK_STEPS_MAX = 60

/** One step a task went through: [text] has details stripped and is shortened, [atMs] is when this step was first seen. */
data class DeskStep(val text: String, val atMs: Long)

/**
 * What a task is waiting for the user to do right now: when [action] is null it is asking a question ([prompt]; when [options] is not empty they are the choices);
 * otherwise the user must do something (confirm, take over, make a precondition true), and [prompt] is the explanation the task gave (it may be absent). [prompt] is the original text, not stripped or cut.
 */
data class DeskNeed(val prompt: String?, val options: List<String>? = null, val action: ActionKind? = null)

/**
 * A task as listed by the front desk: [line] is the current one-sentence line (details stripped), [position] is the queue position when queued (from 1);
 * [recent] is the last few distinct progress notes when in progress or needing your attention (details stripped, newest last, at most [DESK_RECENT_LINES]).
 * [goal] is the original words handed to the background; [startedAt] is when it started (null when queued); [steps] is every step taken up to now
 * (at most [DESK_STEPS_MAX], newest last); [need] is what it is waiting for you to do when it needs your attention; [updatedAt] is the time of the latest change.
 */
data class DeskTaskView(
    val taskId: String,
    val title: String,
    val state: DeskTaskPhase,
    val line: String?,
    val position: Int?,
    val recent: List<String> = emptyList(),
    val goal: String? = null,
    val startedAt: Long? = null,
    val steps: List<DeskStep> = emptyList(),
    val need: DeskNeed? = null,
    val updatedAt: Long = 0L,
)

/**
 * A front desk resident in one conversation: subscribes by task id to the tasks it dispatched, lines up the changes worth saying (see [DeskEvents], [ReportPolicy])
 * in order of occurrence, and hands them one by one to the entry point currently attached, [DeskSurface]; when no entry point is online they go to [DeskSink].
 * The front desk itself does not speak or hold a model: how to say it is decided by each entry point.
 *
 * Delivery rules: only one at a time, and the next is sent only after the previous one is delivered (the entry point has finished saying it); when an entry point is interrupted partway, this one goes to the entry point that takes over later,
 * or to the sink if there is none, and each is delivered only once.
 */
class FrontDesk(
    private val conversationId: String,
    private val scope: CoroutineScope,
    private val tasks: DeskTaskPort,
    private val ledger: DeskLedger,
    private val policy: ReportPolicy,
    private val sink: DeskSink,
    /** The clock used to record the time of each step; replaced by a fake one in tests. */
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val reports = Channel<DeskReport>(Channel.UNLIMITED)
    private val tracked = HashSet<String>()
    private val views = MutableStateFlow<List<DeskTaskView>>(emptyList())

    private val current = MutableStateFlow<DeskSurface?>(null)
    private val surface: DeskSurface? get() = current.value

    /** The entry point currently attached; null after it disconnects. Other entry points can use it to attach when it is free, without grabbing the one in use (such as a call). */
    val attached: StateFlow<DeskSurface?> = current.asStateFlow()

    /** The tasks the front desk dispatched in this conversation and their stages, in order of dispatch; finished ones stay in the list, marked with the matching final state. */
    val active: StateFlow<List<DeskTaskView>> = views.asStateFlow()

    init {
        scope.launch { for (report in reports) deliver(report) }
    }

    /** Attach an entry point (replacing the one attached before); closing the returned handle disconnects, and later reports go to the sink. */
    fun attach(surface: DeskSurface): AutoCloseable {
        current.value = surface
        return AutoCloseable { current.compareAndSet(surface, null) }
    }

    /** Start following a task just dispatched (the ledger was already filled by the dispatcher); the same task is followed only once, and unknown ids are ignored. */
    fun track(taskId: String, title: String) {
        follow(taskId, title, report = true)
    }

    /** Whether this task is in this front desk's follow-up (handed to it after dispatch, or picked back up when the conversation was reopened). */
    fun tracks(taskId: String): Boolean = synchronized(tracked) { taskId in tracked }

    /**
     * The user answers directly in the UI the question this task is asking (tapped an option on the question card); tasks not followed by this front desk are not recognised.
     * Returns whether the task accepted it.
     */
    fun answer(taskId: String, words: String): Boolean = tracks(taskId) && tasks.answer(taskId, words)

    /** The user tapped stop on this task in the UI; tasks not followed by this front desk are not recognised. Returns whether it stopped. */
    fun cancel(taskId: String): Boolean = tracks(taskId) && tasks.cancel(taskId)

    /**
     * When the conversation is reopened, pick back up the tasks dispatched before: fill the ledger again, re-subscribe those still running and report only later changes;
     * finished ones are only marked with their final state and not reported again.
     */
    fun restore(entries: List<DeskTaskEntry>) {
        for (entry in entries) {
            if (ledger.get(entry.taskId) == null) ledger.add(entry)
            follow(entry.taskId, entry.title, report = false)
        }
    }

    /** When [report] is false the current state is used only to mark the stage and not reported as a change (these were said long ago when picking back up). */
    private fun follow(taskId: String, title: String, report: Boolean) {
        val states = tasks.state(taskId) ?: return
        synchronized(tracked) { if (!tracked.add(taskId)) return }
        val current = states.value
        updateView(taskId, title, current)
        // When picking back up, finished ones are only marked with the final state; one that finished right after dispatch (failed quickly) reports this one as usual.
        if (!report && current is TaskState.Terminal) return
        scope.launch {
            var previous: TaskState? = if (report) null else current
            // Stop subscribing once the final-state entry is received; later changes in the state flow are ignored.
            states.transformWhile { emit(it); it !is TaskState.Terminal }.collect { next ->
                val event = DeskEvents.classify(taskId, previous, next)
                previous = next
                updateView(taskId, title, next)
                if (event != null && policy.shouldReport(event)) reports.trySend(DeskReport(event, title))
            }
        }
    }

    private fun updateView(taskId: String, title: String, state: TaskState) {
        val now = clock()
        views.update { list ->
            // Just dispatched and the task service has not taken it over yet (Idle): if not in the start queue it is starting, not queued (otherwise the card first flashes "Queued" and the front desk also says it is still queued)
            val phase = if (state == TaskState.Idle && tasks.queuePosition(taskId) == null) DeskTaskPhase.Running else deskPhaseOf(state)
            val line = lineOf(state)
            val old = list.firstOrNull { it.taskId == taskId }
            val before = old?.recent.orEmpty()
            val moving = phase == DeskTaskPhase.Running || phase == DeskTaskPhase.NeedsYou
            val recent = if (line != null && moving) {
                // A repeated line moves to the end and is not recorded twice.
                (before - line + line).takeLast(DESK_RECENT_LINES)
            } else {
                before
            }
            // Whole run: only a line that differs from the previous step counts as a new step
            val steps = old?.steps.orEmpty().let { s ->
                if (line != null && moving && s.lastOrNull()?.text != line) (s + DeskStep(line, now)).takeLast(DESK_STEPS_MAX) else s
            }
            val startedAt = old?.startedAt ?: now.takeIf { phase != DeskTaskPhase.Queued }
            val changed = old == null || old.state != phase || old.line != line
            val view = DeskTaskView(
                taskId, title, phase, line, null, recent,
                goal = old?.goal ?: ledger.get(taskId)?.words?.ifBlank { null },
                startedAt = startedAt, steps = steps, need = needOf(state),
                updatedAt = if (changed) now else old!!.updatedAt,
            )
            val replaced = if (old != null) list.map { if (it.taskId == taskId) view else it } else list + view
            // When one task starts, those queued behind it move forward, so the queue positions are re-fetched as a whole each time.
            replaced.map { it.copy(position = if (it.state == DeskTaskPhase.Queued) tasks.queuePosition(it.taskId) else null) }
        }
    }

    /** What it is waiting for you to do when it needs your attention; null when it is not waiting for you. The explanation is the original text (the question card needs it in full, so options and names in quotes are kept). */
    private fun needOf(state: TaskState): DeskNeed? = when (state) {
        is TaskState.WaitingInput -> DeskNeed(state.prompt.trim().ifBlank { null }, state.options?.takeIf { it.isNotEmpty() })
        is TaskState.WaitingConfirmation -> DeskNeed(null, action = ActionKind.Confirm)
        is TaskState.WaitingTakeover -> DeskNeed(state.message.trim().ifBlank { null }, action = ActionKind.Takeover)
        is TaskState.Held -> if (state.reason.needsYou) DeskNeed(state.reason.why.trim().ifBlank { null }, action = ActionKind.Prerequisite) else null
        else -> null
    }

    private suspend fun deliver(report: DeskReport) {
        var interrupted: DeskSurface? = null
        while (true) {
            val target = surface?.takeIf { it !== interrupted }
            if (target == null) {
                record(report)
                return
            }
            try {
                if (!target.deliver(report)) record(report)
                return
            } catch (e: CancellationException) {
                // When the front desk itself is closed it exits as usual; otherwise the entry point was interrupted by the user, and this one is sent somewhere else.
                currentCoroutineContext().ensureActive()
                interrupted = target
            } catch (e: Exception) {
                record(report)
                return
            }
        }
    }

    private suspend fun record(report: DeskReport) {
        try {
            sink.record(conversationId, report)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A fallback write failing only loses this one; it must not stop the delivery coroutine and lose all later reports.
        }
    }

    private fun lineOf(state: TaskState): String? = when (state) {
        is TaskState.Running -> deskLine(state.narration)
        is TaskState.Held -> if (state.reason.queued) null else deskLine(state.reason.why)
        is TaskState.WaitingInput -> deskLine(state.prompt)
        is TaskState.WaitingTakeover -> deskLine(state.message)
        is TaskState.Succeeded -> deskLine(state.answer)
        is TaskState.Failed -> deskLine(state.reason)
        else -> null
    }
}

/** What kind the task is in the front desk's eyes (in progress, queued, needs your attention, done, failed, cancelled); the task board and the phone front desk share this set. */
fun deskPhaseOf(state: TaskState): DeskTaskPhase = when (state) {
    TaskState.Idle -> DeskTaskPhase.Queued
    is TaskState.Running -> DeskTaskPhase.Running
    is TaskState.Held -> when {
        state.reason.queued -> DeskTaskPhase.Queued
        state.reason.needsYou -> DeskTaskPhase.NeedsYou
        else -> DeskTaskPhase.Running
    }
    is TaskState.WaitingInput, is TaskState.WaitingConfirmation, is TaskState.WaitingTakeover -> DeskTaskPhase.NeedsYou
    is TaskState.Succeeded -> DeskTaskPhase.Done
    is TaskState.Failed -> DeskTaskPhase.Failed
    TaskState.Cancelled -> DeskTaskPhase.Cancelled
}

package com.ganguydhrubo.aira.frontdesk

import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskPort
import com.ganguydhrubo.aira.core.frontdesk.DispatchOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The note the front desk adds for the background is at most this many characters, longer is cut (a note is only a supplement and should not run far longer than the user's own words). */
const val DESK_NOTE_MAX_CHARS = 1_000

/** A dispatched task not registered in the task service for this long (service not up, blocked) is treated as not started. */
const val DESK_START_TIMEOUT_MS = 60_000L

/** Take the first [max] chars without splitting one character (such as an emoji taking two chars) in half. */
internal fun String.takeWhole(max: Int): String {
    if (length <= max) return this
    val end = if (max > 0 && this[max - 1].isHighSurrogate() && this[max].isLowSurrogate()) max - 1 else max
    return substring(0, end)
}

/** A background task that is running or queued, as the port sees it; in the product it wraps [com.ganguydhrubo.aira.task.TaskRun]. */
interface DeskRun {
    val conversationId: String
    /** This run's id in the task service; the runs opened one after another in the same child conversation each differ. */
    val key: String
    val state: StateFlow<TaskState>

    /** Add a sentence from the user; returns true if the task accepted it. */
    fun steer(words: String): Boolean
    fun answer(words: String)
    fun cancel()
}

/**
 * The front desk's task port: each job opens a new child conversation (attached under the front desk conversation) and hands the user's original words and the front desk's note to the task service separately;
 * the task id is the child conversation id. A new child conversation certainly has no task, so when the service receives it, it starts or queues as a new task, and the note is not dropped as an interjection.
 *
 * The task service registers tasks asynchronously, so this class keeps its own copy of each job's state: first Idle, then it follows the task's state once registered, and stops at the end;
 * if not registered within [startTimeoutMs] it is recorded as not started. For a child conversation picked back up when a conversation is reopened: if the task is still there it follows it; if the task is gone it gives the final state by the outcome
 * recorded in the child conversation's last round; if not even an outcome was recorded (the process died midway) it is simply recorded as interrupted ([interrupted]), without waiting for registration and without taking a parallel slot.
 *
 * [runs]/[current] are the tasks running and queued in the task service right now (queued ones in order), [start] hands one to the task service, and [parallelLimit] is how many can run at the same time right now.
 */
class AppDeskTaskPort(
    private val conversations: ConversationStore,
    private val runs: Flow<List<DeskRun>>,
    private val current: () -> List<DeskRun>,
    private val start: (words: String, conversationId: String, brief: String?) -> Unit,
    private val parallelLimit: () -> Int,
    private val scope: CoroutineScope,
    private val notStarted: () -> String,
    private val interrupted: () -> String,
    private val startTimeoutMs: Long = DESK_START_TIMEOUT_MS,
) : DeskTaskPort {
    /** [adopted]: not dispatched here but picked back up when the conversation was reopened; whether it is in the service is judged only by the service's copy, and it is not treated as a placeholder just dispatched. */
    private class Followed(val state: MutableStateFlow<TaskState>, val queuedAt: Int?, val adopted: Boolean = false) {
        /** The task service has already seen it. */
        @Volatile var seen = false
        /** Which run it follows (only set once registered in the task service); runs opened later in the child conversation are not it. */
        @Volatile var runKey: String? = null
    }

    private val followed = HashMap<String, Followed>()

    override fun dispatch(words: String, note: String, parentConversation: String): DispatchOutcome =
        startIn(openChild(parentConversation), words, note)

    /** While files are placed in the child conversation's workspace this lock is not held (copying may take a while); only once placed does it start or queue by the parallelism at that moment. */
    override suspend fun dispatchWithFiles(parentConversation: String, prepare: suspend (child: String) -> String?): DispatchOutcome {
        val child = openChild(parentConversation)
        val words = try {
            prepare(child)
        } catch (e: CancellationException) {
            runCatching { conversations.delete(child) }
            throw e
        } catch (e: Exception) {
            runCatching { conversations.delete(child) }
            return DispatchOutcome.Failed(e.message ?: e::class.simpleName ?: "prepare_failed")
        }
        if (words.isNullOrBlank()) {
            runCatching { conversations.delete(child) }
            return DispatchOutcome.Failed("files_not_ready")
        }
        return startIn(child, words, "")
    }

    /** Open a new child conversation attached under the front desk conversation [parentConversation]. */
    private fun openChild(parentConversation: String): String =
        conversations.newConversation().also { conversations.setDeskParent(it, parentConversation) }

    /** Start (or queue) this job in child conversation [child]; if not handed to the task service, delete the child conversation. */
    @Synchronized
    private fun startIn(child: String, words: String, note: String): DispatchOutcome {
        val outcome = predict(child)
        val entry = Followed(MutableStateFlow(TaskState.Idle), (outcome as? DispatchOutcome.Queued)?.position)
        followed[child] = entry
        try {
            start(words, child, note.trim().takeWhole(DESK_NOTE_MAX_CHARS).ifBlank { null })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            followed.remove(child)
            runCatching { conversations.delete(child) }
            return DispatchOutcome.Failed(e.message ?: e::class.simpleName ?: "start_failed")
        }
        mirror(child, entry)
        return outcome
    }

    /** Predicted by the task service's rules: if those running (including ones just dispatched here and not yet registered) are under the limit it starts, otherwise it queues behind those already queued. */
    private fun predict(child: String): DispatchOutcome {
        val live = current()
        val unseen = followed.values.filter { !it.adopted && !it.seen && it.state.value !is TaskState.Terminal }
        val running = live.count { !it.queued() && it.state.value !is TaskState.Terminal } + unseen.count { it.queuedAt == null }
        val queued = live.count { it.queued() } + unseen.count { it.queuedAt != null }
        return if (running < parallelLimit().coerceAtLeast(1)) DispatchOutcome.Started(child)
        else DispatchOutcome.Queued(child, queued + 1)
    }

    @Synchronized
    override fun state(taskId: String): StateFlow<TaskState>? {
        followed[taskId]?.let { return it.state.asStateFlow() }
        // Not dispatched here: only child conversations attached under some front desk conversation are recognised (picked back up when a conversation is reopened).
        if (conversations.deskParent(taskId) == null) return null
        val live = current().firstOrNull { it.conversationId == taskId }
        val initial = live?.state?.value ?: ended(taskId) ?: TaskState.Failed(interrupted(), FailKind.Interrupted)
        val entry = Followed(MutableStateFlow(initial), null, adopted = true)
        entry.runKey = live?.key
        followed[taskId] = entry
        if (initial !is TaskState.Terminal) mirror(taskId, entry, live)
        return entry.state.asStateFlow()
    }

    @Synchronized
    override fun followedTaskOf(runKey: String): String? = followed.entries.firstOrNull { it.value.runKey == runKey }?.key

    override fun queuePosition(taskId: String): Int? {
        val live = current()
        val run = live.firstOrNull { it.conversationId == taskId }
        if (run != null) {
            if (!run.queued()) return null
            return live.filter { it.queued() }.indexOfFirst { it.conversationId == taskId } + 1
        }
        val entry = synchronized(this) { followed[taskId] } ?: return null
        return entry.queuedAt?.takeIf { !entry.seen && entry.state.value !is TaskState.Terminal }
    }

    override fun steer(taskId: String, words: String): Boolean {
        val run = live(taskId) ?: return false
        if (run.state.value !is TaskState.Running) return false
        return run.steer(words)
    }

    override fun answer(taskId: String, words: String): Boolean {
        val run = live(taskId) ?: return false
        if (run.state.value !is TaskState.WaitingInput) return false
        run.answer(words)
        return true
    }

    override fun cancel(taskId: String): Boolean {
        val run = live(taskId) ?: return false
        if (run.state.value is TaskState.Terminal) return false
        run.cancel()
        return true
    }

    @Synchronized
    private fun live(taskId: String): DeskRun? {
        val entry = followed[taskId] ?: return null
        if (entry.state.value is TaskState.Terminal) return null
        val runKey = entry.runKey ?: return null
        return current().firstOrNull { it.conversationId == taskId && it.key == runKey }
    }

    /** Wait for the task to register in the service, then follow its state and stop at the end; if never registered, use the outcome recorded in the child conversation, and if none, record it as not started. */
    private fun mirror(child: String, entry: Followed, adoptedRun: DeskRun? = null) {
        scope.launch {
            val run = adoptedRun ?: withTimeoutOrNull(startTimeoutMs) {
                runs.mapNotNull { list -> list.firstOrNull { it.conversationId == child } }.first()
            }
            if (run == null) {
                entry.state.value = ended(child) ?: TaskState.Failed(notStarted(), FailKind.Environment)
                return@launch
            }
            entry.runKey = run.key
            entry.seen = true
            run.state.transformWhile { emit(it); it !is TaskState.Terminal }.collect { entry.state.value = it }
        }
    }

    /** The outcome recorded in the child conversation's last round; null when no round has been recorded yet. A failure source is not stored in a round, and a failure is always recorded as an environment failure. */
    private fun ended(child: String): TaskState.Terminal? {
        val last: Turn = conversations.turns(child).lastOrNull { it.userText.isNotBlank() } ?: return null
        return when (last.status) {
            "succeeded" -> TaskState.Succeeded(last.outcome)
            "unverified" -> TaskState.Succeeded(last.outcome, verified = false, note = last.note)
            "cancelled" -> TaskState.Cancelled
            else -> TaskState.Failed(last.outcome, FailKind.Environment)
        }
    }

    private fun DeskRun.queued(): Boolean = (state.value as? TaskState.Held)?.reason?.queued == true
}

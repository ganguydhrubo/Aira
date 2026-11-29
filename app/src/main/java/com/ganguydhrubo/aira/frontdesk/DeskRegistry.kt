package com.ganguydhrubo.aira.frontdesk

import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.frontdesk.DESK_LINE_MAX_CHARS
import com.ganguydhrubo.aira.core.frontdesk.DeskBackground
import com.ganguydhrubo.aira.core.frontdesk.DeskLedger
import com.ganguydhrubo.aira.core.frontdesk.DeskSink
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskEntry
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskPort
import com.ganguydhrubo.aira.core.frontdesk.DeskToolExecutor
import com.ganguydhrubo.aira.core.frontdesk.DeskWords
import com.ganguydhrubo.aira.core.frontdesk.FrontDesk
import com.ganguydhrubo.aira.core.frontdesk.ReportPolicy
import com.ganguydhrubo.aira.core.frontdesk.deskBackground
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.task.SteerNote
import com.ganguydhrubo.aira.task.SteerState
import com.ganguydhrubo.aira.task.TaskRun
import com.ganguydhrubo.aira.task.TaskService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.coroutines.CoroutineContext

/**
 * One resident front desk per conversation, built lazily by conversation id: when built, tasks dispatched before are picked back up from the `deskTasks` noted in the conversation.
 * Each entry point (chat page, voice call...) gets the same front desk from here, its tool executor, and the background before each model call; when the conversation is deleted its front desk is closed with it.
 * Each front desk runs in its own [SupervisorJob] scope, and a coroutine error in one front desk does not affect others.
 */
class DeskRegistry(
    private val conversations: ConversationStore,
    private val tasks: DeskTaskPort,
    private val sink: DeskSink,
    private val memory: suspend (String) -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
    context: CoroutineContext = Dispatchers.Default,
) {
    constructor(app: AiraApp) : this(app, CoroutineScope(SupervisorJob() + Dispatchers.Default))

    private constructor(app: AiraApp, scope: CoroutineScope) : this(
        app.conversations,
        AppDeskTaskPort(
            app.conversations,
            app.taskState.runs.map { list -> list.map { TaskRunDesk(app, it) } },
            { app.taskState.runs.value.map { TaskRunDesk(app, it) } },
            { words, child, brief -> TaskService.start(app, words, child, brief = brief) },
            // The limit the task service works out and publishes each time it decides to start or queue; both sides look at the same number.
            { app.taskState.parallelLimit.value.max },
            scope,
            { tr(R.string.desk_task_not_started) },
            { tr(R.string.task_interrupted) },
        ),
        DeskNotifier(app.conversations) { DeskNotifier.post(app, it) },
        AppDeskMemory(
            { app.memory.settings().switches.value.useMemory },
            { app.memory.store().let { it.reloadIfNeeded(); it.items.value } },
        )::recall,
    )

    private val root = SupervisorJob()
    private val scope = CoroutineScope(root + context)

    private class Desk(val desk: FrontDesk, val ledger: DeskLedger, val scope: CoroutineScope)

    private val desks = HashMap<String, Desk>()

    init {
        scope.launch { conversations.deletions.collect(::forget) }
    }

    /** The front desk of this conversation; built the first time it is needed, and tasks noted in the conversation are picked back up. */
    fun desk(conversationId: String): FrontDesk = entry(conversationId).desk

    /**
     * A front desk tool executor for one entry point: shares the ledger with the front desk, and dispatched tasks are handed to the front desk to follow.
     * [words] is supplied by the entry point (checking that this stretch was really said by the user at this entry point, and handing over the whole sentence it sits in).
     */
    fun executor(conversationId: String, words: DeskWords): DeskToolExecutor {
        val entry = entry(conversationId)
        return DeskToolExecutor(tasks, entry.ledger, words, clock, conversationId) { entry.desk.track(it.taskId, it.title) }
    }

    /** The background prepared for the front desk before each model call: this conversation's task board and the related memory for this utterance. */
    fun background(conversationId: String): DeskBackground =
        deskBackground({ desk(conversationId).active.value }, memory)

    /**
     * When run [runKey] ends with [end], whether a front desk is following this run right now and will say this outcome (said in the chat if the page is open,
     * otherwise a notification is sent as a fallback). If so the front desk is the only voice, and the task no longer sends its own "task done".
     * Not counted: another run opened directly in a child conversation (the port is not following it), the front desk conversation already deleted (the front desk was closed), not picked back up after a process restart,
     * cancelled by the user (the front desk does not say it), and not yet finished.
     */
    fun reportsEnding(runKey: String, end: TaskState): Boolean {
        if (end !is TaskState.Terminal || !ReportPolicy.saysEnding(end)) return false
        val taskId = tasks.followedTaskOf(runKey) ?: return false
        return synchronized(desks) { desks.values.any { it.desk.tracks(taskId) } }
    }

    /** The conversation was deleted: close its front desk (background tasks are not touched). */
    fun forget(conversationId: String) {
        val removed = synchronized(desks) { desks.remove(conversationId) } ?: return
        removed.scope.cancel()
    }

    private fun entry(conversationId: String): Desk {
        synchronized(desks) { desks[conversationId]?.let { return it } }
        val restored = restoredEntries(conversationId)
        val entry = synchronized(desks) {
            // When two entry points ask at the same time only the one put in first is kept.
            desks[conversationId]?.let { return it }
            val deskScope = CoroutineScope(scope.coroutineContext + SupervisorJob(root))
            val ledger = DeskLedger()
            Desk(FrontDesk(conversationId, deskScope, tasks, ledger, ReportPolicy(clock), sink, clock), ledger, deskScope)
                .also { desks[conversationId] = it }
        }
        // Picking back up needs to read child conversations and does not hold this lock; picking back up itself may be done repeatedly, and an entry point that got the front desk first is unaffected.
        entry.desk.restore(restored)
        return entry
    }

    /**
     * Tasks noted in the conversation that the front desk dispatched (in order of first appearance). The title is the child conversation's title, or its first sentence if none,
     * or else what the user said in the turn that dispatched it; the original words are the child conversation's first sentence.
     */
    private fun restoredEntries(conversationId: String): List<DeskTaskEntry> {
        val firstSeen = LinkedHashMap<String, com.ganguydhrubo.aira.core.agent.Turn>()
        for (turn in conversations.turns(conversationId)) for (id in turn.deskTasks) firstSeen.putIfAbsent(id, turn)
        return firstSeen.map { (child, parentTurn) ->
            val first = conversations.turns(child).firstOrNull()
            val words = first?.userText.orEmpty()
            val title = (conversations.title(child) ?: words.ifBlank { parentTurn.userText }).takeWhole(DESK_LINE_MAX_CHARS)
            DeskTaskEntry(child, title, words, first?.atMs ?: parentTurn.atMs ?: 0L)
        }
    }

}

/**
 * Add a sentence to a running task through the local interjection: counts as accepted when the inbox takes it (carried from the next step) or it is turned into the next thing after the task finishes,
 * and as not accepted only when the task has stopped, this sentence was voided, or nothing was recorded at all. Not through remote append: that requires the task to carry an MCP external id, which tasks the front desk dispatched do not have.
 */
internal fun steerLocally(words: String, steer: (text: String, messageId: String) -> Unit, notes: () -> List<SteerNote>): Boolean {
    val id = UUID.randomUUID().toString()
    steer(words, id)
    return when (notes().firstOrNull { it.id == id }?.state) {
        null, SteerState.Cancelled, SteerState.Withdrawn -> false
        else -> true
    }
}

/** A task in the task service, for the front desk port. */
private class TaskRunDesk(private val app: AiraApp, private val run: TaskRun) : DeskRun {
    override val conversationId: String get() = run.conversationId
    override val key: String get() = run.key
    override val state: StateFlow<TaskState> get() = run.state
    override fun steer(words: String): Boolean = steerLocally(words, run::steer) { run.steers.value }
    override fun answer(words: String) = TaskService.answer(app, words, run.key)
    override fun cancel() = TaskService.cancel(app, run.key)
}

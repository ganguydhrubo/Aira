package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.chat.BranchWorkspace
import com.ganguydhrubo.aira.chat.RetryAttachmentStatus
import com.ganguydhrubo.aira.core.agent.DeskTurn
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.agent.UserWords
import com.ganguydhrubo.aira.core.frontdesk.DESK_RESULT_MAX_CHARS
import com.ganguydhrubo.aira.core.frontdesk.DeskBrain
import com.ganguydhrubo.aira.core.frontdesk.DeskEvent
import com.ganguydhrubo.aira.core.frontdesk.DeskReport
import com.ganguydhrubo.aira.core.frontdesk.DeskSurface
import com.ganguydhrubo.aira.core.frontdesk.DeskToolExecutor
import com.ganguydhrubo.aira.core.frontdesk.DeskTools
import com.ganguydhrubo.aira.core.frontdesk.DeskWords
import com.ganguydhrubo.aira.core.frontdesk.FrontDesk
import com.ganguydhrubo.aira.core.frontdesk.ReplyContext
import com.ganguydhrubo.aira.frontdesk.DeskNotifier
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.settings.ModelChoice
import com.ganguydhrubo.aira.settings.Problem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** The three things the chat page needs to attach to the foreground, assembled by the app; replaced with fakes in tests. */
class DeskChatDeps(
    /** The resident foreground of this session; the first request reads the session record, call it on io. */
    val desk: (conversationId: String) -> FrontDesk,
    /** Foreground tool executor used by the chat page; [DeskWords] is supplied by the chat page (checks that a passage really was typed by the user in this session, and hands over the whole sentence it is in). */
    val executor: (conversationId: String, words: DeskWords) -> DeskToolExecutor,
    /**
     * Builds a new text foreground of this session from the model in the current settings; null when no model is configured (the send is blocked, guiding to model settings).
     * One is built for every turn (reply, report), so if the model is changed in settings the next message uses the new one.
     */
    val brain: (conversationId: String, mainOverride: ModelChoice?) -> DeskBrain?,
    /** For a session with no title and no turn saved yet, makes a title from the first message (see [com.ganguydhrubo.aira.chat.ConversationTitler.ensure]). */
    val title: suspend (conversationId: String, first: String) -> Unit = { _, _ -> },
)

/**
 * A layer between the chat page and the foreground, following the session on screen: takes in the task board of this session (cards and the "in progress" strip read it);
 * while the page is open it attaches to the foreground of this session, and background reports are spoken from here; when the page is not there it does not attach, reports go to the fallback (written back to the session, notification sent), with no extra throttling here.
 */
internal class ChatDesk(private val vm: ChatViewModel, private val session: ChatSession, private val deps: DeskChatDeps) {
    private val _ui = session._ui
    private val lines = HashMap<String, DeskChatOps>()
    private val shown = MutableStateFlow(false)
    private val children = ConcurrentHashMap<String, Boolean>()

    /** Whether the chat page is on screen (reported by the UI by lifecycle); by default not, all reports go to the fallback. */
    fun pageShown(value: Boolean) {
        shown.value = value
    }

    /** The page is open and the screen shows this session. */
    fun showing(conversationId: String) = shown.value && _ui.value.conversationId == conversationId

    /**
     * This session is taken by the foreground. The conversation of a subtask dispatched by the foreground ([com.ganguydhrubo.aira.chat.ConversationStore.deskParent]) does not start another foreground:
     * text typed there still goes directly to its task as before (interjection while running, answer while waiting, a new job when idle). A new conversation without an id is taken by the foreground.
     * Whether it is a subconversation is settled at dispatch time, remembered once.
     */
    fun handles(conversationId: String?): Boolean =
        conversationId == null || !children.getOrPut(conversationId) { vm.store.deskParent(conversationId) != null }

    /** Foreground entry of this session; always the same one for the same session (it remembers what the foreground of this session has said). */
    fun line(conversationId: String): DeskChatOps = synchronized(lines) {
        lines.getOrPut(conversationId) { DeskChatOps(conversationId, vm, session, deps, this) }
    }

    /** An option tapped on a question card: the original words go straight back to task [taskId] dispatched by this session on screen, not through the foreground model. */
    fun answer(taskId: String, words: String) {
        val id = _ui.value.conversationId ?: return
        vm.scope.launch(vm.io) { deps.desk(id).answer(taskId, words) }
    }

    /** Stop tapped on the progress strip or a question card: stops task [taskId] dispatched by this session on screen. */
    fun cancel(taskId: String) {
        val id = _ui.value.conversationId ?: return
        vm.scope.launch(vm.io) { deps.desk(id).cancel(taskId) }
    }

    /** The stop key of the input box: stops the words the foreground of this session has not finished replying, and every item it dispatched that is still running. */
    fun stopAll() {
        val id = _ui.value.conversationId ?: return
        line(id).stopReplies()
        _ui.value.deskTasks.forEach { cancel(it.taskId) }
    }

    fun start() {
        vm.scope.launch {
            combine(_ui.map { it.conversationId }.distinctUntilChanged(), shown) { id, s -> id to s }
                .distinctUntilChanged()
                .collectLatest { (id, s) -> if (id != null) follow(id, s) }
        }
        // Session deleted: its foreground entry is dropped too (the foreground itself is released by the foreground registry, background tasks are not touched)
        vm.scope.launch { vm.store.deletions.collect { id -> synchronized(lines) { lines.remove(id) }; children.remove(id) } }
    }

    private suspend fun follow(id: String, attach: Boolean) = coroutineScope {
        // A subtask conversation does not build a foreground, and does not attach either
        if (!withContext(vm.io) { handles(id) }) return@coroutineScope
        val desk = withContext(vm.io) { deps.desk(id) }
        val surface = line(id)
        var handle: AutoCloseable? = null
        try {
            // Attach the foreground only while the page is open; when another entry (e.g. a call) is attached do not grab it, reattach once it disconnects and is free
            if (attach) launch { desk.attached.collect { if (it == null) handle = desk.attach(surface) } }
            // Look at it together with UI state: when the UI was rebuilt on switching conversation the task board was cleared, so fill it back even if the id did not change
            combine(desk.active, _ui) { views, _ -> views }.collect { views ->
                _ui.update { if (it.conversationId == id && it.deskTasks != views) it.copy(deskTasks = views) else it }
            }
        } finally {
            handle?.close()
        }
    }
}

/**
 * The foreground of one session in the chat page: what the user types goes to the text foreground of this session, its reply streams piece by piece into that question and answer ([Exchange.deskReply]),
 * dispatched tasks hang as cards under the same turn ([Exchange.deskTasks]); every turn is saved as a turn with `status = desk`, carrying the tasks dispatched in that turn.
 * When the background has something to say and the page has this session open, the foreground says one line, saved as a `desk_report` line; when the page is not there it returns false and the fallback takes over.
 *
 * Replies and reports go one at a time (the next only after the previous is done): while the foreground is still replying the input box can still send, what is sent queues behind, and dispatching is not lost by grabbing the floor.
 * The original words the foreground hands to the background are checked: only words the user said in this session (this sentence or earlier, whole sentence or a part of it) are accepted, and what is handed to the background is that whole sentence;
 * cancel only accepts the sentence the user is being replied to now. A report turn is not opened by the user, so the foreground tools accept no original words at all (they can only tell the user things).
 *
 * The foreground follows the session: every turn builds a new foreground by the current model, padded with the turns saved for this session (the same path as when a call opens),
 * so turns written in during a call, reports written by the fallback while the page was away, and a model changed in settings are all counted by the next message; words spoken in a call also count as the original words of the user.
 * A message with attachments does not go through the foreground model, it is dispatched directly as a new task ([sendFiles]).
 */
internal class DeskChatOps(
    private val conversationId: String,
    private val vm: ChatViewModel,
    session: ChatSession,
    private val deps: DeskChatDeps,
    private val page: ChatDesk,
) : DeskSurface {
    private val _ui = session._ui
    private val turns = Mutex()
    private var executor: DeskToolExecutor? = null

    /** Executor for a report turn: accepts no original words (see [DeskWords.None]). */
    private var reportExecutor: DeskToolExecutor? = null

    /** Words the user said in this session: the saved ones (re-read before every turn, including those said in a call) and those sent since this was opened. */
    private val said = CopyOnWriteArrayList<String>()

    /** The sentence the foreground is replying to now (the part the user said himself); null when not replying. Cancel accepts only it. */
    @Volatile private var current: String? = null

    /** Words not yet replied to (including reports and queued replies) and attachment dispatch; the stop key of the input box stops them together. */
    private val replies = java.util.concurrent.ConcurrentHashMap.newKeySet<Job>()

    private class Stopped : CancellationException("Chat stopped")

    /** Stops the foreground work of this session, without cancelling the delivery loop of the report of the resident foreground. */
    fun stopReplies() { replies.toList().forEach { it.cancel(Stopped()) } }

    private fun <T : Job> tracked(job: T): T = job.also {
        replies += job
        job.invokeOnCompletion { replies -= job }
    }

    /** While attachments are still being imported into the current session and not yet dispatched to a subtask, they also belong to this send. */
    fun trackAttachmentImport(job: Job) { tracked(job) }

    /** Whether this entry has done the title-making job. */
    @Volatile private var named = false

    /** Original-words check for the executor from the chat page: which sentence of what the user said it falls in (first the sentence being replied to, then from near to far), hands over that whole sentence. */
    private val words = object : DeskWords {
        override fun said(fragment: String): String? {
            val w = fragment.trim().ifEmpty { return null }
            current?.takeIf { w in it }?.let { return it }
            return said.lastOrNull { w in it }
        }

        override fun saidNow(fragment: String): String? {
            val w = fragment.trim().ifEmpty { return null }
            return current?.takeIf { w in it }
        }
    }

    /**
     * Hands [text] (quote already attached) to the foreground: immediately adds a user bubble row and "Thinking", the reply streams in from the background.
     * When no model is configured it is not sent, the UI blocks it and guides to model settings, returns false.
     */
    fun send(text: String): Boolean {
        val brain = deps.brain(conversationId, vm.effectiveMainModelChoice(conversationId))
        if (brain == null) {
            _ui.update { it.copy(blocked = listOf(Problem.NoModel)) }
            return false
        }
        remember(text)
        vm.flushPendingMainModel(conversationId)
        name(text)
        val runId = newRunId()
        val startedAt = vm.clock()
        val row = Exchange(text, emptyList(), ExchangeStatus.Working, live = true, runId = runId, startedAt = startedAt, deskReply = "")
        _ui.update {
            if (it.conversationId != null && it.conversationId != conversationId) it
            else it.copy(conversationId = conversationId, exchanges = it.exchanges + row, blocked = null)
        }
        val job = vm.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val replyContext = currentCoroutineContext()
            // First queue in send order; stop only cancels the reply, not the place waiting to be written to storage.
            withContext(NonCancellable) {
                turns.withLock {
                    var answering = false
                    try {
                        // The model still runs inside the original cancellable context.
                        withContext(replyContext) {
                            answering = true
                            answer(brain, text, runId, startedAt)
                        }
                    } catch (e: CancellationException) {
                        if (!answering) {
                            persist(Turn(text, "", DeskTurn.STATUS, runId = runId, atMs = startedAt))
                        }
                        throw e
                    }
                }
            }
        }
        replies += job
        job.invokeOnCompletion { cause ->
            replies -= job
            // Stuck in the queue, a sentence whose reply has not started: this turn also finishes, no endless spinner
            if (cause != null) update(runId) { if (it.status == ExchangeStatus.Working) it.copy(status = ExchangeStatus.Done(it.deskReply.orEmpty(), null)) else it }
        }
        return true
    }

    /**
     * A message sent with attachments: [goal] is [text] plus the file lines, the files are already in the workspace of this session (the bubble and "ask again" look here).
     * Does not go through the foreground model (foreground tools do not take files), dispatched directly as a new background task: files are copied into its child session, the card hangs under this turn.
     * Same whether or not a task is running, the input box does not turn busy. [title] is the title on the card.
     */
    fun sendFiles(text: String, goal: String, files: List<Pair<String, Long>>, title: String) {
        val typed = remember(text)
        vm.flushPendingMainModel(conversationId)
        name(text)
        val runId = newRunId()
        val startedAt = vm.clock()
        val row = Exchange(goal, emptyList(), ExchangeStatus.Working, live = true, runId = runId, startedAt = startedAt, deskReply = "")
        _ui.update {
            if (it.conversationId != null && it.conversationId != conversationId) it
            else it.copy(conversationId = conversationId, exchanges = it.exchanges + row, blocked = null)
        }
        // Enter the protected scope of finally before send returns, so pressing stop right after also saves this user message.
        tracked(vm.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var tasks = emptyList<String>()
            var failure: String? = null
            try {
                currentCoroutineContext().ensureActive()
                val result = try {
                    executor(words).dispatchWithFiles(typed, title) { child -> copyFiles(child, files)?.let { ChatReduce.withAttachments(text, it) } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                val status = result?.string("status")
                val taskId = result?.string("task_id")?.takeIf { status == "started" || status == "queued" }
                failure = if (taskId == null) result?.string("reason") ?: status ?: "dispatch_error" else null
                tasks = listOfNotNull(taskId)
            } finally {
                withContext(NonCancellable) {
                    update(runId) { it.copy(deskTasks = tasks, status = failure?.let(ExchangeStatus::Failed) ?: ExchangeStatus.Done("", null)) }
                    // Stopping attachment preparation must also finish; the task id already dispatched must not be lost because of waiting for the reply lock.
                    turns.withLock { persist(Turn(goal, "", DeskTurn.STATUS, note = failure, runId = runId, atMs = startedAt, deskTasks = tasks)) }
                }
            }
        })
    }

    /**
     * Copies the files in the workspace of this session into the workspace of child session [child]; if any one fails to copy the whole job is not dispatched (returns null).
     * These files were accepted at import by the per-file limit, and the total is at least the sum of their import sizes; when that sum is below the default total, the remaining quota is still used to copy the other history attachments as before.
     */
    private suspend fun copyFiles(child: String, files: List<Pair<String, Long>>): List<Pair<String, Long>>? {
        val workspace = vm.branchWorkspace ?: return null
        val maxBytes = maxOf(BranchWorkspace.DEFAULT_MAX_BYTES, files.sumOf { it.second })
        val copied = workspace.copyInboxForRetry(conversationId, child, files.map { it.first }, maxBytes)
        if (copied.size != files.size || copied.any { it.status != RetryAttachmentStatus.COPIED || it.sizeBytes == null }) return null
        return copied.map { it.path to it.sizeBytes!! }
    }

    /**
     * Says a report when the page has this session open. Start, queue and progress can be seen live in the progress strip, and when you are needed the conversation has a question card, so none of these is said again;
     * when done, the full original result of the background is written as one report line, not retold by the foreground model; when it failed the foreground speaks (reason and next step), written as one report line.
     * Returns false when the page is not there, no model is configured, or the foreground said nothing (handed to the fallback); when the foreground fails the line is removed and it throws, also handed to the fallback.
     * The stop key stops only the line the foreground is saying: what was partly said is written down, what was not said at all goes to the fallback; the original result of a finished task does not go through the model and is not cancelled by stop.
     */
    override suspend fun deliver(report: DeskReport): Boolean {
        if (!page.showing(conversationId)) return false
        when (val event = report.event) {
            is DeskEvent.Started, is DeskEvent.Queued, is DeskEvent.Progress,
            is DeskEvent.NeedsAnswer, is DeskEvent.NeedsAction -> return true
            // Being stopped while waiting for the reply lock would make the result enter neither the conversation nor the fallback, so it does not go into [replies]
            is DeskEvent.Succeeded -> return turns.withLock { result(event.taskId, DeskNotifier.rowText(report).orEmpty()) }
            else -> Unit
        }
        return supervisorScope {
            var kept = false
            // One report is cancelled independently, it must not stop the resident delivery coroutine of FrontDesk too.
            val reply = tracked(async(start = CoroutineStart.LAZY) { notice(report) { kept = true } })
            try {
                reply.await()
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (e is Stopped) kept else throw e
            }
        }
    }

    /** Failed or cancelled: the foreground says a line; when stopped with part said, it is written down and [kept] is called. */
    private suspend fun notice(report: DeskReport, kept: () -> Unit): Boolean {
        val brain = deps.brain(conversationId, vm.effectiveMainModelChoice(conversationId)) ?: return false
        return turns.withLock {
            if (!page.showing(conversationId)) return@withLock false
            val taskId = report.event.taskId
            val runId = newRunId()
            val startedAt = vm.clock()
            _ui.update {
                if (it.conversationId != conversationId) it
                else it.copy(exchanges = it.exchanges + Exchange("", emptyList(), ExchangeStatus.Working, live = true, runId = runId,
                    startedAt = startedAt, deskReply = "", deskTasks = listOf(taskId)))
            }
            val reply = StringBuilder()
            val tasks = mutableListOf(taskId)
            try {
                prepare(brain)
                withContext(vm.store.meter(conversationId)) {
                    brain.notice(noticeText(report), context(runId, reply, tasks, executor(DeskWords.None)))
                }
            } catch (e: CancellationException) {
                val text = reply.toString()
                if (e is Stopped && text.isNotBlank()) {
                    withContext(NonCancellable) {
                        update(runId) { it.copy(deskReply = text, status = ExchangeStatus.Done(text, null)) }
                        persist(Turn("", text, DeskTurn.REPORT_STATUS, runId = runId, atMs = startedAt, deskTasks = tasks))
                    }
                    kept()
                } else remove(runId)
                throw e
            } catch (e: Throwable) {
                remove(runId)
                throw e
            }
            val text = reply.toString()
            if (text.isBlank() && tasks.size == 1) {
                remove(runId)
                return@withLock false
            }
            kept()
            withContext(NonCancellable) {
                update(runId) { it.copy(deskReply = text, status = ExchangeStatus.Done(text, null)) }
                persist(Turn("", text, DeskTurn.REPORT_STATUS, runId = runId, atMs = startedAt, deskTasks = tasks))
            }
            true
        }
    }

    /** The original result of a finished task is written as one report line (not written if the page moved away, returns false to hand to the fallback). */
    private suspend fun result(taskId: String, text: String): Boolean {
        if (!page.showing(conversationId) || text.isBlank()) return false
        val runId = newRunId()
        val at = vm.clock()
        _ui.update {
            if (it.conversationId != conversationId) it
            else it.copy(exchanges = it.exchanges + Exchange("", emptyList(), ExchangeStatus.Done(text, null), live = true, runId = runId,
                startedAt = at, deskReply = text, deskTasks = listOf(taskId)))
        }
        withContext(NonCancellable) {
            persist(Turn("", text, DeskTurn.REPORT_STATUS, runId = runId, atMs = at, deskTasks = listOf(taskId)))
        }
        return true
    }

    private suspend fun answer(brain: DeskBrain, text: String, runId: String, startedAt: Long) {
        val reply = StringBuilder()
        val tasks = mutableListOf<String>()
        var failure: String? = null
        try {
            prepare(brain)
            current = UserWords.saidToDesk(text).ifBlank { null }
            withContext(vm.store.meter(conversationId)) {
                brain.reply(text, context(runId, reply, tasks, executor(words)))
            }
        } catch (e: CancellationException) {
            current = null
            // Stopped: what was already said stays, this turn finishes
            val spoken = reply.toString()
            update(runId) { it.copy(deskReply = spoken, status = ExchangeStatus.Done(spoken, null)) }
            // The dispatched task must be recorded into this turn, so the session can reattach to it the next time it is opened
            withContext(NonCancellable) { persist(Turn(text, reply.toString(), DeskTurn.STATUS, runId = runId, atMs = startedAt, deskTasks = tasks)) }
            throw e
        } catch (e: Exception) {
            failure = e.message ?: e::class.simpleName ?: "error"
        }
        current = null
        val spoken = reply.toString()
        update(runId) {
            it.copy(deskReply = spoken, status = failure?.let(ExchangeStatus::Failed) ?: ExchangeStatus.Done(spoken, null))
        }
        persist(Turn(text, spoken, DeskTurn.STATUS, note = failure, runId = runId, atMs = startedAt, deskTasks = tasks))
    }

    private fun context(runId: String, reply: StringBuilder, tasks: MutableList<String>, exec: DeskToolExecutor) = object : ReplyContext {
        override suspend fun say(delta: String) {
            reply.append(delta)
            val now = reply.toString()
            update(runId) { it.copy(deskReply = now) }
        }

        override suspend fun callTool(name: String, arguments: JsonObject): JsonObject {
            val result = exec.execute(name, arguments)
            val status = result.string("status")
            val taskId = result.string("task_id")
            if (name == DeskTools.DISPATCH && taskId != null && (status == "started" || status == "queued")) {
                tasks += taskId
                update(runId) { it.copy(deskTasks = it.deskTasks + taskId) }
            } else if (name != DeskTools.DISPATCH && status == "ok") {
                toolLabel(name, arguments.string("task_id"))?.let { label -> update(runId) { it.copy(deskTool = label) } }
            }
            return result
        }
    }

    /**
     * Before every reply or report turn: re-reads the turns saved for this session (those written by other entries are in too), pads the newly built foreground with them, and records the words the user said in them.
     */
    private suspend fun prepare(brain: DeskBrain) {
        val prior = withContext(vm.io) { runCatching { vm.store.turns(conversationId) }.getOrDefault(emptyList()) }
        said.addAllAbsent(prior.map { UserWords.saidToDesk(it.userText) }.filter { it.isNotBlank() })
        brain.seed(prior)
    }

    /** Executor sharing the ledger with the foreground: [check] is the [words] used for a turn opened by the user, or [DeskWords.None] used for a report turn; each built once. */
    private suspend fun executor(check: DeskWords): DeskToolExecutor {
        val report = check === DeskWords.None
        synchronized(this) { if (report) reportExecutor else executor }?.let { return it }
        val made = withContext(vm.io) { deps.executor(conversationId, check) }
        return synchronized(this) {
            if (report) reportExecutor ?: made.also { reportExecutor = it } else executor ?: made.also { executor = it }
        }
    }

    /**
     * Records the words the user said in this sentence himself ([UserWords.saidToDesk]): quoted Aira answers, screen and page descriptions, attachment lines are not recorded,
     * the foreground would fail the check when dispatching with them. Returns the recorded part (may be empty).
     */
    private fun remember(text: String): String =
        UserWords.saidToDesk(text).also { if (it.isNotBlank()) said += it }

    /** One report for the foreground: carries the task id (used when it continues replying or adds words), followed by what changed in this task this time. */
    private fun noticeText(report: DeskReport) =
        "task_id ${report.event.taskId} · " + tr(R.string.desk_report_line, report.title, DeskNotifier.line(report.event).take(DESK_RESULT_MAX_CHARS))

    /** The small label on that line after the foreground adds words to, replies to, or cancels an existing task. */
    private fun toolLabel(name: String, taskId: String?): String? {
        val title = _ui.value.deskTasks.firstOrNull { it.taskId == taskId }?.title.orEmpty()
        return when (name) {
            DeskTools.ADD -> tr(R.string.desk_tool_added, title)
            DeskTools.ANSWER -> tr(R.string.desk_tool_answered, title)
            DeskTools.CANCEL -> tr(R.string.desk_tool_cancelled, title)
            else -> null
        }
    }

    private fun update(runId: String, change: (Exchange) -> Exchange) = _ui.update { ui ->
        if (ui.conversationId != conversationId) ui
        else ui.copy(exchanges = ui.exchanges.map { if (it.runId == runId) change(it) else it })
    }

    private fun remove(runId: String) = _ui.update { ui ->
        if (ui.conversationId != conversationId) ui else ui.copy(exchanges = ui.exchanges.filterNot { it.runId == runId })
    }

    /**
     * The first sentence sent by this entry: asks the model to title the session (sessions that already have a title or saved turns are skipped by ensure itself).
     * Runs in parallel with the reply; before this turn is saved the check "no turn saved yet" was already done; tried once only, later words do not start it again.
     */
    private fun name(first: String) {
        if (named) return
        named = true
        vm.scope.launch(vm.io) {
            try {
                deps.title(conversationId, first)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // No title found, so none is recorded; the UI keeps using the first sentence as before
            }
        }
    }

    private suspend fun persist(turn: Turn) {
        withContext(vm.io) { runCatching { vm.store.append(conversationId, turn) } }
    }

    private fun newRunId() = DeskTurn.RUN_PREFIX + UUID.randomUUID()

    private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull

    companion object {
        /** The turn id prefix of the foreground turn (see [DeskTurn.RUN_PREFIX]): used only to identify this turn, there is no run record to view. */
        const val RUN_PREFIX = DeskTurn.RUN_PREFIX
    }
}

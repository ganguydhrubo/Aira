package com.ganguydhrubo.aira.chat.ui
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.chat.RetryAttachmentStatus
import com.ganguydhrubo.aira.chat.CurrentChat
import com.ganguydhrubo.aira.cap.sandbox.ImportResult
import com.ganguydhrubo.aira.cap.sandbox.AttachmentFailure
import com.ganguydhrubo.aira.core.agent.QuoteMessage
import com.ganguydhrubo.aira.settings.Prerequisites
import com.ganguydhrubo.aira.settings.Problem
import com.ganguydhrubo.aira.task.SteerNote
import com.ganguydhrubo.aira.task.SteerState
import com.ganguydhrubo.aira.task.unconsumed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.ganguydhrubo.aira.chat.ui.ChatReduce.state
import com.ganguydhrubo.aira.chat.ui.ChatReduce.withAttachments

/** Sending out: handing to the foreground, answering, starting a task with attachments, quoting, queue strip, stop, takeover and other task buttons, and picture-in-picture. */
internal class ChatSendOps(private val vm: ChatViewModel, private val session: ChatSession) {
    private val _ui = session._ui
    private val libraryImports = session.libraryImports
    private var sharedDraftSerial by session::sharedDraftSerial
    private val _deleted = session._deleted
    private var liveIndex by session::liveIndex
    private var lingerJob by session::lingerJob
    private var pendingStart by session::pendingStart
    private var screenSeen by session::screenSeen
    private var pipClosed by session::pipClosed
    private val scope = vm.scope
    private val actions = vm.actions
    private val store = vm.store
    private val serviceBusy = vm.serviceBusy
    private val activeConversations = vm.activeConversations
    private val importAttachments = vm.importAttachments
    private val clock = vm.clock
    private val branchWorkspace = vm.branchWorkspace
    private val sharedDrafts = vm.sharedDrafts
    private val teaching = vm.teaching
    private val paused = vm.paused
    private val onTeachingBlocked = vm.onTeachingBlocked
    private val projectStore = vm.projectStore
    private val workspaceResolver = vm.workspaceResolver

    /** "Quote" chosen after long-pressing a message: the quoted content goes above the input box and is sent with the next message (new task, interjection, answer all carry it). Empty is not quoted. */
    fun quote(from: QuoteMessage.From, text: String) {
        val t = text.trim()
        if (t.isNotEmpty()) {
            session.draftConversation()
            _ui.update { it.copy(quote = QuoteMessage.Quote(from, t)) }
        }
    }

    fun clearQuote() = _ui.update { it.copy(quote = null) }

    /**
     * Sends the text in the input box; when there is a quote it is written before the text (see [QuoteMessage]) and cleared after sending. Returns false when nothing was sent (conditions not met).
     * Destination in order: while a call waits for the owner to reply it goes to the call; while a task waits for an answer it is the answer; with attachments it is dispatched as a new task followed by the foreground (not through the foreground model);
     * everything else goes to the foreground of this session (the foreground can still send while replying, it does not become "task running"). Never sent while learning from the user or when the user paused Aira.
     * The conversation of a subtask dispatched by the foreground does not go through the foreground (see [ChatDesk.handles]): while a task runs this message is interjected to it, when idle a new job is started, with attachments it starts with the new task.
     */
    fun send(text: String, check: Prerequisites.Check): Boolean {
        if (paused()) {
            vm.onPausedBlocked()
            return false
        }
        if (teaching()) {
            onTeachingBlocked()
            return false
        }
        session.refreshParallel()
        val ui = _ui.value
        if (ui.importing) return false
        val routed = route(text.trim(), ui, check)
        if (routed == Routed.Sent) {
            _ui.value.conversationId?.let(vm::flushPendingMainModel)
            clearSent(ui, text)
        }
        return routed != Routed.NotSent
    }

    private enum class Routed { NotSent, Sent, Importing }

    private fun withConversationMainModel(check: Prerequisites.Check): Prerequisites.Check {
        if (Problem.NoModel !in check.problems) return check
        val choice = vm.effectiveMainModelChoice(_ui.value.conversationId)
        if (vm.mainModels?.usable(choice) == null) return check
        return Prerequisites.Check(check.problems.filterNot { it == Problem.NoModel })
    }

    private fun route(words: String, ui: ChatUi, check: Prerequisites.Check): Routed {
        val goal = QuoteMessage.compose(ui.quote, words)
        val desk = vm.deskFor(ui.conversationId)
        // While a call waits for the owner to reply: this message is the reply, handed to the call (it records it into this conversation); with attachments it also goes to the call first, attachments stay in the input box
        if (words.isNotEmpty() && ui.conversationId?.let { vm.ownerAnswer(it, goal) } == true) return Routed.Sent
        // A task waits for an answer: this message is the answer
        if (words.isNotEmpty() && ui.composer == ComposerMode.Answer) {
            act({ actions.answer(goal) }) { actions.answerIn(it, goal) }
            return Routed.Sent
        }
        // Only "no main model" can be made up by the effective choice of this conversation; the other preconditions are kept as they are.
        val check = withConversationMainModel(check)
        // With attachments: first copy into the workspace of this session, then dispatch as a new task followed by the foreground (files are copied along into the child session), same whether or not a task is running;
        // when not going through the foreground it starts directly with the new task as before, and is not sent while a task runs
        if (ui.attachments.isNotEmpty()) {
            if (desk == null && ui.composer != ComposerMode.Idle) return Routed.NotSent
            return if (sendWithAttachments(goal, ui.attachments, check)) Routed.Importing else Routed.NotSent
        }
        // Only a quote and no words: not sent
        if (words.isEmpty()) return Routed.NotSent
        if (!check.canStartTask) {
            _ui.update { it.copy(blocked = check.blockers) }
            return Routed.NotSent
        }
        val id = ui.conversationId ?: store.newConversation()
        if (ui.conversationId == null) vm.bindPendingMainModel(id)
        if (desk != null) {
            claim(id)
            val accepted = desk.line(id).send(goal)
            if (!accepted && ui.conversationId == null) {
                vm.unbindPendingMainModel(id)
                vm.refreshMainModel()
            }
            return if (accepted) Routed.Sent else Routed.NotSent
        }
        // Not through the foreground: while a task runs this message is interjected to it (no separate start), when idle a new task starts as before
        if (ui.composer == ComposerMode.Busy) return if (steer(id, goal)) Routed.Sent else Routed.NotSent
        if (ui.composer != ComposerMode.Idle) return Routed.NotSent
        begin(goal, id)
        return Routed.Sent
    }

    /**
     * Interject into the task running in this session: attached under the question in progress (first shown as "Pending delivery"), handed to the service.
     * When the task is still waiting for the previous one to give up the service (not really started yet) it is not sent, the words stay in the input box.
     */
    private fun steer(id: String, text: String): Boolean {
        if (liveIndex !in _ui.value.exchanges.indices || pendingStart?.isActive == true) return false
        val note = SteerNote(java.util.UUID.randomUUID().toString(), text, SteerState.Pending)
        _ui.update { ui ->
            if (liveIndex !in ui.exchanges.indices) return@update ui
            val exchanges = ui.exchanges.toMutableList()
            exchanges[liveIndex] = exchanges[liveIndex].let { it.copy(steers = it.steers + note) }
            ui.copy(exchanges = exchanges)
        }
        actions.steer(id, note.id, text)
        return true
    }

    /** Sent: clears this message and the quote in the input box; a system-share draft without attachments is dropped whole, with attachments only the text is cleared. */
    private fun clearSent(ui: ChatUi, text: String) {
        val shared = ui.sharedDraft
        if (shared != null) {
            if (shared.attachments.isEmpty()) {
                vm.drafting.discardSharedDraft(shared)
            } else {
                val textCleared = shared.copy(text = "")
                sharedDrafts?.save(textCleared)
                _ui.update { if (it.sharedDraft == shared) it.copy(sharedDraft = textCleared) else it }
            }
        }
        _ui.update {
            it.copy(input = if (it.input == text) "" else it.input, quote = null)
        }
    }

    /** The id of this conversation is settled: binds the project chosen at draft time, and tells the floating pill that it is now in this conversation (a newly opened conversation only has an id from this moment). */
    private fun claim(id: String) {
        val boundProject = (_ui.value.projectId ?: store.projectId(id))?.takeIf { projectStore == null || projectStore.get(it) != null }
        if (boundProject != null && store.projectId(id) != boundProject) {
            runCatching { store.setProject(id, boundProject) }
        }
        workspaceResolver?.setDraftProject(id, null)
        session.markCurrent(CurrentChat.Open(id))
    }

    /**
     * Sending with attachments: first copies the attachments into inbox/ of the conversation workspace (meanwhile the input box shows adding),
     * after all copied successfully, writes each attachment as one attachment line (path and size) appended after the text, hands to the foreground to dispatch as a new task
     * (see [DeskChatOps.sendFiles]); when no foreground is attached it starts a task in this session as before.
     * When an attachment was not accepted the draft is kept and the failed items listed, for the user to retry or remove before sending again.
     * If the conversation was switched or another task started during copying, it is not sent (the copied files stay in the workspace of the original conversation).
     */
    private fun sendWithAttachments(text: String, items: List<PendingAttachment>, check: Prerequisites.Check): Boolean {
        if (!check.canStartTask) {
            _ui.update { it.copy(blocked = check.blockers) }
            return false
        }
        val id = session.draftConversation()
        val submitted = _ui.value.draft()
        val serialBefore = sharedDraftSerial
        val importingFileNames = submitted.sharedDraft?.attachments?.map { it.fileName }.orEmpty()
        sharedDrafts?.setImporting(importingFileNames, true)
        val importedUris = items.map { it.uri }.distinct()
        importedUris.forEach { uri -> libraryImports[uri] = (libraryImports[uri] ?: 0) + 1 }
        _ui.update { it.copy(importing = true, rejectedAttachments = emptyList(), overLimit = 0) }
        val desk = vm.deskFor(id)
        val preparing = scope.launch(start = if (desk != null) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT) {
            val r = try {
                val workspaceItems = items.filter { it.workspacePath != null }
                val checks = if (workspaceItems.all { it.workspaceConversationId == id }) {
                    branchWorkspace?.checkInboxAttachments(id, workspaceItems.map { it.workspacePath!! }).orEmpty()
                } else emptyList()
                if (workspaceItems.isEmpty()) {
                    importAttachments(id, items.map { it.uri })
                } else if (checks.size != workspaceItems.size || checks.any { it.status != RetryAttachmentStatus.COPIED || it.sizeBytes == null }) {
                    ImportResult(emptyList(), workspaceItems.map { it.name })
                } else {
                    var checked = 0
                    val added = mutableListOf<Pair<String, Long>>()
                    val rejected = mutableListOf<String>()
                    val failures = mutableListOf<AttachmentFailure>()
                    for (item in items) {
                        if (item.workspacePath != null) {
                            val result = checks[checked++]
                            added += result.path to result.sizeBytes!!
                        } else {
                            val result = importAttachments(id, listOf(item.uri))
                            added += result.added
                            rejected += result.rejected
                            failures += result.failures
                        }
                    }
                    ImportResult(added, rejected, failures)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ImportResult(emptyList(), items.map { it.name })
            } finally {
                sharedDrafts?.setImporting(importingFileNames, false)
                importedUris.forEach { uri ->
                    val count = (libraryImports[uri] ?: 1) - 1
                    if (count == 0) libraryImports.remove(uri) else libraryImports[uri] = count
                }
                session.updateDraft(id) { it.copy(importing = false) }
                session.releaseUnusedLibraryCopies()
            }
            session.updateDraft(id) { it.copy(importing = false, rejected = r.failures) }
            if (r.rejected.isNotEmpty()) return@launch
            val goal = withAttachments(text, r.added)
            val now = _ui.value
            if (goal.isEmpty() || now.conversationId != id || id in _deleted.value) return@launch
            val currentAttachments = now.attachments
            val draftReplaced = sharedDraftSerial != serialBefore
            val keepNewerAttachments = draftReplaced || currentAttachments != submitted.attachments
            // When handing to the foreground, whether a task is running is not checked; when not through the foreground as before: if another task started during copying, it is not sent, draft and attachments stay
            val accepted = desk != null || now.composer == ComposerMode.Idle
            if (accepted && desk != null) {
                if (!keepNewerAttachments) vm.drafting.discardSharedDraft()
                claim(id)
                desk.line(id).sendFiles(text, goal, r.added, deskTitle(text, items))
            } else if (accepted) {
                begin(goal, id, clearDraftAttachments = !keepNewerAttachments)
            }
            if (accepted) {
                vm.flushPendingMainModel(id)
                if (!draftReplaced) vm.drafting.discardSharedDraft()
                _ui.update {
                    it.copy(
                        input = if (!draftReplaced && it.input == submitted.input) "" else it.input,
                        quote = if (!draftReplaced && it.quote == submitted.quote) null else it.quote,
                        attachments = if (keepNewerAttachments) currentAttachments else emptyList(),
                    )
                }
                session.releaseUnusedLibraryCopies()
            }
        }
        desk?.line(id)?.trackAttachmentImport(preparing)
        return true
    }

    /** Title on the card of the task with attachments: the user words (without the quote); the file names when only files were sent. */
    private fun deskTitle(text: String, items: List<PendingAttachment>): String =
        QuoteMessage.words(text).trim().ifBlank { items.joinToString(", ") { it.name } }

    /** Starts new task [goal] in conversation [id]: adds a question and answer in the UI, hands to the service (with parallel off and the service busy, queued behind it when it finishes). */
    private fun begin(goal: String, id: String, clearDraftAttachments: Boolean = true) {
        lingerJob?.cancel()
        // After the task really starts, the draft attachments are already in the workspace, so the private staging copy can be cleared.
        if (clearDraftAttachments) vm.drafting.discardSharedDraft()
        claim(id)
        // When the previous task finished it withdrew the screen before reporting the end, so what is read here is the state before the new task started;
        // with parallel that is the screen of another conversation task, the new task has no screen yet
        // A new message must not inherit the screen of the last run; after this one screen is really built, screenOpen opens the mini window.
        screenSeen = false
        pipClosed = false
        _ui.update {
            liveIndex = it.exchanges.size
            val nextAttachments = if (clearDraftAttachments) emptyList() else it.attachments
            it.copy(
                conversationId = id,
                exchanges = it.exchanges + Exchange(goal, emptyList(), ExchangeStatus.Working, live = true, startedAt = clock()),
                blocked = null,
                attachments = nextAttachments,
                pip = session.gated(PipUi(visible = true)),
                composer = ComposerMode.Busy,
                // If this one was optimistically hung on the queue strip and has now started, it must not show a line any more
                queued = it.queued.filterNot { q -> q.text == goal },
            )
        }
        // With parallel, even when the service is busy (a task of another conversation is running) it is handed to it directly
        if (serviceBusy.value && !session.parallel()) {
        // While waiting, say clearly what it is waiting for so it does not look stuck; after handing to the service the task own state continues writing
            _ui.update { ui ->
                val exchanges = ui.exchanges.toMutableList()
                exchanges[liveIndex] = exchanges[liveIndex].copy(line = tr(R.string.chat_wait_previous_task))
                ui.copy(exchanges = exchanges)
            }
        // When handing over, something elsewhere (scheduled, computer) may have just started first: the service queues this one behind it, not lost
            pendingStart = scope.launch {
                serviceBusy.first { !it }
                pendingStart = null
                actions.start(goal, id)
        // The queue item is already persisted; when the original task finishes the service takes it out in FIFO order, not rewritten or jumped ahead here
            }
        } else {
            actions.start(goal, id)
        }
    }

    /** When no task is running now, starts the first queued item (the "Start now" on the queue strip). */
    fun startQueued() {
        val id = _ui.value.conversationId ?: return
        actions.drainFollowUps(id)
    }

    /** Cancels a persistent queue entry not yet started; returns false if its turn has already come. */
    fun cancelQueued(id: String): Boolean {
        val conversationId = _ui.value.conversationId ?: return false
        if (!actions.cancelFollowUp(conversationId, id)) return false
        _ui.update { it.copy(queued = it.queued.filterNot { q -> q.id == id }) }
        return true
    }

    /**
     * Takes back a queued item: cancels first, and only on success puts the text back in the input box (quotes parsed as before). Ones with screen/page markers can only be cancelled, not edited.
     */
    fun editQueued(id: String): String? {
        val ui = _ui.value
        if (ui.input.isNotBlank() || ui.quote != null || ui.attachments.isNotEmpty() || ui.importing) return null
        val item = ui.queued.firstOrNull { it.id == id } ?: return null
        if (!editableSteer(item.text)) return null
        if (!cancelQueued(id)) return null
        val parsed = QuoteMessage.parse(item.text)
        _ui.update { it.copy(input = parsed.words, quote = parsed.quote) }
        return parsed.words
    }

    fun withdrawSteer(messageId: String): Boolean {
        val ui = _ui.value
        val id = ui.conversationId ?: return false
        val note = ui.exchanges.getOrNull(liveIndex)?.steers?.firstOrNull { it.id == messageId } ?: return false
        if (!note.state.unconsumed || note.remote) return false
        if (!actions.withdrawSteer(id, messageId)) return false
        _ui.update { now -> now.copy(exchanges = now.exchanges.map { ex ->
            ex.copy(steers = ex.steers.map { if (it.id == messageId) it.copy(state = SteerState.Withdrawn) else it })
        }) }
        return true
    }

    fun editSteer(messageId: String): String? {
        val ui = _ui.value
        if (ui.input.isNotBlank() || ui.quote != null || ui.attachments.isNotEmpty() || ui.importing) return null
        val note = ui.exchanges.getOrNull(liveIndex)?.steers?.firstOrNull { it.id == messageId } ?: return null
        if (!editableSteer(note.text) || !withdrawSteer(messageId)) return null
        val parsed = QuoteMessage.parse(note.text)
        _ui.update { it.copy(input = parsed.words, quote = parsed.quote) }
        return parsed.words
    }

    fun dismissBlocked() = _ui.update { it.copy(blocked = null) }

    /** Stop: the task is voided together with interjections not yet handed to it (interjections are no longer treated as the next job). */
    fun cancel() {
        _ui.update { ui ->
            val exchanges = ui.exchanges.toMutableList()
            if (liveIndex in exchanges.indices) exchanges[liveIndex] = exchanges[liveIndex].let { ex ->
                ex.copy(steers = ex.steers.map { if (it.state.unconsumed) it.copy(state = SteerState.Cancelled) else it })
            }
            ui.copy(exchanges = exchanges)
        }
        val pending = pendingStart
        if (pending == null || !pending.isActive) {
            // If this conversation has a task in the service (running or queued) only stop it: a stop without id counts by the task the service is showing,
            // and when this one is still queued behind a task started elsewhere, the one stopped would be that task
            val id = _ui.value.conversationId
            if (id != null && id in activeConversations.value) actions.cancelIn(id) else act({ actions.cancel() }) { actions.cancelIn(it) }
            return
        }
        // The task has not been handed to the service: voids this start; what the service is finishing is the previous task, not touched
        pending.cancel()
        pendingStart = null
        _ui.update { ui ->
            val exchanges = ui.exchanges.toMutableList()
            if (liveIndex in exchanges.indices) exchanges[liveIndex] = exchanges[liveIndex].copy(status = ExchangeStatus.Cancelled())
            // The explicitly queued next item has its own persistent lifecycle; cancelling the original start does not delete it either.
            ui.copy(exchanges = exchanges, pip = PipUi(), composer = ComposerMode.Idle)
        }
        liveIndex = -1
    }

    fun resume() = act({ actions.resume() }) { actions.resumeIn(it) }

    fun takeOver() = act({ actions.takeOver() }) { actions.takeOverIn(it) }

    fun handBack() = act({ actions.handBack() }) { actions.handBackIn(it) }

    fun finishedMyself() = act({ actions.finishedMyself() }) { actions.finishedMyselfIn(it) }

    fun skip() = act({ actions.skip() }) { actions.skipIn(it) }

    fun answer(text: String) = act({ actions.answer(text) }) { actions.answerIn(it, text) }

    fun approve(key: Int) = act({ actions.approve(key) }) { actions.approveIn(it, key) }

    fun decline(key: Int) = act({ actions.decline(key) }) { actions.declineIn(it, key) }

    /**
     * In-app buttons: with the switch off they act on the task the service is showing (M1); with parallel they carry the conversation on screen at the moment of the press and act only on its task,
     * if this conversation has no task nothing is sent.
     */
    private inline fun act(serial: () -> Unit, scoped: (String) -> Unit) {
        if (!session.parallel()) return serial()
        val id = _ui.value.conversationId ?: return
        if (id in activeConversations.value) scoped(id)
    }

    fun expandPip() = _ui.update { if (it.pip.visible) it.copy(pip = it.pip.copy(expanded = true)) else it }

    /** Tapping picture-in-picture when you are needed: collapses it, and the UI scrolls to the card that needs you. */
    fun attendPip() = collapsePip()

    fun collapsePip() = _ui.update { it.copy(pip = it.pip.copy(expanded = false)) }

    /** The user closed the mini view of this task: only the small button at the bottom right remains, it will not float out again by itself before this task ends. */
    fun closePip() {
        if (liveIndex < 0) return
        pipClosed = true
        _ui.update { it.copy(pip = session.gated(it.pip)) }
    }

    /** Tapping the small button: opens the mini view of this task again. */
    fun reopenPip() {
        pipClosed = false
        _ui.update { it.copy(pip = session.gated(it.pip)) }
    }

    /** Sound switch of the overlay: only sends real audio actions, the direction is decided by the real record in the task, the switch state is not faked in the UI. */
    fun togglePipSound() {
        val id = _ui.value.conversationId ?: return
        actions.togglePipSoundIn(id)
    }

    /** Before the share switches away, hands the original task still waiting for the serial service to become free to the service queue; only cancels the waiting coroutine in the UI, not the task. */
    fun handOffPendingStart() {
        val pending = pendingStart?.takeIf { it.isActive } ?: return
        val id = _ui.value.conversationId
        val live = _ui.value.exchanges.getOrNull(liveIndex)
        pendingStart = null
        pending.cancel()
        if (id == null || live == null) return
        actions.start(live.goal, id)
    }
}

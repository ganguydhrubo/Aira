package com.ganguydhrubo.aira.chat.ui
import com.ganguydhrubo.aira.cap.sandbox.AttachmentFailure
import com.ganguydhrubo.aira.chat.BranchCopyResult
import com.ganguydhrubo.aira.chat.CurrentChat
import com.ganguydhrubo.aira.chat.DeleteBatch
import com.ganguydhrubo.aira.chat.SharedDraft
import com.ganguydhrubo.aira.chat.SharedDraftAttachment
import com.ganguydhrubo.aira.memory.RunNotes
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import com.ganguydhrubo.aira.chat.ui.ChatReduce.fromTurn
import com.ganguydhrubo.aira.files.ui.LibraryFileHandle

/** Shared state: the UI state of the conversation on screen, the drafts of each conversation, the tasks being followed, conversations being deleted, and the small draft and conversation tools every block needs. */
internal class ChatSession(private val vm: ChatViewModel) {
    private val store = vm.store
    private val parallelFlag = vm.parallelFlag
    private val shownTask = vm.shownTask
    private val activeConversations = vm.activeConversations
    private val runNotes = vm.runNotes
    private val summarizing = vm.summarizing
    private val sharedDrafts = vm.sharedDrafts
    private val sharedDraftUri = vm.sharedDraftUri
    private val projectStore = vm.projectStore
    private val workspaceResolver = vm.workspaceResolver

    /** The answer that has already been read aloud automatically; the same one is not read again. */
    var autoReadKey: String? = null
    val _ui = MutableStateFlow(ChatUi())

    /** A one-off jump coming from search or the file library; cleared after the chat page scrolls to the target. */
    val _jump = MutableStateFlow<ChatJump?>(null)
    var jumpSerial = 0L
    val drafts = MutableStateFlow<Map<String, ComposerDraft>>(emptyMap())
    var draftStateChanged = false
    val libraryCopies = mutableMapOf<String, () -> Unit>()
    val librarySources = mutableMapOf<String, LibraryFileHandle>()
    val libraryImports = mutableMapOf<String, Int>()
    val deviceImports = mutableMapOf<String, kotlinx.coroutines.Job>()

    /** Reclaims only the copies registered by this process; URIs that are being imported or referenced by any draft are kept. */
    fun releaseUnusedLibraryCopies() {
        val referenced = _ui.value.attachments.map { it.uri }.toSet() +
            drafts.value.values.flatMap { it.attachments.map(PendingAttachment::uri) } + libraryImports.keys
        val unused = libraryCopies.keys.filter { it !in referenced }
        unused.forEach { uri ->
            librarySources.remove(uri)
            libraryCopies.remove(uri)?.let { runCatching { it() } }
        }
    }

    /** Incremented each time a share is put into the current session; an async operation uses it to tell whether the draft was replaced by a new share or the user only edited the text. */
    var sharedDraftSerial = 0L
    var pendingSharedFailures: List<AttachmentFailure> = emptyList()
    var pendingSharedOverLimit: Int = 0

    fun draftConversation(): String {
        draftStateChanged = true
        return _ui.value.conversationId ?: store.newConversation().also { id ->
            workspaceResolver?.setDraftProject(id, _ui.value.projectId)
            vm.bindPendingMainModel(id)
            _ui.update { it.copy(conversationId = id) }
            markCurrent(CurrentChat.Open(id))
        }
    }

    fun keepDraft() {
        draftStateChanged = true
        val ui = _ui.value
        val id = ui.conversationId ?: return
        val shared = ui.sharedDraft?.copy(text = ui.input)?.takeIf { it.text.isNotBlank() || it.attachments.isNotEmpty() }
        if (ui.sharedDraft != null) {
            if (shared == null) sharedDrafts?.clear(id)
            else sharedDrafts?.save(shared)
        }
        val draft = ui.draft().copy(sharedDraft = shared)
        drafts.update { if (draft.hasContent) it + (id to draft) else it - id }
    }

    fun restoreDraft(ui: ChatUi): ChatUi {
        val id = ui.conversationId ?: return ui
        val draft = drafts.value[id] ?: return ui
        drafts.update { it - id }
        return draft.applyTo(ui)
    }

    fun updateDraft(id: String, change: (ComposerDraft) -> ComposerDraft) {
        if (id in _deleted.value) return
        if (_ui.value.conversationId == id) _ui.update { change(it.draft()).applyTo(it) }
        else drafts.update { saved ->
            val draft = change(saved[id] ?: ComposerDraft())
            if (draft.hasContent) saved + (id to draft) else saved - id
        }
    }

    /** A conversation that was deleted (or is being deleted): the sidebar stops listing it on the spot, without waiting for the deletion to finish. */
    val _deleted = MutableStateFlow<Set<String>>(emptySet())

    /** Ones whose deletion is not finished. */
    val deleting = mutableSetOf<String>()

    /** The result of the last branch workspace copy (over the limit, the target already has inbox, and so on); call [clearBranchCopy] after the UI has shown the notice. */
    val _branchCopy = MutableStateFlow<BranchCopyResult?>(null)
    val parked = mutableMapOf<String, Parked>()
    val parkedJobs = mutableMapOf<String, Job>()

    /** The switch is re-read when there is no task, and also when starting a task or changing conversation ([refreshParallel]): changing the switch midway through a task being followed here does not change the behavior of this round. */
    var parallelOn = parallelFlag()

    fun parallel(): Boolean {
        if (liveIndex < 0 && activeConversations.value.isEmpty()) parallelOn = parallelFlag()
        return parallelOn
    }

    /**
     * Re-reads the switch when starting a task or changing conversation (when this UI is not following a task): a switch just changed in settings takes effect without rebuilding the UI,
     * consistent with the service re-reading it every time it starts a task. Tasks of other conversations keep running, and in the service they use the switch as it was when each started.
     */
    fun refreshParallel() {
        if (liveIndex < 0) parallelOn = parallelFlag()
    }

    /** The position of the task being followed in exchanges; -1 means none. */
    var liveIndex = -1
    var lingerJob: Job? = null

    /** A start queued behind the service wrap-up and not yet handed to the service; tapping stop during that time voids it directly. */
    var pendingStart: Job? = null

    /** The task being followed has opened a screen; once opened, the picture-in-picture is shown until the task ends (including the few seconds it stays after finishing). */
    var screenSeen = false

    /** The user closed the small picture of the task being followed (cleared when the task changes, see [PipUi.closed]). */
    var pipClosed = false

    fun attachmentUri(attachment: SharedDraftAttachment): String? =
        runCatching { sharedDraftUri(attachment) }.getOrNull()?.takeIf { it.isNotEmpty() }

    fun sharedAttachments(draft: SharedDraft): List<PendingAttachment> = draft.attachments.mapNotNull { attachment ->
        attachmentUri(attachment)?.let { PendingAttachment(it, attachment.name, attachment.size, attachment.photo) }
    }

    /** The turn that was stopped: while the note is still being written it is marked "Organizing"; once written, or if it cannot be written, the mark is removed. */
    fun withSummarizing(ex: Exchange, set: Set<String> = summarizing.value): Exchange {
        val st = ex.status as? ExchangeStatus.Cancelled ?: return ex
        val on = st.summary == null && ex.runId != null && ex.runId in set
        return if (st.summarizing == on) ex else ex.copy(status = st.copy(summarizing = on))
    }

    /** Whether the items the service exposes (take-over progress, whether there is a screen, exported files) are those of the task of the conversation on screen right now: under parallel tasks, look at whose is being displayed. */
    fun ownTask() = !parallel() || shownTask.value?.first == _ui.value.conversationId

    fun withNotes(ex: Exchange, notes: Map<String, RunNotes>): Exchange {
        val n = ex.runId?.let(notes::get) ?: return ex
        return ex.copy(memoryNotes = n.memoryNotes, usedMemory = n.usedMemory, skillNotes = n.skillNotes)
    }

    /**
     * Whether attachments can be added: when connected to the foreground they can be added at any time (a sentence with an attachment is dispatched as a new task, whether or not a task is running);
     * when not connected to the foreground (only in tests) the attachment starts directly with a new task, and can be added only when no task is running in this session.
     */
    fun canAttach(ui: ChatUi) = ui.attachEnabled && !ui.importing && (vm.deskFor(ui.conversationId) != null || ui.composer == ComposerMode.Idle)

    /**
     * When the small picture is given: the screen must have been opened (the other fields are computed as usual, and used directly the moment the screen opens). When the user closed the small picture of this task only the small button is left,
     * and it no longer expands automatically (nor does it pop open when take-over begins: what needs you is in the conversation card, and the small button turns orange).
     */
    fun gated(p: PipUi) = when {
        !screenSeen -> p.copy(visible = false, expanded = false, closed = false)
        pipClosed -> p.copy(expanded = false, closed = true)
        else -> p.copy(closed = false)
    }

    /** The turns saved in this conversation, together with the files exported by each turn and the memory and skill notices as of now. */
    fun saved(conversationId: String): List<Exchange> =
        runCatching { store.records(conversationId) }.getOrDefault(emptyList()).map { (t, files) -> withSummarizing(withNotes(fromTurn(t).copy(files = files), runNotes.value)) }

    /** The project id saved by this conversation; falls back to null when the project does not exist. */
    fun projectFor(conversationId: String?): String? =
        conversationId?.let { store.projectId(it) }?.takeIf { projectStore == null || projectStore.get(it) != null }

    /**
     * Tells the floating capsule which conversation the user is in right now ([CurrentChat]): the idle card of the capsule continues it, instead of guessing from whichever was last written in the conversation files.
     * If it cannot be written the UI is not affected.
     */
    fun markCurrent(current: CurrentChat) {
        runCatching { store.setCurrent(current) }
    }

    /** The progress and result of a bulk delete; the sidebar shows it at the bottom, and calls [clearDeleteBatch] after the notice. */
    val _deleteBatch = MutableStateFlow<DeleteBatch?>(null)

    fun busy() = _ui.value.composer != ComposerMode.Idle
}

/**
 * A conversation that was switched away from under parallel tasks while its task is still running: its question and answer (the original words, the standard, the steps, the files) and whether a screen was ever opened are all kept,
 * and in the background it keeps updating the steps by the state of its own task, and on switching back it is picked up as it was. It is dropped when the task ends (that turn is saved into the conversation by the service).
 */
internal class Parked(val exchange: Exchange, val screenSeen: Boolean, val pipClosed: Boolean = false)

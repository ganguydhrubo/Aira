package com.ganguydhrubo.aira.chat.ui
import com.ganguydhrubo.aira.cap.sandbox.AttachmentFailure
import com.ganguydhrubo.aira.chat.ConversationSummary
import com.ganguydhrubo.aira.chat.CurrentChat
import com.ganguydhrubo.aira.chat.SharedDraft
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import com.ganguydhrubo.aira.chat.ui.ChatReduce.state

/** The input box draft and drafts shared in from the system. */
internal class ChatDraftOps(private val vm: ChatViewModel, private val session: ChatSession) {
    private val _ui = session._ui
    private val drafts = session.drafts
    private var draftStateChanged by session::draftStateChanged
    private var sharedDraftSerial by session::sharedDraftSerial
    private val draftConversations get() = vm.draftConversations
    private var liveIndex by session::liveIndex
    private var lingerJob by session::lingerJob
    private var pendingStart by session::pendingStart
    private var screenSeen by session::screenSeen
    private var pipClosed by session::pipClosed
    private val store = vm.store
    private val sharedDrafts = vm.sharedDrafts

    fun withDrafts(history: List<ConversationSummary>): List<ConversationSummary> =
        draftConversations.value.filter { draft -> history.none { it.id == draft.id } }.map {
            it.copy(title = store.title(it.id) ?: it.title, pinnedAt = store.pinnedAt(it.id),
                page = store.pageOrigin(it.id), branchOf = store.branchOrigin(it.id), archivedAt = store.archivedAt(it.id),
                restoredAt = store.restoredAt(it.id), projectId = store.projectId(it.id) ?: it.projectId)
        } + history

    fun input(text: String) {
        if (text == _ui.value.input) return
        val id = session.draftConversation()
        val currentShared = _ui.value.sharedDraft
        val updatedShared = currentShared?.copy(text = text)?.takeIf { it.text.isNotBlank() || it.attachments.isNotEmpty() }
        if (currentShared != null) {
            if (updatedShared == null) sharedDrafts?.clear(id)
            else sharedDrafts?.save(updatedShared)
        }
        _ui.update { it.copy(input = text, sharedDraft = updatedShared) }
    }

    /** Restores the text through Android saved state just like the original input box; attachment grants are still kept only in the current process. */
    internal fun saveDraftTexts(): List<String> {
        val ui = _ui.value
        val texts = drafts.value.mapValues { it.value.input } + listOfNotNull(ui.conversationId?.let { it to ui.input }).toMap()
        return listOf(ui.conversationId.orEmpty()) + texts.flatMap { (id, text) -> listOf(id, text) }
    }

    internal fun restoreDraftTexts(saved: List<String>) {
        // When an Activity is recreated, the state in the process is newer, so do not overwrite it with an old snapshot.
        if (draftStateChanged || saved.isEmpty()) return
        draftStateChanged = true
        saved.drop(1).chunked(2).filter { it.size == 2 }.forEach { (id, text) ->
            session.updateDraft(id) { it.copy(input = text) }
        }
        val id = saved.first().takeIf { it.isNotEmpty() } ?: return
        if (_ui.value.conversationId == null) {
            _ui.value = session.restoreDraft(_ui.value.copy(conversationId = id, exchanges = session.saved(id)))
            session.markCurrent(CurrentChat.Open(id))
        }
    }

    /**
     * System share entering a conversation draft: only prefills the input box/attachments, and the shared content itself never starts a task.
     * - [inCurrentConversation] false (a cold-start share while the UI is not alive in the background): enters a brand-new conversation draft, and a task running in the old conversation is kept in place.
     * - [inCurrentConversation] true (the UI is alive in the background): put into the currently open session; if the current session already has a draft it is attached to [ChatUi.pendingSharedDraft],
     *   and the UI dialog lets the user choose "Replace" or "Cancel".
     */
    fun openSharedDraft(
        prepared: SharedDraft,
        inCurrentConversation: Boolean = false,
        rejected: List<AttachmentFailure> = emptyList(),
        overLimit: Int = 0,
    ): Boolean {
        val drafts = sharedDrafts ?: return false
        session.refreshParallel()
        if (inCurrentConversation) {
            val hasUnsentDraft = !_ui.value.importing && _ui.value.draft().hasContent
            if (!hasUnsentDraft) return applySharedDraftToCurrent(prepared, rejected, overLimit)
            val id = session.draftConversation()
            val pending = prepared.copy(conversationId = id)
            // Replacing the pending draft and cleaning up its old attachments happen after the new draft is saved.
            if ((pending.attachments.isNotEmpty() && session.sharedAttachments(pending).size != pending.attachments.size) || !drafts.savePending(pending)) {
                drafts.discard(pending.attachments)
                return false
            }
            session.pendingSharedFailures = rejected
            session.pendingSharedOverLimit = overLimit
            _ui.update { it.copy(pendingSharedDraft = pending) }
            return true
        }
        if (pendingStart?.isActive == true &&
            (_ui.value.conversationId == null || _ui.value.exchanges.getOrNull(liveIndex) == null)
        ) {
            drafts.discard(prepared.attachments)
            return false
        }
        val id = store.newConversation()
        val (draft, attachments) = persistSharedDraft(id, prepared) ?: return false
        cancelPendingSharedDraft()
        session.keepDraft()
        val previous = _ui.value
        if (previous.conversationId == null) vm.bindPendingMainModel(id)
        if (previous.conversationId != id) vm.live.parkLive()
        // While the original task is still waiting for the service to wrap up, hand it over using the existing queuing ability of the service; its start and interjections must not follow the new draft.
        vm.sending.handOffPendingStart()
        lingerJob?.cancel()
        liveIndex = -1
        screenSeen = false
        pipClosed = false
        _ui.update {
            it.rebuildForConversation(
                conversationId = id,
                sharedDraft = draft,
                input = draft.text,
                attachments = attachments,
            ).copy(rejectedAttachments = rejected, overLimit = overLimit)
        }
        vm.refreshMainModel()
        session.markCurrent(CurrentChat.Open(id))
        return true
    }

    /** The user tapped "Replace" in the replace-draft dialog: overwrite the current session draft with the pending shared content. */
    fun confirmPendingSharedDraft(): Boolean {
        val pending = _ui.value.pendingSharedDraft ?: return false
        val failures = session.pendingSharedFailures
        val overLimit = session.pendingSharedOverLimit
        return applySharedDraftToCurrent(pending, failures, overLimit)
    }

    /** The user tapped "Cancel" in the replace-draft dialog or dismissed it: keep the original draft and clear the temporary attachment copies of this share. */
    fun cancelPendingSharedDraft() {
        val pending = _ui.value.pendingSharedDraft
        session.pendingSharedFailures = emptyList()
        session.pendingSharedOverLimit = 0
        if (pending != null) {
            _ui.update { if (it.pendingSharedDraft == pending) it.copy(pendingSharedDraft = null) else it }
        }
        sharedDrafts?.clearPending()
        if (pending != null) sharedDrafts?.discard(pending.attachments)
    }

    private fun applySharedDraftToCurrent(
        prepared: SharedDraft,
        rejected: List<AttachmentFailure>,
        overLimit: Int,
    ): Boolean {
        val id = _ui.value.conversationId ?: store.newConversation()
        val (draft, attachments) = persistSharedDraft(id, prepared) ?: return false
        vm.bindPendingMainModel(id)
        cancelPendingSharedDraft()
        draftStateChanged = true
        sharedDraftSerial++
        _ui.update {
            it.copy(
                conversationId = id,
                input = draft.text,
                attachments = attachments,
                sharedDraft = draft,
                quote = null,
                rejectedAttachments = rejected,
                overLimit = overLimit,
                pendingSharedDraft = null,
            )
        }
        vm.refreshMainModel()
        session.releaseUnusedLibraryCopies()
        session.markCurrent(CurrentChat.Open(id))
        return true
    }

    private fun persistSharedDraft(id: String, prepared: SharedDraft): Pair<SharedDraft, List<PendingAttachment>>? {
        val drafts = sharedDrafts ?: return null
        val draft = prepared.copy(conversationId = id)
        val attachments = session.sharedAttachments(draft)
        if ((draft.attachments.isNotEmpty() && attachments.size != draft.attachments.size) || !drafts.save(draft)) {
            drafts.discard(draft.attachments)
            return null
        }
        return draft to attachments
    }

    fun discardSharedDraft(target: SharedDraft? = _ui.value.sharedDraft) {
        val draft = target ?: return
        val isCurrent = _ui.value.sharedDraft == draft || drafts.value[draft.conversationId]?.sharedDraft == draft
        if (!isCurrent) return
        val sharedUris = draft.attachments.mapNotNull(session::attachmentUri).toSet()
        sharedDrafts?.clear(draft.conversationId)
        _ui.update { current ->
            if (current.sharedDraft == draft) current.copy(
                sharedDraft = null,
                // Private shared attachments are deleted together with the draft; ordinary pending attachments still belong to the global input box.
                attachments = current.attachments.filterNot { it.uri in sharedUris },
            ) else current
        }
        drafts.update { saved ->
            val existing = saved[draft.conversationId]
            if (existing?.sharedDraft != draft) saved
            else {
                val next = existing.copy(sharedDraft = null, attachments = existing.attachments.filterNot { it.uri in sharedUris })
                if (next.hasContent) saved + (draft.conversationId to next) else saved - draft.conversationId
            }
        }
    }
}

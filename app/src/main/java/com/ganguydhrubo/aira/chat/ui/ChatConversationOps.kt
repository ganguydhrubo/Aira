package com.ganguydhrubo.aira.chat.ui
import com.ganguydhrubo.aira.chat.CurrentChat
import com.ganguydhrubo.aira.chat.DeleteBatch
import com.ganguydhrubo.aira.chat.DeleteImpact
import com.ganguydhrubo.aira.chat.Project
import com.ganguydhrubo.aira.chat.ProjectDeleteImpact
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.ganguydhrubo.aira.settings.ui.models.refresh

/** Conversations and projects: open, switch, create, jump, delete, archive, rename, pin. */
internal class ChatConversationOps(private val vm: ChatViewModel, private val session: ChatSession) {
    private val _ui = session._ui
    private val _jump = session._jump
    private var jumpSerial by session::jumpSerial
    private val drafts = session.drafts
    private var draftStateChanged by session::draftStateChanged
    private val deviceImports = session.deviceImports
    private val _deleted = session._deleted
    private val deleting = session.deleting
    private var liveIndex by session::liveIndex
    private var lingerJob by session::lingerJob
    private var pendingStart by session::pendingStart
    private var screenSeen by session::screenSeen
    private var pipClosed by session::pipClosed
    private val _deleteBatch = session._deleteBatch
    private val scope = vm.scope
    private val actions = vm.actions
    private val store = vm.store
    private val activeConversations = vm.activeConversations
    private val clock = vm.clock
    private val deletionImpact = vm.deletionImpact
    private val removeConversation = vm.removeConversation
    private val sharedDrafts = vm.sharedDrafts
    private val projectStore = vm.projectStore
    private val projectDeletionImpact = vm.projectDeletionImpact
    private val removeProject = vm.removeProject
    private val workspaceResolver = vm.workspaceResolver

    /**
     * Switches to a conversation (with parallel on, it works even while a task runs): loads its history; if it has a task running, makes the service show that task and attaches to its current state.
     * With the switch off, same as [openConversation].
     */
    fun switchTo(conversationId: String) {
        session.refreshParallel()
        if (!session.parallel()) return openConversation(conversationId)
        if (conversationId == _ui.value.conversationId) return
        if (_ui.value.conversationId == null) vm.clearUnnumberedMainChoice()
        vm.drafting.cancelPendingSharedDraft()
        session.keepDraft()
        lingerJob?.cancel()
        if (conversationId != _ui.value.conversationId) vm.live.parkLive()
        val past = session.saved(conversationId)
        liveIndex = -1
        // A conversation without a task does not carry over takeover progress of another task; input content restores only the draft of the target conversation itself.
        _ui.update { session.restoreDraft(it.rebuildForConversation(conversationId = conversationId, exchanges = past, projectId = session.projectFor(conversationId))) }
        vm.refreshMainModel()
        session.markCurrent(CurrentChat.Open(conversationId))
        if (conversationId !in activeConversations.value) { vm.live.unpark(conversationId); actions.drainFollowUps(conversationId); return }
        vm.live.follow(conversationId, vm.live.unpark(conversationId))
    }

    /** Opens a conversation owned by a personal assistant or workflow: only switches the display, does not start other work, and keeps the user draft. */
    fun openWorkflowConversation(conversationId: String) {
        if (conversationId == _ui.value.conversationId) { vm.live.refresh(); return }
        if (_ui.value.conversationId == null) vm.clearUnnumberedMainChoice()
        session.refreshParallel()
        vm.drafting.cancelPendingSharedDraft()
        session.keepDraft()
        lingerJob?.cancel()
        vm.live.parkLive()
        val past = session.saved(conversationId)
        liveIndex = -1
        _ui.update { session.restoreDraft(it.rebuildForConversation(conversationId = conversationId, exchanges = past, projectId = session.projectFor(conversationId))) }
        vm.refreshMainModel()
        session.markCurrent(CurrentChat.Open(conversationId))
        if (conversationId !in activeConversations.value) { vm.live.unpark(conversationId); return }
        vm.live.follow(conversationId, vm.live.unpark(conversationId))
    }

    fun openPersonalTask(conversationId: String) {
        openWorkflowConversation(conversationId)
    }

    /**
     * Opens a conversation and jumps to a given message. When already in this conversation it only sets the jump, no reload;
     * while a task runs with parallel off it cannot open and the jump is not kept either; the caller can use [ChatUi.conversationId] to tell whether it succeeded.
     */
    fun openConversationAt(id: String, target: ChatTarget) {
        if (_ui.value.conversationId != id) openConversation(id)
        if (_ui.value.conversationId == id) _jump.value = ChatJump(id, target, ++jumpSerial)
    }

    /** Clears the request after the chat page scrolled to the target; do not clear by mistake when a new request came in the meantime. */
    fun consumeJump(jump: ChatJump) {
        _jump.update { if (it == jump) null else it }
    }

    /** Creates a new project. */
    fun createProject(name: String): Result<Project>? = projectStore?.create(name)

    /** Renames a project. */
    fun renameProject(projectId: String, name: String): Result<Project>? = projectStore?.rename(projectId, name)

    fun projectDeleteImpact(projectId: String): ProjectDeleteImpact = projectDeletionImpact(projectId)

    /** Deletes a project with all its member conversations and the shared workspace `p-<projectId>`. */
    fun deleteProject(projectId: String) {
        val members = store.list(includeArchived = true).filter { it.projectId == projectId }.map { it.id }
        val draftMembers = drafts.value.filterValues { it.projectId == projectId }.keys
        val openMember = _ui.value.conversationId?.takeIf {
            _ui.value.projectId == projectId || store.projectId(it) == projectId
        }
        val targets = (members + draftMembers + listOfNotNull(openMember)).distinct().filter { deleting.add(it) }
        targets.forEach { id ->
            drafts.update { it - id }
            sharedDrafts?.clear(id)
            workspaceResolver?.setDraftProject(id, null)
            _deleted.update { it + id }
            if (id == _ui.value.conversationId) startOver(id) else vm.live.unpark(id)
        }
        if (_ui.value.conversationId == null && _ui.value.projectId == projectId) {
            _ui.update { it.copy(projectId = null) }
        }
        session.releaseUnusedLibraryCopies()
        scope.launch {
            try {
                removeProject(projectId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _deleted.update { it - targets.toSet() }
            } finally {
                deleting.removeAll(targets.toSet())
            }
        }
    }

    /** Switches to a conversation; does not switch while a task runs. */
    fun openConversation(requested: String) {
        // The sub-conversation Aira uses to do one job is not shown to the user (notifications, mini window, old links may all point to it): open the chat it belongs to
        val id = store.deskParent(requested) ?: requested
        if (_ui.value.conversationId == id) return
        if (_ui.value.conversationId == null) vm.clearUnnumberedMainChoice()
        session.refreshParallel()
        if (session.parallel()) return switchTo(id)
        if (session.busy()) return
        vm.drafting.cancelPendingSharedDraft()
        session.keepDraft()
        val past = session.saved(id)
        liveIndex = -1
        _ui.update {
            session.restoreDraft(it.rebuildForConversation(conversationId = id, exchanges = past, takeoverStage = it.takeoverStage, projectId = session.projectFor(id)))
        }
        vm.refreshMainModel()
        session.markCurrent(CurrentChat.Open(id))
        // The task of this conversation was started elsewhere (floating pill, scheduled task): opening it attaches to it
        if (id in activeConversations.value) vm.live.follow(id) else {
            vm.live.unpark(id)
            actions.drainFollowUps(id)
        }
    }

    fun newConversation(projectId: String? = null) {
        if (_ui.value.conversationId == null) vm.clearUnnumberedMainChoice()
        val validProject = projectId?.takeIf { projectStore == null || projectStore.get(it) != null }
        session.refreshParallel()
        if (session.parallel()) {
            vm.drafting.cancelPendingSharedDraft()
            session.keepDraft()
            // Another task may still be running: give the new conversation an id first, so its state is not taken as this conversation
            lingerJob?.cancel()
            vm.live.parkLive()
            liveIndex = -1
            val fresh = store.newConversation()
            workspaceResolver?.setDraftProject(fresh, validProject)
            _ui.update { it.rebuildForConversation(conversationId = fresh, projectId = validProject) }
            vm.refreshMainModel()
            // Has not been spoken in yet: on the pill it is a new conversation card (id decided when spoken, see begin)
            session.markCurrent(CurrentChat.Fresh)
            return
        }
        if (session.busy()) return
        vm.drafting.cancelPendingSharedDraft()
        session.keepDraft()
        liveIndex = -1
        _ui.update { it.rebuildForConversation(conversationId = null, takeoverStage = it.takeoverStage, projectId = validProject) }
        vm.refreshMainModel()
        session.markCurrent(CurrentChat.Fresh)
    }

    /** Whether the on-screen conversation has a task running or queued right now. */
    fun currentRunning(): Boolean = _ui.value.conversationId?.let { it in activeConversations.value } == true

    /** What deleting [id] takes along: the confirm dialog in the sidebar uses it to state that the task will be stopped and scheduled tasks deleted. */
    fun deleteImpact(id: String): DeleteImpact = deletionImpact(id)

    /**
     * Deletes conversation [id] (the user confirmed in the sidebar): removed from the sidebar on the spot; if it is the on-screen one it is replaced by a new empty conversation.
     * Stopping the task, deleting scheduled tasks and deleting files happen in the background (see `ConversationDeleter`).
     */
    fun deleteConversation(id: String) {
        deleteConversations(listOf(id), report = false)
    }

    fun clearDeleteBatch() {
        _deleteBatch.value = null
    }

    /**
     * After the user multi-selects in the sidebar, deletes [ids] at once: removes them from the sidebar on the spot, then deletes one by one in the background.
     * While deleting, [deleteBatch] holds the total, how many are done and how many failed, and the sidebar shows progress and result from it.
     */
    fun deleteConversations(ids: Collection<String>) {
        deleteConversations(ids, report = true)
    }

    private fun deleteConversations(ids: Collection<String>, report: Boolean) {
        val targets = ids.filter { deleting.add(it) }
        if (targets.isEmpty()) return
        targets.forEach { id ->
            drafts.update { it - id }
            sharedDrafts?.clear(id)
            _deleted.update { it + id }
            if (id == _ui.value.conversationId) startOver(id) else vm.live.unpark(id)
        }
        session.releaseUnusedLibraryCopies()
        if (report) _deleteBatch.value = DeleteBatch(targets.size, 0, 0)
        scope.launch {
            var done = 0
            var failed = 0
            // One that cannot be deleted (storage read/write failure etc.) does not block the rest; at the end say honestly how many failed
            targets.forEach { id ->
                try {
                    deviceImports[id]?.join()
                    removeConversation(id)
                } catch (e: CancellationException) {
                    val unfinished = targets.drop(done).toSet()
                    deleting.removeAll(unfinished)
                    _deleted.update { it - unfinished }
                    throw e
                } catch (_: Exception) {
                    failed++
                    _deleted.update { it - id }
                }
                deleting -= id
                done++
                if (report) _deleteBatch.value = DeleteBatch(targets.size, done, failed)
            }
        }
    }

    /** The user renames conversation [id] in the sidebar: replaced with [title] (whitespace trimmed at both ends; empty does not change). A title generated later does not overwrite it. */
    fun renameConversation(id: String, title: String) {
        if (id in _deleted.value) return
        runCatching { store.rename(id, title) }
    }

    /** Pins or unpins conversation [id] in the sidebar. */
    fun setPinned(id: String, pinned: Boolean) {
        if (id in _deleted.value) return
        runCatching { store.setPinned(id, pinned, clock()) }
    }

    /**
     * Archives conversation [id] in the sidebar: collapsed from the list, content, workspace and scheduled tasks all untouched.
     * When the on-screen conversation is archived, first confirm that switching conversation is possible now, then replace it with a new empty conversation (the draft stays, continue using it after unarchiving).
     * A conversation with a running or queued task is not archived, returns false.
     */
    fun archiveConversation(id: String): Boolean {
        if (id in _deleted.value || id in deleting) return false
        if (id in activeConversations.value) return false
        val current = _ui.value.conversationId == id
        if (current) {
            session.refreshParallel()
            if (session.busy()) return false
        }
        val ok = runCatching { store.setArchived(id, true, clock()) }.getOrDefault(false)
        // Archive first then switch: when switching to the new conversation the sidebar re-reads, and the original is already not in the list
        if (ok && current) newConversation()
        return ok
    }

    /** Unarchives conversation [id] in the sidebar; it returns to its original place (a pinned one returns to pinned). */
    fun unarchiveConversation(id: String) {
        if (id in _deleted.value) return
        runCatching { store.setArchived(id, false) }
    }

    /** Multi-select restore in the archive view: unarchives one by one; already deleted ones are skipped. */
    fun unarchiveConversations(ids: Collection<String>) {
        ids.filter { it !in _deleted.value }.forEach { runCatching { store.setArchived(it, false) } }
    }

    /**
     * After multi-select in the normal sidebar, archives [ids] at once: unsaved first-turn drafts, running ones, deleted ones and the one currently viewed are skipped
     * (archiving the current conversation requires switching to a new one, which a batch does not do silently). Returns how many were actually archived.
     */
    fun archiveConversations(ids: Collection<String>): Int {
        val current = _ui.value.conversationId
        // Consistent with the sidebar basis for judging a saved conversation, cannot look at the ID alone: an unsent draft also has an ID.
        val savedIds = store.list(includeArchived = true).mapTo(mutableSetOf()) { it.id }
        return ids.count { id ->
            id in savedIds && id != current && id !in _deleted.value && id !in deleting && id !in activeConversations.value &&
                runCatching { store.setArchived(id, true, clock()) }.getOrDefault(false)
        }
    }

    /** The on-screen conversation was deleted: stop following its task (a start not yet handed to the service is voided), switch to a new empty conversation. */
    private fun startOver(id: String) {
        draftStateChanged = true
        vm.drafting.cancelPendingSharedDraft()
        vm.drafting.discardSharedDraft()
        lingerJob?.cancel()
        pendingStart?.cancel()
        pendingStart = null
        vm.live.unpark(id)
        liveIndex = -1
        screenSeen = false
        pipClosed = false
        val fresh = if (session.parallel()) store.newConversation() else null
        _ui.update { it.rebuildForConversation(conversationId = fresh) }
        vm.refreshMainModel()
        // The on-screen conversation switched to a new empty one: the pill no longer follows the deleted one
        session.markCurrent(CurrentChat.Fresh)
    }
}

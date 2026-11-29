package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.cap.web.KeptPage
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.chat.BranchCopyResult
import com.ganguydhrubo.aira.chat.BranchWorkspace
import com.ganguydhrubo.aira.chat.ConversationSettings
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.chat.ConversationSummary
import com.ganguydhrubo.aira.chat.CurrentChat
import com.ganguydhrubo.aira.chat.DeleteBatch
import com.ganguydhrubo.aira.chat.DeleteImpact
import com.ganguydhrubo.aira.chat.Project
import com.ganguydhrubo.aira.chat.ProjectDeleteImpact
import com.ganguydhrubo.aira.chat.ProjectStore
import com.ganguydhrubo.aira.chat.SharedDraft
import com.ganguydhrubo.aira.chat.SharedDraftAttachment
import com.ganguydhrubo.aira.chat.SharedDraftStore
import com.ganguydhrubo.aira.chat.SharedFile
import com.ganguydhrubo.aira.chat.WorkspaceResolver
import com.ganguydhrubo.aira.cap.sandbox.AttachmentFailure
import com.ganguydhrubo.aira.cap.sandbox.ImportResult
import com.ganguydhrubo.aira.core.agent.QuoteMessage
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.learn.memory.MemoryItem
import com.ganguydhrubo.aira.core.learn.memory.MemoryNote
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.learn.skills.SkillNote
import com.ganguydhrubo.aira.memory.RunNotes
import com.ganguydhrubo.aira.settings.ModelChoice
import com.ganguydhrubo.aira.settings.Prerequisites
import com.ganguydhrubo.aira.takeover.Takeover
import com.ganguydhrubo.aira.task.SteerNote
import com.ganguydhrubo.aira.task.SteerState
import com.ganguydhrubo.aira.task.QueuedFollowUp
import com.ganguydhrubo.aira.task.QueuedSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.ganguydhrubo.aira.core.assembly.knownTools
import kotlin.coroutines.CoroutineContext
import com.ganguydhrubo.aira.chat.ui.ChatReduce.active
import com.ganguydhrubo.aira.chat.ui.ChatReduce.reduce
import com.ganguydhrubo.aira.chat.ui.ChatReduce.sizeLabel
import com.ganguydhrubo.aira.chat.ui.ChatReduce.where
import com.ganguydhrubo.aira.chat.ui.ChatReduce.withAttachments
import com.ganguydhrubo.aira.files.ui.LibraryAddPlan
import com.ganguydhrubo.aira.files.ui.LibraryAttachmentResult
import com.ganguydhrubo.aira.files.ui.LibraryFileHandle
import com.ganguydhrubo.aira.files.ui.LibraryMergeResult
import com.ganguydhrubo.aira.files.ui.LibraryStaged
import com.ganguydhrubo.aira.settings.ui.models.refresh
import com.ganguydhrubo.aira.ui.ToolLabels

/**
 * State of the chat UI. The step list comes from what was actually done in run events (activity); the progress line is the model words for this step,
 * while waiting for the model only the status is shown. Text sent from the input box goes to the foreground of this session (see [DeskChatOps]), tasks the foreground dispatches run in their own child sessions.
 * Only one instance for the whole process, so when the UI is closed and reopened the steps of the running task are still there.
 */
class ChatViewModel(
    internal val scope: CoroutineScope,
    taskState: StateFlow<TaskState>,
    internal val takeoverStage: StateFlow<Takeover.Stage>,
    internal val actions: TaskActions,
    internal val store: ConversationStore,
    /**
     * The service still has a task (the previous task of this conversation is still finishing, or a task started elsewhere is running); with parallel off a new task waits for it to finish before going to the service,
     * so the new message of this conversation is not taken as an interjection into the previous task. While waiting, the message shows "Waiting for the previous task to finish" below it.
     */
    internal val serviceBusy: StateFlow<Boolean> = MutableStateFlow(false),
    /** Turns a package name into the app display name (for the confirmation card). */
    internal val appLabel: (String) -> String = { it },
    /**
     * Whether the current task has a virtual screen. The screen is built only at the first app open; a task that never built one (pure conversation, answerable without the phone) gets no picture-in-picture,
     * questions and confirmations are all in the chat cards.
     */
    internal val screenOpen: StateFlow<Boolean> = MutableStateFlow(false),
    /**
     * Run record id of the task that just ended, written by the service before it reports the end; when the end state arrives it is attached to that question and answer,
     * so the card has "View process". If it changes later the ended one is not changed.
     */
    internal val endedRunId: StateFlow<String?> = MutableStateFlow(null),
    /**
     * Run record id of the task running in the conversation (available from the very start of the task; null while not assigned yet). Taken per conversation, like [endedRunIds],
     * not looking at the "displayed task" the service exposes: with parallel that may be another conversation. Attached while running, so "Run process" can be opened right away.
     */
    internal val liveRunId: (conversationId: String) -> String? = { null },
    /** Run record id of the most recently ended task of each conversation; when given, it is taken by the conversation the card is in, not the one above (which only follows the displayed task). */
    internal val endedRunIds: StateFlow<Map<String, String?>>? = null,
    /** Switch parallelTasks: when on, tasks of different conversations can run at once, and the UI follows only the task of the on-screen conversation. Re-read when the UI is not following a task. */
    internal val parallelFlag: () -> Boolean = { false },
    /** The task the service is displaying: (conversation, state), written together; with parallel it replaces [taskState], state of other conversations does not come in. */
    internal val shownTask: StateFlow<Pair<String, TaskState>?> = MutableStateFlow(null),
    /** The conversation of the task running or queued. */
    internal val activeConversations: StateFlow<List<String>> = MutableStateFlow(emptyList()),
    /** The original words of the task running in that conversation; used when switching over to keep displaying it. */
    internal val runGoal: (String) -> String? = { null },
    /** The own state of the task running in that conversation (whoever the service is displaying now); after switching away it is used to keep recording that question and answer steps. */
    internal val runState: (String) -> StateFlow<TaskState>? = { null },
    /** The own takeover progress of the task running in that conversation; used when the question card of the main chat draws takeover buttons for the job being handled. */
    internal val runStage: (String) -> StateFlow<Takeover.Stage>? = { null },
    /** Memory and skill hints added after the task ends, by run id. */
    internal val runNotes: StateFlow<Map<String, RunNotes>> = MutableStateFlow(emptyMap()),
    internal val learning: LearningActions? = null,
    /** The memory entries now (read from encrypted storage); the hint text and the "used" content are fetched from here on demand, the conversation file stores no content. */
    internal val memoryItems: StateFlow<List<MemoryItem>> = MutableStateFlow(emptyList()),
    /** Whether the sandbox is ready. */
    internal val sandboxReady: StateFlow<Boolean> = MutableStateFlow(false),
    /** Files exported by the current task; cleared by the service when the task starts. */
    internal val sharedFiles: StateFlow<List<SharedFile>> = MutableStateFlow(emptyList()),
    /** Audio generated by the current task and kept in the workspace; cleared by the service when the task starts. */
    internal val generatedAudios: StateFlow<List<com.ganguydhrubo.aira.core.chat.GeneratedAudio>> = MutableStateFlow(emptyList()),
    /** Images generated by the current task and kept in the workspace; cleared by the service when the task starts. */
    internal val generatedPhotos: StateFlow<List<com.ganguydhrubo.aira.core.chat.GeneratedPhoto>> = MutableStateFlow(emptyList()),
    /** Videos generated by the current task and kept in the workspace; cleared by the service when the task starts. */
    internal val generatedVideos: StateFlow<List<com.ganguydhrubo.aira.core.chat.GeneratedVideo>> = MutableStateFlow(emptyList()),
    /** Copies the selected files (content URI strings) into inbox/ of the conversation workspace. */
    internal val importAttachments: suspend (conversationId: String, uris: List<String>) -> ImportResult = { _, _ -> ImportResult(emptyList(), emptyList()) },
    /** Reads the name, size and whether it is a photo of the selected file (content URI string); the disk reading is put on a background thread by the caller. */
    internal val describeAttachments: suspend (uris: List<String>) -> List<PendingAttachment> = { uris -> uris.map { PendingAttachment(it, it.substringAfterLast('/'), 0L) } },
    /** Wording of the tool in the step row. */
    internal val toolLabels: ToolLabels = ToolLabels(knownTools()),
    /** What the displayed task actually did (activity in run events). */
    internal val activities: StateFlow<List<RunEvent.Activity>> = MutableStateFlow(emptyList()),
    /** Interjections received by the displayed task and where they went. */
    internal val steers: StateFlow<List<SteerNote>> = MutableStateFlow(emptyList()),
    /** When a call is waiting for the owner to reply, the next message sent in this conversation goes to the call (returns true, no task and no interjection); returns false when not waiting. */
    internal val ownerAnswer: (conversationId: String, text: String) -> Boolean = { _, _ -> false },
    /** The queue of the whole process; here only the items of the current conversation not yet taken by the service. */
    private val followUps: StateFlow<List<QueuedFollowUp>> = MutableStateFlow(emptyList()),
    /** The runs (run ids) still writing a note after being stopped; the "Summarising what was done..." shows under that turn. */
    internal val summarizing: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
    /** Clock for computing elapsed time (milliseconds). */
    internal val clock: () -> Long = System::currentTimeMillis,
    /** What deleting a conversation takes along (see `ConversationDeleter.impact`). */
    internal val deletionImpact: (String) -> DeleteImpact = { DeleteImpact(runningTask = false, schedules = 0) },
    /** Deletes a conversation and everything belonging to it (see `ConversationDeleter.delete`). */
    internal val removeConversation: suspend (String) -> Unit = {},
    /** The page kept running in the background after the task ends (at most one globally); the conversation page shows a line under the turn it came from, and the top bar says "1 web page kept in the background". */
    val keptPage: StateFlow<KeptPage?> = MutableStateFlow(null),
    /** Closes the kept page (the user tapped "Close" on that line). */
    private val closeKept: () -> Unit = {},
    /** On branching, copies inbox/ (attachments) of the source conversation workspace and the generated audio, images and videos (out/audio, out/images, out/video); when not injected only the turns are copied. */
    internal val branchWorkspace: BranchWorkspace? = null,
    /** Branch title: appends a localised suffix after the source title or the first message (truncated when too long); as is by default. */
    internal val branchTitle: (String) -> String = { it },
    /** Persistence of the system share draft; internal image file names become content addresses of this app provider. */
    internal val sharedDrafts: SharedDraftStore? = null,
    internal val sharedDraftUri: (SharedDraftAttachment) -> String = { it.fileName },
    /** Where reading and writing the conversation record and copying a branch is done. */
    internal val io: CoroutineContext = Dispatchers.IO,
    /** While learning from the user no other task is started, and the message is not recorded as already started. */
    internal val teaching: () -> Boolean = { false },
    internal val onTeachingBlocked: () -> Unit = {},
    /** The user paused Aira: this message is not sent (not into the foreground, no task started), and a hint is shown. */
    internal val paused: () -> Boolean = { false },
    internal val onPausedBlocked: () -> Unit = {},
    /** Reads an answer aloud; does nothing when no voice model is configured. */
    private val speakText: suspend (String) -> Unit = {},
    private val stopVoice: () -> Unit = {},
    private val voicePlayback: StateFlow<com.ganguydhrubo.aira.voice.VoicePlayback> =
        MutableStateFlow(com.ganguydhrubo.aira.voice.VoicePlayback.Idle),
    private val voiceReady: StateFlow<Boolean> = MutableStateFlow(false),
    /** Every finished answer is read aloud automatically; off by default. */
    internal val autoRead: StateFlow<Boolean> = MutableStateFlow(false),
    /** Plays an audio clip in the workspace (conversation id, path); does nothing by default. */
    private val playAudio: suspend (String, String) -> Unit = { _, _ -> },
    /** Opens a video in the workspace with the system player (conversation id, path); does nothing by default. */
    private val playVideo: suspend (String, String) -> Unit = { _, _ -> },
    /** Takes the first frame of a video in the workspace as a cover (conversation id, path); null when it cannot be taken. */
    private val videoPosterLoader: suspend (String, String) -> android.graphics.Bitmap? = { _, _ -> null },
    private val voiceFailed: (String) -> Unit = {},
    /** Project group list and the entry to delete a project; when null only shown as plain conversations. */
    internal val projectStore: ProjectStore? = null,
    internal val projectDeletionImpact: (String) -> ProjectDeleteImpact = { ProjectDeleteImpact(0, 0, 0) },
    internal val removeProject: suspend (String) -> Unit = {},
    internal val workspaceResolver: WorkspaceResolver? = null,
    /** Read-only catalogue of conversation main models; when not injected (old tests/previews) the model entry is not shown. */
    internal val mainModels: MainModelCatalog? = null,
    /** Chat goes through the foreground: what is typed goes to the foreground of this session, dispatched tasks hang as cards; when not given (only in tests) tasks start directly as before. */
    desk: DeskChatDeps? = null,
) {
    internal val session = ChatSession(this)
    internal val live = ChatLiveFollow(this, session)
    internal val chats = ChatConversationOps(this, session)
    internal val branching = ChatBranchOps(this, session)
    internal val attaching = ChatAttachmentOps(this, session)
    internal val drafting = ChatDraftOps(this, session)
    internal val sending = ChatSendOps(this, session)
    internal val noting = ChatNoteOps(this, session)
    internal val desking: ChatDesk? = desk?.let { ChatDesk(this, session, it) }

    /** Attaches to the foreground of this session; null when there is no foreground attached, or this is the conversation of a task dispatched by the foreground (talk straight to the task as before, see [ChatDesk.handles]). */
    internal fun deskFor(conversationId: String?): ChatDesk? = desking?.takeIf { it.handles(conversationId) }
    private var autoReadKey by session::autoReadKey
    private val _ui = session._ui
    private val _jump = session._jump
    private val drafts = session.drafts
    private val _deleted = session._deleted
    private val deleting = session.deleting
    private val _branchCopy = session._branchCopy
    private val _deleteBatch = session._deleteBatch

    /** Project group list; empty or not injected means no project groups are shown. */
    val projects: StateFlow<List<Project>> = projectStore?.projects ?: MutableStateFlow(emptyList())
    private val _collapsedProjects = MutableStateFlow<Set<String>>(emptySet())
    val collapsedProjects: StateFlow<Set<String>> = _collapsedProjects.asStateFlow()

    fun toggleProjectCollapsed(projectId: String) {
        _collapsedProjects.update { if (projectId in it) it - projectId else it + projectId }
    }

    /** The user closed on the conversation page the page kept in the background. */
    fun closeKeptPage() = closeKept()

    /** Speaking state; the "Read aloud / Stop" under an answer is shown by it. */
    val voice: StateFlow<com.ganguydhrubo.aira.voice.VoicePlayback> get() = voicePlayback

    /** Whether a voice model is available; when not, the read-aloud entry is not shown. */
    val canSpeak: StateFlow<Boolean> get() = voiceReady

    fun speak(text: String) {
        scope.launch {
            try {
                speakText(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                voiceFailed(tr(R.string.task_error, e.message ?: e.javaClass.simpleName))
            }
        }
    }

    fun stopSpeaking() = stopVoice()

    /** Plays one audio clip generated in this turn; does nothing without a conversation id. */
    fun playAudio(path: String) {
        val id = _ui.value.conversationId ?: return
        scope.launch { playAudio(id, path) }
    }

    /** Opens one video generated in this turn with the system player; does nothing without a conversation id. */
    fun playVideo(path: String) {
        val id = _ui.value.conversationId ?: return
        scope.launch { playVideo(id, path) }
    }

    /** Cover (first frame) of a video card; returns null when it cannot be taken. */
    suspend fun loadVideoPoster(path: String): android.graphics.Bitmap? {
        val id = _ui.value.conversationId ?: return null
        return videoPosterLoader(id, path)
    }

    val ui: StateFlow<ChatUi> = _ui.asStateFlow()
    val jump: StateFlow<ChatJump?> = _jump.asStateFlow()

    /** The choice of a not yet materialised conversation is kept by the process-level [ConversationStore]; it is written to the side file only when the first message is accepted. */
    private val materializedMainChoices = mutableSetOf<String>()

    internal fun refreshMainModel() {
        val catalog = mainModels
        if (catalog == null) {
            _ui.update { it.copy(mainModel = MainModelUi()) }
            return
        }
        val id = _ui.value.conversationId
        val saved = when {
            store.hasPendingMainChoice(id) -> store.pendingMainChoice(id)
            id != null && (id in materializedMainChoices || store.exists(id)) -> runCatching { store.settings(id).main }.getOrNull()
            else -> null
        }
        val usable = catalog.usable(saved)
        val global = catalog.globalLabel()
        val options = catalog.options()
        val model = MainModelUi(
            available = global != null || options.isNotEmpty() || usable != null,
            override = saved,
            label = if (saved != null && usable != null) catalog.label(usable) else global,
            group = usable?.let(catalog::isGroup) == true,
            fallback = saved != null && usable == null,
            globalLabel = global,
            options = options,
        )
        _ui.update { it.copy(mainModel = model) }
    }

    /** The choice affects only the next task; a task being executed keeps using the model snapshot frozen at its start. */
    fun chooseMainModel(choice: ModelChoice?) {
        val catalog = mainModels ?: return
        if (choice != null && catalog.usable(choice) == null) return
        val id = _ui.value.conversationId
        if (id != null && (id in materializedMainChoices || store.exists(id))) {
            if (!store.setSettings(id, ConversationSettings(choice))) return
            store.clearPendingMainChoice(id)
        } else {
            store.setPendingMainChoice(id, choice)
        }
        refreshMainModel()
    }

    /** When the foreground builds the model it reads the effective choice at this moment; a first-message choice not yet saved is included. */
    internal fun effectiveMainModelChoice(id: String?): ModelChoice? =
        if (store.hasPendingMainChoice(id)) store.pendingMainChoice(id)
        else id?.let { runCatching { store.settings(it).main }.getOrNull() }

    /** Binds the choice when the draft id is settled; moved back to the null key after the foreground refuses. */
    internal fun bindPendingMainModel(id: String) = store.movePendingMainChoice(null, id)

    internal fun unbindPendingMainModel(id: String) = store.movePendingMainChoice(id, null)

    internal fun flushPendingMainModel(id: String) {
        if (!store.hasPendingMainChoice(id)) return
        val choice = store.pendingMainChoice(id)
        if (store.setSettings(id, ConversationSettings(choice))) {
            store.clearPendingMainChoice(id)
            materializedMainChoices += id
        }
    }

    internal fun clearUnnumberedMainChoice() = store.clearPendingMainChoice(null)

    /** A draft whose first message has not been sent can also be found again from the sidebar; a conversation with history keeps its original title in the sidebar. */
    val draftConversations = combine(drafts, _ui) { saved, current ->
        val all = saved + listOfNotNull(current.conversationId?.let { it to current.draft() }).toMap()
        all.filterValues { it.hasContent }.map { (id, draft) ->
            ConversationSummary(id,
                ChatCopy.plainTitle(draft.input).takeIf { it.isNotBlank() }
                    ?: draft.attachments.firstOrNull()?.name ?: tr(R.string.chat_new), 0L,
                projectId = session.projectFor(id) ?: draft.projectId)
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    val deleted: StateFlow<Set<String>> = _deleted.asStateFlow()
    val branchCopy: StateFlow<BranchCopyResult?> = _branchCopy.asStateFlow()

    /** Conversations other than the on-screen one that have a task running or queued (the "n more tasks in progress" at the top). */
    val otherRunning: StateFlow<List<String>> = combine(activeConversations, _ui.map { it.conversationId }.distinctUntilChanged()) { active, current ->
        active.filter { it != current }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        // With the switch off it is also recognised by the conversation carried in the state: tasks of other conversations (started by the floating pill or scheduled tasks) are not attached to the on-screen conversation
        scope.launch { taskState.collect { s -> if (!session.parallel()) shownTask.value?.let { live.onShown(it.first, s) } ?: live.onState(s) } }
        scope.launch { shownTask.collect { t -> if (t != null && session.parallel()) live.onShown(t.first, t.second) } }
        // Queue strip: only shows items of the current conversation that are explicitly queued and not yet taken by the service; the fallback is represented by the SteerState.Next line of interjections.
        // Combined with the whole ChatUi (not only conversationId): when switching conversation / rebuilding ChatUi the queue must be filled back even if the id did not change.
        scope.launch {
            combine(followUps, _ui) { list, ui ->
                val id = ui.conversationId
                if (id == null) emptyList() else list.filter {
                    it.conversationId == id && !it.claimed && it.source == QueuedSource.Explicit
                }
            }.collect { queued -> _ui.update { if (it.queued == queued) it else it.copy(queued = queued) } }
        }
        // Whoever saved into the on-screen conversation (floating pill, scheduled task, here), it is filled in from the saved copy
        scope.launch {
            store.changes.collect { id ->
                if (id == _ui.value.conversationId) {
                    live.syncSaved(id)
                    refreshMainModel()
                }
                // A deleted conversation was saved into again by someone: list it again
                if (id in _deleted.value && id !in deleting && store.turns(id).isNotEmpty()) _deleted.update { it - id }
            }
        }
        // With parallel only the takeover progress of the task of the on-screen conversation is taken
        scope.launch {
            takeoverStage.collect { s -> if (session.ownTask()) _ui.update { it.copy(takeoverStage = s) } }
        }
        // Only the criteria newly listed while a task is in progress are recognised: the old value at subscription may be from the previous task
        // Whether there is a screen, like the state, is per task: with parallel only that of the task of the on-screen conversation is taken
        scope.launch { screenOpen.collect { if (it && session.ownTask()) live.onScreenOpened() } }
        scope.launch { sandboxReady.collect { r -> _ui.update { it.copy(attachEnabled = r) } } }
        scope.launch { sharedFiles.collect { if (session.ownTask()) live.onSharedFiles(it) } }
        scope.launch { autoRead.collect { if (!it) autoReadKey = null } }
        scope.launch { generatedAudios.collect { if (session.ownTask()) live.onAudios(it) } }
        scope.launch { generatedPhotos.collect { if (session.ownTask()) live.onPhotos(it) } }
        scope.launch { generatedVideos.collect { if (session.ownTask()) live.onVideos(it) } }
        scope.launch { runNotes.collect { notes -> _ui.update { ui -> ui.copy(exchanges = ui.exchanges.map { session.withNotes(it, notes) }) } } }
        scope.launch { activities.collect { if (session.ownTask()) live.onActivities(it) } }
        scope.launch { steers.collect { if (session.ownTask()) live.onSteers(it) } }
        // Registering the task in the task list (original words become available) may be later than its first state: then the question and answer attached at that time is filled with the original words
        scope.launch { activeConversations.collect { live.fillGoal() } }
        scope.launch { summarizing.collect { set -> _ui.update { ui -> ui.copy(exchanges = ui.exchanges.map { session.withSummarizing(it, set) }) } } }
        mainModels?.let { catalog -> scope.launch { catalog.changes.collect { refreshMainModel() } } }
        // Shared attachments have a private copy and can be restored; only the one of the current conversation goes into the input box, the rest stay in their own drafts
        sharedDrafts?.readAll()?.forEach { draft ->
            drafts.update { it + (draft.conversationId to ComposerDraft(input = draft.text,
                attachments = session.sharedAttachments(draft), sharedDraft = draft)) }
        }
        desking?.start()
        val current = store.currentChat() as? CurrentChat.Open
        val pending = sharedDrafts?.readPending()?.takeIf { current != null && it.conversationId == current.id }
        if (current != null && (current.id in drafts.value || pending != null)) {
            _ui.value = session.restoreDraft(_ui.value.rebuildForConversation(conversationId = current.id, exchanges = session.saved(current.id)))
                .copy(pendingSharedDraft = pending)
        }
        refreshMainModel()
    }

    val deleteBatch: StateFlow<DeleteBatch?> = _deleteBatch.asStateFlow()

    /** The app or site being operated (the most recent thing that had a target); used by the top bar subtitle "Working in ...". null when none. */
    fun livePlace(ex: Exchange): String? =
        ex.activities.lastOrNull { !it.target.isNullOrBlank() }?.target?.let { where(it, appLabel) }

    /** The original words of the task running in that conversation; used as the title of the entry in the sidebar "In progress" that is not yet saved in the conversation list. */
    fun runningGoal(conversationId: String): String? = runGoal(conversationId)

    /** Whether we can switch to another conversation: any time with parallel, otherwise wait until the task of this conversation ends. */
    fun canSwitch() = session.parallel() || !session.busy()

    // ChatSession
    fun busy() = session.busy()

    // ChatLiveFollow
    fun refresh() = live.refresh()

    // ChatConversationOps
    fun switchTo(conversationId: String) = chats.switchTo(conversationId)
    fun openWorkflowConversation(conversationId: String) = chats.openWorkflowConversation(conversationId)
    fun openPersonalTask(conversationId: String) = chats.openPersonalTask(conversationId)
    fun openConversationAt(id: String, target: ChatTarget) = chats.openConversationAt(id, target)

    /** Voice call records of this conversation (used by the chat page to draw the call start/end lines); empty when there is no conversation. */
    fun calls(conversationId: String?): kotlinx.coroutines.flow.Flow<List<com.ganguydhrubo.aira.chat.ConversationCall>> =
        conversationId?.let(store::observeCalls) ?: kotlinx.coroutines.flow.flowOf(emptyList())
    /** The titles generated by the session of each job the foreground dispatched (used for "things in this conversation"); ones not generated yet are not in it. */
    suspend fun deskTaskTitles(ids: List<String>): Map<String, String> =
        kotlinx.coroutines.withContext(io) { ids.mapNotNull { id -> store.title(id)?.let { id to it } }.toMap() }
    fun consumeJump(jump: ChatJump) = chats.consumeJump(jump)
    fun createProject(name: String): Result<Project>? = chats.createProject(name)
    fun renameProject(projectId: String, name: String): Result<Project>? = chats.renameProject(projectId, name)
    fun projectDeleteImpact(projectId: String): ProjectDeleteImpact = chats.projectDeleteImpact(projectId)
    fun deleteProject(projectId: String) = chats.deleteProject(projectId)
    fun openConversation(id: String) = chats.openConversation(id)
    fun newConversation(projectId: String? = null) = chats.newConversation(projectId)
    fun currentRunning(): Boolean = chats.currentRunning()
    fun deleteImpact(id: String): DeleteImpact = chats.deleteImpact(id)
    fun deleteConversation(id: String) = chats.deleteConversation(id)
    fun clearDeleteBatch() = chats.clearDeleteBatch()
    fun deleteConversations(ids: Collection<String>) = chats.deleteConversations(ids)
    fun renameConversation(id: String, title: String) = chats.renameConversation(id, title)
    fun setPinned(id: String, pinned: Boolean) = chats.setPinned(id, pinned)
    fun archiveConversation(id: String): Boolean = chats.archiveConversation(id)
    fun unarchiveConversation(id: String) = chats.unarchiveConversation(id)
    fun unarchiveConversations(ids: Collection<String>) = chats.unarchiveConversations(ids)
    fun archiveConversations(ids: Collection<String>): Int = chats.archiveConversations(ids)

    // ChatBranchOps
    fun branchTurn(key: String): Int? = branching.branchTurn(key)
    fun retryTurn(key: String): Int? = branching.retryTurn(key)
    fun clearBranchCopy() = branching.clearBranchCopy()
    suspend fun branchFrom(throughTurn: Int): String? = branching.branchFrom(throughTurn)
    suspend fun branchBefore(turn: Int): BranchRetry? = branching.branchBefore(turn)

    // ChatAttachmentOps
    fun attach(uris: List<String>, conversationId: String? = _ui.value.conversationId) = attaching.attach(uris, conversationId)
    internal fun importDeviceAttachments(conversationId: String, paths: List<String>, copy: suspend (String, String) -> com.ganguydhrubo.aira.core.workspace.DeviceFileImport) = attaching.importDeviceAttachments(conversationId, paths, copy)
    fun libraryTargetConversation(): String = attaching.libraryTargetConversation()

    /** The id of the current session; when it is still a blank new conversation it reserves the next one (the chat page stays on it), for entries like calls that must land in the current session. */
    fun claimConversation(): String = session.draftConversation()
    fun planLibraryAttachments(conversationId: String, sources: List<LibraryFileHandle>): LibraryAddPlan? = attaching.planLibraryAttachments(conversationId, sources)
    fun addLibraryAttachments(conversationId: String, items: List<LibraryStaged>, overLimit: Int = 0): LibraryMergeResult = attaching.addLibraryAttachments(conversationId, items, overLimit)
    fun addLibraryAttachment(conversationId: String, item: PendingAttachment, source: LibraryFileHandle? = null, release: () -> Unit = {}): LibraryAttachmentResult = attaching.addLibraryAttachment(conversationId, item, source, release)
    fun toggleAttachment(item: PendingAttachment): Boolean = attaching.toggleAttachment(item)
    fun removeAttachment(uri: String) = attaching.removeAttachment(uri)
    fun dismissRejected() = attaching.dismissRejected()

    // ChatDraftOps
    fun withDrafts(history: List<ConversationSummary>): List<ConversationSummary> = drafting.withDrafts(history)
    fun input(text: String) = drafting.input(text)
    internal fun saveDraftTexts(): List<String> = drafting.saveDraftTexts()
    internal fun restoreDraftTexts(saved: List<String>) = drafting.restoreDraftTexts(saved)
    fun openSharedDraft(
        prepared: SharedDraft,
        inCurrentConversation: Boolean = false,
        rejected: List<AttachmentFailure> = emptyList(),
        overLimit: Int = 0,
    ): Boolean = drafting.openSharedDraft(prepared, inCurrentConversation, rejected, overLimit)
    fun confirmPendingSharedDraft(): Boolean = drafting.confirmPendingSharedDraft()
    fun cancelPendingSharedDraft() = drafting.cancelPendingSharedDraft()

    // ChatSendOps
    fun quote(from: QuoteMessage.From, text: String) = sending.quote(from, text)
    fun clearQuote() = sending.clearQuote()
    fun send(text: String, check: Prerequisites.Check): Boolean = sending.send(text, check)
    fun startQueued() = sending.startQueued()
    fun cancelQueued(id: String): Boolean = sending.cancelQueued(id)
    fun editQueued(id: String): String? = sending.editQueued(id)
    fun withdrawSteer(messageId: String): Boolean = sending.withdrawSteer(messageId)
    fun editSteer(messageId: String): String? = sending.editSteer(messageId)
    fun dismissBlocked() = sending.dismissBlocked()
    fun cancel() = sending.cancel()
    fun resume() = sending.resume()
    fun takeOver() = sending.takeOver()
    fun handBack() = sending.handBack()
    fun finishedMyself() = sending.finishedMyself()
    fun skip() = sending.skip()
    fun answer(text: String) = sending.answer(text)
    fun approve(key: Int) = sending.approve(key)
    fun decline(key: Int) = sending.decline(key)
    fun expandPip() = sending.expandPip()
    fun attendPip() = sending.attendPip()
    fun collapsePip() = sending.collapsePip()
    fun closePip() = sending.closePip()
    fun reopenPip() = sending.reopenPip()
    fun togglePipSound() = sending.togglePipSound()

    /** Makes the service show task [taskId] dispatched by the foreground (its conversation id is the task id): the mini window picture follows, the on-screen conversation does not change. */
    fun showDeskScreen(taskId: String) = actions.show(taskId)

    /** Sound switch in the mini window of the task dispatched by the foreground. */
    fun togglePipSoundIn(taskId: String) = actions.togglePipSoundIn(taskId)

    // ChatDesk
    /** Whether the chat page is on screen: when it is, background reports are spoken by the foreground on the page, when not they go to the fallback (written back to the session, notification sent). */
    fun pageShown(shown: Boolean) { desking?.pageShown(shown) }

    /** One job dispatched by the foreground is asking a question, the user tapped [words] on the question card. */
    fun answerDeskTask(taskId: String, words: String) { desking?.answer(taskId, words) }

    /** The stop key of the input box: stops everything this session is doing: directly running tasks, words the foreground has not finished replying to, every item the foreground dispatched. */
    fun stopAll() {
        if (ui.value.composer == ComposerMode.Busy) cancel()
        desking?.stopAll()
    }

    /** Stops one job dispatched by the foreground. */
    fun cancelDeskTask(taskId: String) { desking?.cancel(taskId) }

    /** Buttons on the question card when a job being handled ([taskId] is the conversation it runs in) needs you to act: only affects this one; stop still goes through Aira. */
    internal fun deskNeedOps(taskId: String) = NeedOps(
        cancel = { cancelDeskTask(taskId) }, resume = { actions.resumeIn(taskId) }, takeOver = { actions.takeOverIn(taskId) },
        handBack = { actions.handBackIn(taskId) }, finishedMyself = { actions.finishedMyselfIn(taskId) }, skip = { actions.skipIn(taskId) },
        approve = { actions.approveIn(taskId, it) }, decline = { actions.declineIn(taskId, it) },
    )

    // ChatNoteOps
    fun noteText(note: MemoryNote): String = noting.noteText(note)
    fun undoNote(runId: String, note: MemoryNote) = noting.undoNote(runId, note)
    fun approveNote(runId: String, note: MemoryNote) = noting.approveNote(runId, note)
    fun rejectNote(runId: String, note: MemoryNote) = noting.rejectNote(runId, note)
    fun usedMemoryTexts(ids: List<String>): List<String> = noting.usedMemoryTexts(ids)
    fun viewSkill(note: SkillNote) = noting.viewSkill(note)
    fun restoreSkill(runId: String, note: SkillNote) = noting.restoreSkill(runId, note)
    fun deleteSkill(runId: String, note: SkillNote) = noting.deleteSkill(runId, note)

    companion object {
        const val DONE_LINGER_MS = 3_000L

        internal fun reduce(ex: Exchange, s: TaskState, appLabel: (String) -> String = { it }, toolLabel: (String) -> String = { it }): Exchange =
            ChatReduce.reduce(ex, s, appLabel, toolLabel)

        internal fun withAttachments(text: String, files: List<Pair<String, Long>>): String = ChatReduce.withAttachments(text, files)

        fun sizeLabel(bytes: Long): String = ChatReduce.sizeLabel(bytes)
    }
}

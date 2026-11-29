package com.ganguydhrubo.aira.chat.ui

import androidx.compose.foundation.gestures.scrollBy
import com.ganguydhrubo.aira.core.agent.QuoteMessage
import com.ganguydhrubo.aira.ui.components.DirectionalIcon
import com.ganguydhrubo.aira.ui.components.GlassSurface
import com.ganguydhrubo.aira.voicecall.ui.CallRecordsSheet
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskPhase
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskView
import com.ganguydhrubo.aira.chat.ChecklistSource
import com.ganguydhrubo.aira.chat.SavedChecklistStore
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.settings.Prerequisites
import com.ganguydhrubo.aira.settings.RecommendedTask
import com.ganguydhrubo.aira.settings.TaskTemplate
import com.ganguydhrubo.aira.settings.RecommendedTaskStore
import com.ganguydhrubo.aira.ui.components.ActionSheet
import com.ganguydhrubo.aira.ui.components.SheetAction
import com.ganguydhrubo.aira.ui.components.AiraDialog
import com.ganguydhrubo.aira.ui.components.PageBackground
import com.ganguydhrubo.aira.ui.components.ScrollToBottomButton
import com.ganguydhrubo.aira.ui.components.glassSource
import com.ganguydhrubo.aira.ui.components.rememberGlassBackdrop
import com.ganguydhrubo.aira.ui.components.scrollListToBottom
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraMotion
import com.ganguydhrubo.aira.ui.theme.AiraSize
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import com.ganguydhrubo.aira.ui.theme.WordmarkWeight
import com.ganguydhrubo.aira.voice.HoldToTalk
import com.ganguydhrubo.aira.voice.VoiceSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import com.ganguydhrubo.aira.files.ui.DeviceFileBrowser
import com.ganguydhrubo.aira.settings.ui.PhoneSetupLine
import com.ganguydhrubo.aira.settings.ui.StatusCopy
import com.ganguydhrubo.aira.task.ui.RecommendedTaskDialog
import com.ganguydhrubo.aira.task.ui.SavedChecklistsScreen
import com.ganguydhrubo.aira.task.ui.TaskFillDialog
import com.ganguydhrubo.aira.ui.LocalAdaptiveLayout
import com.ganguydhrubo.aira.voice.ui.voiceDim
import com.ganguydhrubo.aira.workflow.ui.WorkflowsScreen

/**
 * Conversation page: top bar (left opens the sidebar, middle the conversation title and what is being done now, right new conversation), the conversation scrolls between the top bar and the glass input bar.
 * In progress is a status line plus a vertical-line list of steps, no card; when you are needed it stays at the current step with a white card below; when finished the process folds into one line and the answer sits directly on the background.
 * The Agent virtual screen overlays the conversation as a floating mini window ([AgentPip]) and takes no layout space.
 */
@Composable
fun ChatScreen(
    vm: ChatViewModel,
    check: Prerequisites.Check,
    frames: StateFlow<Bitmap?>,
    webOpen: StateFlow<Boolean>,
    /** Entry for direct operation in the mini window (tap/swipe/back injected into the virtual screen); null when the screen is not built or the task has ended. */
    pipInput: StateFlow<com.ganguydhrubo.aira.cap.phone.display.PipInput?> = MutableStateFlow(null),
    /** The session holding the task that has a virtual screen (or an open web page) right now: when work dispatched by the foreground has a picture, the mini window follows it. */
    screens: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
    /** The user restored the sound of the mini window target app: the sound button shows "Mute", otherwise "Restore sound". */
    pipSoundOn: StateFlow<Boolean> = MutableStateFlow(false),
    /** The user turned on "Let me operate directly in the mini window" in settings. */
    pipOperateEnabled: Boolean = false,
    reduceMotion: Boolean,
    /** Top-left menu: opens the sidebar. */
    onOpenDrawer: () -> Unit,
    /** The "Go to settings" in a blocked hint. */
    openSettings: () -> Unit,
    /** The "View token usage" in the usage panel: jumps to the Token usage page in settings. */
    openUsage: () -> Unit = {},
    /** The "Browser" in the "+" panel: opens the built-in browser. */
    onOpenBrowser: () -> Unit = {},
    openRun: (String) -> Unit = {},
    /** The task needs the phone but phone operation is not ready: puts a go-to-settings line under that question and answer (when it cannot be matched to a specific turn it hangs at the end). */
    phoneSetupNeed: com.ganguydhrubo.aira.cap.phone.setup.PhoneSetupPrompt.Need? = null,
    openPhoneSetup: () -> Unit = {},
    /** Hold to talk on the input bar opens a session from here; when null only typing is possible. */
    voice: VoiceSource? = null,
    /** The "Choose" in "Voice input is not available yet". */
    openSpeechModel: () -> Unit = {},
    /** The "Download offline voice pack" in "Voice input is not available yet". */
    openVoicePacks: () -> Unit = {},
    /** Text in the input box not yet sent, handed to "Teach Aira" as a prefill; it does not start by itself. */
    onOpenTeach: (String) -> Unit = {},
    /** Home recommended tasks. When not passed the copy saved on this device is used; tests pass a separate store, to avoid touching user data. */
    recommendations: RecommendedTaskStore? = null,
    checklists: SavedChecklistStore? = null,
    workflows: com.ganguydhrubo.aira.workflow.WorkflowRuntime? = null,
    /** The "Manage personas" in the persona picker: opens the persona page in settings. */
    onOpenPersonas: () -> Unit = {},
    /** Earpiece button of the input bar: enters a voice call; not shown when null (normally always there, when unavailable it leads to the gate page). */
    onVoiceCall: (() -> Unit)? = null,
    /** The "View detailed process" of one item dispatched by the foreground: opens the process of this run, and when no run is found opens its conversation (the phase decides which run is taken). */
    openDeskRun: (taskId: String, phase: com.ganguydhrubo.aira.core.frontdesk.DeskTaskPhase) -> Unit = { _, _ -> },
    /** The "Call settings" in the top-right ⋯. */
    openCallSettings: () -> Unit = {},
) {
    val checklistStore = checklists ?: (LocalContext.current.applicationContext as? AiraApp)?.savedChecklists
    val workflowRuntime = workflows ?: (LocalContext.current.applicationContext as? AiraApp)?.workflows
    val recommendationStore = recommendations
        ?: (LocalContext.current.applicationContext as? AiraApp)?.recommendedTasks
    val appContext = LocalContext.current.applicationContext
    val recommendedTasksFlow = remember(recommendationStore) {
        recommendationStore?.also {
            it.ensureLoaded(seed = { ChatCopy.recommendationSeeds() }, retired = { ChatCopy.retiredRecommendationSeeds(appContext) })
        }?.tasks
            ?: MutableStateFlow<List<RecommendedTask>>(emptyList())
    }
    val recommendedTasks by recommendedTasksFlow.collectAsState()
    val ui by vm.ui.collectAsState()
    val projects by vm.projects.collectAsState()
    val currentProject = remember(projects, ui.projectId) { ui.projectId?.let { pid -> projects.firstOrNull { it.id == pid } } }
    var deviceBrowserConversation by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(ui.conversationId, deviceBrowserConversation) {
        if (deviceBrowserConversation != null && deviceBrowserConversation != vm.ui.value.conversationId) deviceBrowserConversation = null
    }
    deviceBrowserConversation?.takeIf { it == ui.conversationId }?.let { id ->
        DeviceFileBrowser(vm, id) { deviceBrowserConversation = null }
    }
    val pendingJump by vm.jump.collectAsState()
    val callLog by remember(ui.conversationId) { vm.calls(ui.conversationId) }.collectAsState(emptyList())
    val calls = remember(ui.exchanges, callLog) { callMarks(ui.exchanges, callLog) }
    val others by vm.otherRunning.collectAsState()
    val keptAny by vm.keptPage.collectAsState()
    // Only this conversation own kept page
    val kept = keptAny?.takeIf { it.conversationId == ui.conversationId }
    val live by frames.collectAsState()
    val webLive by webOpen.collectAsState()
    val pipInputLive by pipInput.collectAsState()
    // As soon as the task ends the virtual screen is released; on completion the mini window stays a few more seconds for the tick, keeping the last frame
    var lastFrame by remember { mutableStateOf<Bitmap?>(null) }
    var lastFrameWasWeb by remember { mutableStateOf(false) }
    LaunchedEffect(live, webLive, ui.pip.mode) {
        live?.let {
            lastFrame = it
            if (webLive) lastFrameWasWeb = true
            else if (ui.pip.mode != PipMode.Done) lastFrameWasWeb = false
        }
    }
    val frame = live ?: lastFrame.takeIf { ui.pip.visible && ui.pip.mode == PipMode.Done }
    val webContent = if (ui.pip.mode == PipMode.Done) lastFrameWasWeb else webLive
    // When the session the foreground took over has no task running itself, the mini window follows the work it dispatched: among those working or needing you that have a picture, the one needing you first, then the most recently active;
    // makes the service show it, the picture switches along. Enlarge and close are remembered in the page, separately per job; when more than one is in progress the mini window says which one
    val screenTasks by screens.collectAsState()
    val deskPip = if (ui.pip.visible) null else ui.deskTasks
        .filter { (it.state == DeskTaskPhase.Running || it.state == DeskTaskPhase.NeedsYou) && it.taskId in screenTasks }
        .sortedWith(compareBy<DeskTaskView> { if (it.state == DeskTaskPhase.NeedsYou) 0 else 1 }.thenByDescending { it.updatedAt })
        .firstOrNull()
    LaunchedEffect(deskPip?.taskId) { deskPip?.let { vm.showDeskScreen(it.taskId) } }
    var deskPipExpanded by remember(ui.conversationId) { mutableStateOf<String?>(null) }
    var deskPipClosed by remember(ui.conversationId) { mutableStateOf(emptySet<String>()) }
    val pip = deskPip?.let {
        PipUi(
            visible = true, mode = if (it.state == DeskTaskPhase.NeedsYou) PipMode.NeedsYou else PipMode.Running,
            expanded = deskPipExpanded == it.taskId && it.taskId !in deskPipClosed, closed = it.taskId in deskPipClosed,
        )
    } ?: ui.pip
    val pipLabel = deskPip?.title?.takeIf { trayOrder(ui.deskTasks).size > 1 }
    // Android state saving for registered text; normally the full conversation draft is managed by the in-process ViewModel.
    rememberSaveable(vm, saver = androidx.compose.runtime.saveable.listSaver(
        save = { model: ChatViewModel -> model.saveDraftTexts() },
        restore = { saved -> vm.also { it.restoreDraftTexts(saved) } },
    )) { vm }
    val input = ui.input
    // A recommended task can be filled straight into an empty input box; when there is content already it asks first, so a mis-tap cannot replace the draft.
    var pendingExample by rememberSaveable(ui.conversationId) { mutableStateOf<String?>(null) }
    var showUsage by rememberSaveable(ui.conversationId) { mutableStateOf(false) }
    var showRecords by rememberSaveable(ui.conversationId) { mutableStateOf(false) }
    var showTasks by rememberSaveable(ui.conversationId) { mutableStateOf(false) }
    var showChecklists by remember(ui.conversationId) { mutableStateOf(false) }
    var checklistIncoming by remember(ui.conversationId) { mutableStateOf<ChecklistSource?>(null) }
    var pendingChecklistDraft by remember(ui.conversationId) { mutableStateOf<String?>(null) }
    var showWorkflows by rememberSaveable { mutableStateOf(false) }
    // When the panel is open, choosing a photo promotes the home draft into a conversation (id goes from null to a new value), so it is not tied to the conversation id; when switching conversation the user closes it first anyway
    var showPlus by rememberSaveable { mutableStateOf(false) }
    var showMainModel by rememberSaveable(ui.conversationId) { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var saveTaskPrompt by remember(ui.conversationId) { mutableStateOf<String?>(null) }
    var fillTaskPrompt by rememberSaveable(ui.conversationId) { mutableStateOf<String?>(null) }
    var fillTaskTitle by rememberSaveable(ui.conversationId) { mutableStateOf("") }
    val fillDraft: (String) -> Unit = { prompt ->
        if (vm.ui.value.input.isEmpty()) vm.input(prompt) else pendingExample = prompt
    }
    val pickTask: (RecommendedTask) -> Unit = { task ->
        if (task.fillIn && TaskTemplate.fields(task.prompt).isNotEmpty()) {
            fillTaskTitle = task.title
            fillTaskPrompt = task.prompt
        } else fillDraft(task.prompt)
    }
    // A promo card tap sends directly; when the input box already has a draft, attachment or quote, or it cannot be sent right now (model not configured yet, learning...), it falls back to filling the input box
    val sendTask: (RecommendedTask) -> Unit = { task ->
        val now = vm.ui.value
        val clean = now.input.isEmpty() && now.attachments.isEmpty() && now.quote == null
        if (!clean || !vm.send(task.prompt, check)) pickTask(task)
    }
    var retryFailures by remember { mutableStateOf<Pair<String, String>?>(null) }
    var voiceHolding by remember { mutableStateOf(false) }
    var editRequest by remember { mutableIntStateOf(0) }
    var composerHeight by rememberSaveable { mutableIntStateOf(0) }
    var topHeight by rememberSaveable { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // When jumping in from search or the file library, briefly highlight the target row; a new jump carries a new serial, so the timer restarts.
    var jumpHighlight by remember { mutableStateOf<ChatJump?>(null) }
    LaunchedEffect(jumpHighlight) {
        val active = jumpHighlight ?: return@LaunchedEffect
        delay(JUMP_HIGHLIGHT_MS)
        if (jumpHighlight == active) jumpHighlight = null
    }

    var cardFlash by remember { mutableStateOf<CardFlash?>(null) }
    LaunchedEffect(cardFlash) {
        val active = cardFlash ?: return@LaunchedEffect
        delay(JUMP_HIGHLIGHT_MS)
        if (cardFlash == active) cardFlash = null
    }

    // Keep following only if it was originally following the latest message. This state is saved across pages together with the list position.
    var followingTail by rememberSaveable { mutableStateOf(true) }
    var scrollingToBottom by remember(ui.conversationId) { mutableStateOf(false) }
    var scrollToBottomJob by remember(ui.conversationId) { mutableStateOf<Job?>(null) }
    var previousScrollMarker by rememberSaveable { mutableStateOf<String?>(null) }
    var previousConversation by rememberSaveable { mutableStateOf<String?>(null) }
    val tailThresholdPx = with(density) { 240.dp.roundToPx() }
    LaunchedEffect(listState, tailThresholdPx) {
        var wasScrolling = false
        snapshotFlow { listState.isScrollInProgress to listState.nearTail(tailThresholdPx) }.collect { (scrolling, nearTail) ->
            if (!scrollingToBottom && (scrolling || wasScrolling)) followingTail = nearTail
            wasScrolling = scrolling
        }
    }

    // When returning to chat the same content is not scrolled again; new progress scrolls only when following the end.
    // The target row is computed directly from the current UI state: layoutInfo is still the previous frame measurement, reading it right after sending would scroll to the old end.
    val last = ui.exchanges.lastOrNull()
    val setupRow = phoneSetupRow(phoneSetupNeed, ui.conversationId, ui.exchanges)
    // The few items dispatched by the foreground that are waiting for you now: one question card each at the end of the conversation
    val needs = ui.deskTasks.filter { it.need != null }.map { it.taskId }
    val rowCount = chatItemCount(ui.exchanges, kept, setupRow, hasBlocked = ui.blocked != null, calls, needs)
    val canScrollForward by remember { derivedStateOf { listState.canScrollForward } }
    val showScrollToBottom = ui.exchanges.isNotEmpty() && !followingTail && canScrollForward
    val scrollMarker = "${ui.conversationId}:${ui.exchanges.size}:${last?.steps?.size}:${last?.steers?.size}:${last?.status?.hashCode()}:${ui.blocked?.hashCode()}" +
        ":${callLog.size}:${callLog.lastOrNull()?.endMs}"
    val jump = pendingJump?.takeIf { it.conversationId == ui.conversationId }
    // Highlight of the target row: computed only while the target is still the current conversation.
    val highlightKey = cardFlash?.takeIf { it.conversationId == ui.conversationId }?.key ?: jumpHighlight
        ?.takeIf { it.conversationId == ui.conversationId }
        ?.let { chatTargetKey(ui.exchanges, it.target) }
    val openDeskTask: (String) -> Unit = { id ->
        val view = ui.deskTasks.firstOrNull { it.taskId == id }
        openDeskRun(id, view?.state ?: DeskTaskPhase.Done)
    }
    // Scrolls to the question card of a task dispatched by the foreground and highlights it briefly; returns false when it is not waiting for you now (no question card)
    val jumpToNeed: (String) -> Boolean = { taskId ->
        val key = needCardKey(taskId)
        val index = chatItemKeys(ui.exchanges, kept, setupRow, hasBlocked = ui.blocked != null, calls, needs).indexOf(key)
        if (index < 0) false
        else {
            scrollToBottomJob?.cancel()
            followingTail = false
            scope.launch { if (reduceMotion) listState.scrollToItem(index) else listState.animateScrollToItem(index) }
            cardFlash = CardFlash(ui.conversationId, key, System.nanoTime())
            true
        }
    }
    LaunchedEffect(scrollMarker, jump) {
        // From search or the file library: first scroll to the target message, do not follow the end meanwhile; if the target is gone fall back to the original logic.
        if (jump != null) {
            val keys = chatItemKeys(ui.exchanges, kept, setupRow, hasBlocked = ui.blocked != null, calls, needs)
            val index = chatTargetKey(ui.exchanges, jump.target)?.let(keys::indexOf) ?: -1
            if (index >= 0) {
                previousScrollMarker = scrollMarker
                previousConversation = ui.conversationId
                scrollToBottomJob?.cancel()
                followingTail = false
                listState.scrollToItem(index)
                jumpHighlight = jump
                vm.consumeJump(jump)
                return@LaunchedEffect
            }
            vm.consumeJump(jump)
        }
        if (previousScrollMarker == scrollMarker) return@LaunchedEffect
        val firstEntry = previousScrollMarker == null
        val changedConversation = previousConversation != ui.conversationId
        previousScrollMarker = scrollMarker
        previousConversation = ui.conversationId
        if (changedConversation) {
            scrollToBottomJob?.cancel()
            followingTail = true
        }
        if (!firstEntry && !changedConversation && !followingTail) return@LaunchedEffect
        if (rowCount > 0) {
            if (firstEntry || changedConversation || reduceMotion) listState.scrollToItem(rowCount - 1)
            else listState.animateScrollToItem(rowCount - 1)
        }
    }
    // Stay at the bottom while streaming text grows; do not pull back when the user scrolls up to look at the process.
    LaunchedEffect(last?.draft?.length) {
        if (last?.draft.isNullOrEmpty() || !followingTail || listState.isScrollInProgress) return@LaunchedEffect
        val layout = listState.layoutInfo
        val end = layout.totalItemsCount - 1
        val draft = layout.visibleItemsInfo.firstOrNull { it.index == end } ?: return@LaunchedEffect
        val tailGap = draft.offset + draft.size - layout.viewportEndOffset
        if (tailGap > with(density) { 240.dp.roundToPx() }) return@LaunchedEffect
        val viewport = layout.viewportEndOffset - layout.viewportStartOffset
        val offset = (draft.size - viewport + with(density) { 12.dp.roundToPx() }).coerceAtLeast(0)
        listState.scrollToItem(end, offset)
    }

    // Input bar gets taller (mostly the keyboard coming up, maybe attachments or multi-line input): when originally following the latest message, the conversation flow is pushed up by the same distance,
    // the last item still sits against the input bar; when the user is scrolling up it does not move. When it gets shorter the list brings itself back at the bottom.
    var lastComposerHeight by remember { mutableIntStateOf(composerHeight) }
    LaunchedEffect(composerHeight) {
        val grown = composerHeight - lastComposerHeight
        lastComposerHeight = composerHeight
        if (grown > 0 && followingTail && !listState.isScrollInProgress) listState.scrollBy(grown.toFloat())
    }

    val context = LocalContext.current

    val c = AiraTheme.colors
    val backdrop = rememberGlassBackdrop()
    /** The message long-pressed; the menu is open (cleared only after the collapse animation finishes). */
    var menu by remember { mutableStateOf<MessageTarget?>(null) }
    var queueActions by remember(ui.conversationId) { mutableStateOf<com.ganguydhrubo.aira.task.QueuedFollowUp?>(null) }
    /** The one where "Select text" was chosen: it switches back to the system long-press selection; cleared when switching conversation. */
    var selecting by remember(ui.conversationId) { mutableStateOf<String?>(null) }
    /** Progress of the menu appearing: 0 is none, 1 is fully out; with animation off it goes straight into place. */
    val lift = remember { Animatable(0f) }
    val adaptive = LocalAdaptiveLayout.current
    val screenDocked = LocalOperationScreenDocked.current
    LaunchedEffect(adaptive) {
        menu = null
        lift.snapTo(0f)
    }
    LaunchedEffect(menu) {
        if (menu != null) {
            if (reduceMotion) lift.snapTo(1f) else lift.animateTo(1f, tween(MENU_IN_MS, easing = AiraMotion.Decelerate))
        }
    }
    LaunchedEffect(ui.pendingSharedDraft, ui.sharedDraft) {
        if (ui.pendingSharedDraft != null || ui.sharedDraft != null) {
            pendingExample = null
            fillTaskPrompt = null
            pendingChecklistDraft = null
            showChecklists = false
            showWorkflows = false
            if (menu != null) {
                lift.snapTo(0f)
                menu = null
            }
        }
    }
    /** Collapse the menu: plays the appear animation backwards, clears it after; [then] runs on the spot. */
    fun closeMenu(then: () -> Unit = {}) {
        then()
        scope.launch {
            if (reduceMotion) lift.snapTo(0f) else lift.animateTo(0f, tween(MENU_OUT_MS, easing = AiraMotion.Decelerate))
            menu = null
        }
    }
    val menuHost = remember(selecting) { MessageMenuHost(selecting) { menu = it } }
    val menuOpen = menu != null
    /** Empty conversation: only the greeting and recommended cards, without the margin of the message list on both sides, the cards align with the input bar themselves. */
    val emptyConversation = ui.exchanges.isEmpty() && ui.blocked == null && calls.isEmpty()
    PageBackground {
        CompositionLocalProvider(LocalMessageMenu provides menuHost) {
            LazyColumn(
                Modifier.fillMaxSize().testTag("chat-list").behindMenu(menuOpen) { lift.value }.voiceDim(voiceHolding, reduceMotion).glassSource(backdrop),
                state = listState,
                contentPadding = with(density) {
                    PaddingValues(
                        start = if (emptyConversation) 0.dp else 16.dp, end = if (emptyConversation) 0.dp else 16.dp,
                        top = topHeight.toDp() + 4.dp, bottom = composerHeight.toDp() + 12.dp,
                    )
                },
            ) {
                if (emptyConversation) {
                    item("empty") {
                        EmptyState(ui.conversationId, Modifier.fillParentMaxHeight(), reduceMotion = reduceMotion, onPick = pickTask, onSend = sendTask)
                    }
                }
                ui.exchanges.forEachIndexed { i, ex ->
                    callMarkRows(calls.before(i), highlightKey, reduceMotion)
                    timeMarkAt(ui.exchanges, i, calls)?.let { at -> item(timeMarkKey(i)) { TimeMarkLine(at, timeMarkKey(i)) } }
                    val backgroundNote = i == ui.exchanges.lastIndex && ui.operatingPhone && !screenDocked
                    exchange(
                        i, ex, ui.conversationId, ui.takeoverStage, vm, reduceMotion, backgroundNote, openRun, kept,
                        highlightKey = highlightKey,
                        joinedAbove = replyJoinsAbove(ui.exchanges, i, calls),
                        joinedBelow = replyJoinsAbove(ui.exchanges, i + 1, calls),
                        recover = { resume ->
                            val label = if (resume) R.string.chat_resume_request else R.string.chat_restart_request
                            vm.send(context.getString(label, ex.goal), check)
                        },
                    )
                    // "Go to settings" hangs after the turn where the phone was found not ready; when it cannot be matched to a specific turn (below) it hangs at the end as before
                    if (setupRow == i) item("ps$i") { PhoneSetupLine(openPhoneSetup) }
                }
                callMarkRows(calls.tail, highlightKey, reduceMotion)
                deskNeedRows(ui.deskTasks, highlightKey, reduceMotion, vm::answerDeskTask, vm::cancelDeskTask, vm)
                if (setupRow == -1) item("phone-setup") { PhoneSetupLine(openPhoneSetup) }
                ui.blocked?.let { problems ->
                    item("blocked") {
                        NeedCard(
                            stringResource(R.string.chat_cannot_start),
                            stringResource(R.string.chat_missing, problems.joinToString(stringResource(R.string.list_sep)) { StatusCopy.banner(it).title }),
                        ) {
                            CardButton(stringResource(R.string.ok_got_it), onClick = vm::dismissBlocked)
                            CardButton(stringResource(R.string.chat_go_settings), primary = true, onClick = { vm.dismissBlocked(); openSettings() })
                        }
                    }
                }
            }
        }

        // Behind the status bar and top bar it fades from the page background to transparent: content scrolling up does not overlap the clock and battery
        val topFade = AiraTheme.colors.bg.let { bg -> remember(bg) { Brush.verticalGradient(0f to bg, 0.4f to bg, 1f to bg.copy(alpha = 0f)) } }
        Column(Modifier.behindMenu(menuOpen) { lift.value }.background(topFade).onSizeChanged { topHeight = it.height }) {
            // Three floating glass blocks: left group (menu, new conversation) / title / right group (call, more), not a whole strip
            Box(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars)) {
                // The title is centred over the whole row, not pushed by the two sides
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    // One glass block each on the left and right, the icons in a group share one background: left menu + new conversation, right call + more
                    GlassSurface(backdrop = backdrop, modifier = Modifier.align(Alignment.CenterStart), shape = TopBarShape) {
                        Row(Modifier.padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            // Other conversations still have tasks running (with parallel): a small dot at the top right of the menu; the sidebar "In progress" lets you switch to them
                            if (!adaptive.hasNavigation || screenDocked) {
                                TopBarIcon(AiraIcons.Menu, stringResource(R.string.chat_menu), "chat-menu", badge = others.isNotEmpty(), onClick = onOpenDrawer)
                            }
                            TopBarIcon(AiraIcons.New, stringResource(R.string.chat_new), "chat-new", enabled = vm.canSwitch()) { vm.newConversation() }
                        }
                    }
                    GlassSurface(backdrop = backdrop, modifier = Modifier.align(Alignment.Center), shape = TopBarShape) {
                        Row(Modifier.clip(TopBarShape).clickable(role = Role.Button, onClickLabel = stringResource(R.string.chat_usage_title)) { showUsage = true }
                            .testTag("chat-usage-title").height(AiraSize.IconButton + 4.dp).padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(ChatCopy.APP_TITLE, style = AiraType.Title.copy(fontWeight = WordmarkWeight), color = c.ink, maxLines = 1)
                        }
                    }
                    GlassSurface(backdrop = backdrop, modifier = Modifier.align(Alignment.CenterEnd), shape = TopBarShape) {
                        Row(Modifier.padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            // Voice call concerns the whole conversation, the entry goes in the top bar, not squeezed into the input box
                            if (onVoiceCall != null) {
                                TopBarIcon(AiraIcons.Handset, stringResource(R.string.voicecall_menu), "chat-call", onClick = onVoiceCall)
                            }
                            ChatMoreMenu(
                                backdrop, canSwitch = vm.canSwitch(),
                                onNew = { vm.newConversation() },
                                onRecords = { showRecords = true },
                                onTasks = { showTasks = true },
                                onCallSettings = openCallSettings,
                                bare = true,
                            )
                        }
                    }
                }
                if (currentProject != null) {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 4.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        GlassSurface(backdrop = backdrop, modifier = Modifier.testTag("chat-project-pill")) {
                            Row(
                                Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(AiraIcons.Folder, stringResource(R.string.chat_project_shared), Modifier.size(12.dp), tint = c.ink2)
                                Text(currentProject.name, style = AiraType.Hint, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }

        Composer(
            Modifier.align(Alignment.BottomCenter).behindMenu(menuOpen) { lift.value }.onSizeChanged { composerHeight = it.height },
            backdrop = backdrop,
            text = input,
            draftKey = ui.conversationId,
            onText = vm::input,
            mode = ui.composer,
            hasHistory = ui.exchanges.isNotEmpty(),
            onSend = { vm.send(input, check) },
            onStop = vm::stopAll,
            working = ui.deskTasks.any { it.inProgress } || ui.exchanges.any { it.deskReply != null && it.status == ExchangeStatus.Working },
            queued = ui.queued,
            onQueueActions = { queueActions = it },
            onCancelQueued = { id ->
                if (!vm.cancelQueued(id)) Toast.makeText(context, context.getString(R.string.follow_up_already_started), Toast.LENGTH_SHORT).show()
            },
            onEditQueued = { id -> vm.editQueued(id)?.let { editRequest++ } },
            onStartQueued = vm::startQueued,
            onPlus = if (ui.attachEnabled) ({
                focusManager.clearFocus()
                keyboardController?.hide()
                showPlus = true
            }) else null,
            // With the foreground attached attachments can be added any time; without it attachments go with a task started directly, and a session running a task itself cannot add (see [ChatSession.canAttach])
            attachBlocked = ui.attachEnabled && !ui.importing && vm.deskFor(ui.conversationId) == null && ui.composer != ComposerMode.Idle,
            attachments = ui.attachments,
            importing = ui.importing,
            rejected = ui.rejectedAttachments,
            overLimit = ui.overLimit,
            reduceMotion = reduceMotion,
            onRemove = vm::removeAttachment,
            onDismissRejected = vm::dismissRejected,
            quote = ui.quote,
            onRemoveQuote = vm::clearQuote,
            mainModel = ui.mainModel,
            onMainModel = { showMainModel = true },
            voice = voice,
            // Spoken text is appended after the existing text; while a task runs it first queues as an extra message
            onVoiceText = { vm.input(HoldToTalk.join(vm.ui.value.input, it)) },
            // Release in the "Listening" card: appends to existing text and sends directly; if it cannot be sent (e.g. attachments still importing) it stays in the input box
            onVoiceSend = {
                val text = HoldToTalk.join(vm.ui.value.input, it)
                vm.input(text)
                vm.send(text, check)
            },
            onPickSpeech = openSpeechModel,
            onOpenVoicePacks = openVoicePacks,
            steerTarget = null,
            onVoiceHolding = { voiceHolding = it },
            editRequest = editRequest,
            deskTasks = ui.deskTasks,
            onStopTask = vm::cancelDeskTask,
            onTaskDetail = openDeskTask,
        )

        val pipOccupiesCorner = !screenDocked && pip.visible && pip.mode != PipMode.Done
        val composerBottomDp = with(density) { composerHeight.toDp() }
        ScrollToBottomButton(
            visible = showScrollToBottom,
            onClick = {
                if (rowCount <= 0) return@ScrollToBottomButton
                scrollToBottomJob?.cancel()
                followingTail = true
                scrollToBottomJob = scope.launch {
                    scrollingToBottom = true
                    try {
                        scrollListToBottom(listState, density, reduceMotion)
                        followingTail = listState.nearTail(tailThresholdPx)
                    } finally {
                        scrollingToBottom = false
                    }
                }
            },
            modifier = Modifier
                .align(if (pipOccupiesCorner) Alignment.BottomCenter else Alignment.BottomEnd)
                .behindMenu(menuOpen) { lift.value }
                .voiceDim(voiceHolding, reduceMotion)
                .padding(
                    end = if (pipOccupiesCorner) 0.dp else 16.dp,
                    bottom = composerBottomDp + 8.dp,
                ),
            backdrop = backdrop,
            reduceMotion = reduceMotion,
        )

        if (showMainModel) {
            MainModelSheet(
                ui = ui.mainModel,
                onPick = vm::chooseMainModel,
                onMore = openSettings,
                onDismiss = { showMainModel = false },
            )
        }
        if (showPlus) {
            ChatPlusSheet(
                selected = ui.attachments,
                onDismiss = { showPlus = false },
                onPicked = { uris ->
                    vm.attach(uris, ui.conversationId)
                    showPlus = false
                },
                onToggle = vm::toggleAttachment,
                onFull = { Toast.makeText(context, AttachCopy.FULL, Toast.LENGTH_SHORT).show() },
                onDeviceFiles = if (FeatureFlags.get(context).deviceFiles()) ({
                    showPlus = false
                    deviceBrowserConversation = vm.libraryTargetConversation()
                }) else null,
                onPaste = {
                    val pasted = readClipboardText(context)
                    if (pasted.isNullOrBlank()) {
                        Toast.makeText(context, context.getString(R.string.plus_clipboard_empty), Toast.LENGTH_SHORT).show()
                    } else {
                        showPlus = false
                        val now = vm.ui.value.input
                        vm.input(if (now.isEmpty()) pasted else now.trimEnd() + "\n" + pasted)
                        editRequest++
                    }
                },
                onTeach = if (ui.composer == ComposerMode.Idle) ({
                    showPlus = false
                    onOpenTeach(vm.ui.value.input.trim())
                }) else null,
                onChecklists = { showPlus = false; showChecklists = true },
                onWorkflows = { showPlus = false; showWorkflows = true },
                tasks = recommendedTasks,
                onPickTask = { showPlus = false; pickTask(it) },
                onPickSkill = { skill ->
                    showPlus = false
                    val prefix = context.getString(R.string.plus_skill_directive, skill.display)
                    vm.input(prefix + vm.ui.value.input)
                    editRequest++
                },
            )
        }

        // "Current model" in the panel follows the choice saved for this conversation in the main model entry, consistent with the next task of this conversation
        if (showUsage) ConversationUsageSheet(ui.conversationId, onDismiss = { showUsage = false }, onOpenUsage = openUsage,
            mainOverride = ui.mainModel.override)
    if (showRecords) {
        CallRecordsSheet(
            callLog, current = callLog.lastOrNull { it.endMs == null }?.id.orEmpty(),
            onPick = { call -> showRecords = false; ui.conversationId?.let { vm.openConversationAt(it, ChatTarget.Call(call)) } },
            onDismiss = { showRecords = false },
        )
    }
    if (showTasks) {
        val items = remember(ui.exchanges, ui.deskTasks) { deskTaskItems(ui.exchanges, ui.deskTasks) }
        val titles by produceState(emptyMap<String, String>(), items) { value = vm.deskTaskTitles(items.map { it.taskId }) }
        DeskTasksSheet(items, titles, onPick = { showTasks = false; openDeskTask(it.taskId) }, onDismiss = { showTasks = false })
    }

        if (!screenDocked) AgentPip(
            pip = pip,
            frame = frame,
            webContent = webContent,
            pipInput = pipInputLive,
            soundOn = pipSoundOn.collectAsState().value,
            operateEnabled = pipOperateEnabled,
            reduceMotion = reduceMotion,
            topInset = topHeight.toFloat(),
            bottomInset = composerHeight.toFloat(),
            onExpand = { if (deskPip != null) deskPipExpanded = deskPip.taskId else vm.expandPip() },
            onCollapse = { if (deskPip != null) deskPipExpanded = null else vm.collapsePip() },
        // Close the mini view: until this task ends only the small button at the bottom right remains; a hint says where else to look
            onClose = {
                if (deskPip != null) {
                    deskPipClosed = deskPipClosed + deskPip.taskId
                    deskPipExpanded = null
                } else vm.closePip()
                Toast.makeText(context, context.getString(R.string.pip_closed_hint), Toast.LENGTH_SHORT).show()
            },
            onReopen = { if (deskPip != null) deskPipClosed = deskPipClosed - deskPip.taskId else vm.reopenPip() },
            onToggleSound = { if (deskPip != null) vm.togglePipSoundIn(deskPip.taskId) else vm.togglePipSound() },
        // Tapping the mini window when you are needed: collapses and scrolls to the card that needs you. What Aira is doing scrolls to its question card (if none, opens its process record).
        // The card of its own task is in the last question and answer, after which there can only be file cards and the go-to-settings line
            onAttention = {
                if (deskPip != null) {
                    deskPipExpanded = null
                    if (!jumpToNeed(deskPip.taskId)) openDeskTask(deskPip.taskId)
                } else {
                    vm.attendPip()
                    val count = listState.layoutInfo.totalItemsCount
                    val after = (if (last?.files?.isNotEmpty() == true) 1 else 0) + (if (setupRow == ui.exchanges.lastIndex || setupRow == -1) 1 else 0)
                    val card = count - 1 - after
                    if (card >= 0) scope.launch { if (reduceMotion) listState.scrollToItem(card) else listState.animateScrollToItem(card) }
                }
            },
            label = pipLabel,
        )

        queueActions?.let { item ->
            ActionSheet(
                ChatCopy.plainTitle(item.text),
                buildList {
                    if (editableSteer(item.text)) add(SheetAction(stringResource(R.string.follow_up_edit)) {
                        vm.editQueued(item.id)?.let { editRequest++ }
                    })
                    add(SheetAction(stringResource(R.string.follow_up_cancel), destructive = true) {
                        if (!vm.cancelQueued(item.id)) Toast.makeText(context, context.getString(R.string.follow_up_already_started), Toast.LENGTH_SHORT).show()
                    })
                },
                onDismiss = { queueActions = null },
            )
        }

        // Menu for long-pressed message sits on top: copies plain text; quote goes above the input box; select text switches that one back to system long-press selection;
        // a turn already answered can also branch from here
        menu?.let { m ->
            val pending = withdrawableSteer(ui.exchanges, m.key)
            val canEdit = input.isBlank() && ui.quote == null && ui.attachments.isEmpty() && !ui.importing
            val branchTurn = vm.branchTurn(m.key)
            val retryTurn = vm.retryTurn(m.key)
            MessageMenu(
                m, progress = { lift.value },
                onSaveTask = if (recommendationStore != null && m.from == QuoteMessage.From.You && m.text.isNotBlank()) ({
                    closeMenu { saveTaskPrompt = m.text }
                }) else null,
                onSaveChecklist = if (checklistStore != null && m.from == QuoteMessage.From.Aira && m.text.isNotBlank() && ui.conversationId != null) ({
                    closeMenu {
                        checklistIncoming = ChecklistSource(ui.conversationId!!, m.key, m.text)
                        showChecklists = true
                    }
                }) else null,
                onCopy = { closeMenu { copyMessage(context, m.text) } },
                onQuote = { closeMenu { vm.quote(m.from, m.text) } },
                onSelect = {
                    closeMenu {
                        selecting = m.key
                        Toast.makeText(context, context.getString(R.string.chat_select_hint), Toast.LENGTH_SHORT).show()
                    }
                },
                onDismiss = { closeMenu() },
                onBranch = branchTurn?.let { turn -> {
                    closeMenu {
                        scope.launch {
                            val id = vm.branchFrom(turn)
                            val copy = vm.branchCopy.value
                            val message = when {
                                id == null -> R.string.chat_branch_failed
                                copy?.truncated == true -> R.string.chat_branch_attachments_skipped
                                else -> R.string.chat_branch_done
                            }
                            Toast.makeText(context, context.getString(message), Toast.LENGTH_SHORT).show()
                            vm.clearBranchCopy()
                        }
                    }
                } },
                onBranchRetry = retryTurn?.let { turn -> {
                    closeMenu {
                        scope.launch {
                            val result = vm.branchBefore(turn)
                            val message = when {
                                result == null -> R.string.chat_branch_failed
                                result.needsReattach -> R.string.chat_branch_attachments_readd
                                vm.branchCopy.value?.truncated == true -> R.string.chat_branch_attachments_skipped
                                else -> R.string.chat_branch_done
                            }
                            if (result != null && result.failures.isNotEmpty() && vm.ui.value.conversationId == result.conversationId) {
                                val details = result.failures.joinToString("\n") { failure ->
                                    val reason = when (failure.status) {
                                        com.ganguydhrubo.aira.chat.RetryAttachmentStatus.MISSING -> R.string.chat_retry_missing
                                        com.ganguydhrubo.aira.chat.RetryAttachmentStatus.OVER_LIMIT -> R.string.chat_retry_limit
                                        else -> R.string.chat_retry_failed
                                    }
                                    context.getString(reason, failure.path.substringAfterLast('/'))
                                }
                                val screenHint = if (result.screenNeedsReattach) "\n" + context.getString(R.string.chat_branch_attachments_readd) else ""
                                retryFailures = result.conversationId to (details + screenHint)
                            } else if (result == null || vm.ui.value.conversationId == result.conversationId) {
                                Toast.makeText(context, context.getString(message), Toast.LENGTH_SHORT).show()
                            }
                            vm.clearBranchCopy()
                        }
                    }
                } },
                onEdit = if (pending != null && canEdit && editableSteer(pending.text)) ({ closeMenu {
                    vm.editSteer(pending.id)?.let { editRequest++ }
                } }) else null,
                onWithdraw = pending?.let { n -> ({ closeMenu { vm.withdrawSteer(n.id) } }) },
            )
        }
    }

    retryFailures?.takeIf { it.first == ui.conversationId }?.let { (_, details) ->
        AiraDialog(
            onDismissRequest = { retryFailures = null },
            title = { Text(stringResource(R.string.chat_branch_attachments_skipped)) },
            text = { Text(details) },
            confirmButton = { TextButton({ retryFailures = null }) { Text(stringResource(R.string.ok_got_it)) } },
        )
    }

    if (showChecklists && checklistStore != null) androidx.compose.ui.window.Dialog(
        onDismissRequest = { showChecklists = false; checklistIncoming = null },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
            SavedChecklistsScreen(checklistStore, incoming = checklistIncoming,
                onBack = { showChecklists = false; checklistIncoming = null },
                onUseDraft = { text ->
                    showChecklists = false; checklistIncoming = null
                    if (vm.ui.value.input.isEmpty()) vm.input(text) else pendingChecklistDraft = text
                })
        }
    }
    pendingChecklistDraft?.let { text ->
        AiraDialog(
            onDismissRequest = { pendingChecklistDraft = null },
            title = { Text(stringResource(R.string.chat_example_replace_title)) },
            text = { Text(stringResource(R.string.share_draft_replace_body)) },
            confirmButton = { TextButton({ vm.input(text); pendingChecklistDraft = null }, Modifier.testTag("checklist-replace-draft")) {
                Text(stringResource(R.string.chat_example_replace_action))
            } },
            dismissButton = { TextButton({ pendingChecklistDraft = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (showWorkflows && workflowRuntime != null) androidx.compose.ui.window.Dialog(
        onDismissRequest = { showWorkflows = false },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
            WorkflowsScreen(workflowRuntime, onBack = { showWorkflows = false },
                onOpenConversation = { id -> showWorkflows = false; vm.openWorkflowConversation(id) },
                onUseResult = { text ->
                    showWorkflows = false
                    if (vm.ui.value.input.isEmpty()) vm.input(text) else pendingExample = text
                })
        }
    }
    saveTaskPrompt?.let { prompt ->
        recommendationStore?.let { store ->
            RecommendedTaskDialog(store, initial = null, onDismiss = { saveTaskPrompt = null }, seedPrompt = prompt)
        }
    }

    fillTaskPrompt?.let { prompt ->
        TaskFillDialog(fillTaskTitle, prompt, onDismiss = { fillTaskPrompt = null }, onFill = { filled ->
            fillTaskPrompt = null
            fillDraft(filled)
        })
    }

    pendingExample?.let { example ->
        AiraDialog(
            onDismissRequest = { pendingExample = null },
            title = { Text(stringResource(R.string.chat_example_replace_title)) },
            text = { Text(stringResource(R.string.chat_example_replace_body)) },
            confirmButton = {
                TextButton(
                    onClick = { vm.input(example); pendingExample = null },
                    Modifier.testTag("confirm-replace-draft"),
                ) { Text(stringResource(R.string.chat_example_replace_action)) }
            },
            dismissButton = { TextButton({ pendingExample = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (ui.pendingSharedDraft != null) {
        AiraDialog(
            onDismissRequest = vm::cancelPendingSharedDraft,
            title = { Text(stringResource(R.string.chat_example_replace_title)) },
            text = { Text(stringResource(R.string.share_draft_replace_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (!vm.confirmPendingSharedDraft()) {
                            Toast.makeText(context, R.string.share_draft_failed, Toast.LENGTH_SHORT).show()
                        }
                    },
                    Modifier.testTag("confirm-replace-shared-draft"),
                ) { Text(stringResource(R.string.chat_example_replace_action)) }
            },
            dismissButton = {
                TextButton(
                    onClick = vm::cancelPendingSharedDraft,
                    Modifier.testTag("cancel-replace-shared-draft"),
                ) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/** The last item may be a very long reply; seeing only its start does not mean the user is looking at the end. */
private fun LazyListState.nearTail(thresholdPx: Int): Boolean {
    val layout = layoutInfo
    val end = layout.totalItemsCount - 1
    val tail = layout.visibleItemsInfo.firstOrNull { it.index == end } ?: return false
    return tail.offset + tail.size - layout.viewportEndOffset <= thresholdPx
}

// ---------- Empty conversation ----------

/** Brief highlight after jumping to a task card: which conversation, which row; [at] makes repeated taps on the same card restart the timer. */
private data class CardFlash(val conversationId: String?, val key: String, val at: Long)

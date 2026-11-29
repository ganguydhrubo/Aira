package com.ganguydhrubo.aira.capsule

import android.animation.ValueAnimator
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewConfiguration
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import android.graphics.Rect
import com.ganguydhrubo.aira.record.RunStore
import com.ganguydhrubo.aira.cap.web.KeptPage
import com.ganguydhrubo.aira.core.cap.web.KeptPageClose
import com.ganguydhrubo.aira.chat.ConversationStore
import kotlinx.coroutines.withContext
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.cap.phone.a11y.OverlayDrag
import com.ganguydhrubo.aira.cap.phone.a11y.OverlayHold
import com.ganguydhrubo.aira.cap.phone.a11y.OverlayPlacement
import com.ganguydhrubo.aira.cap.phone.a11y.OverlayWindow
import com.ganguydhrubo.aira.cap.phone.a11y.ScreenAccessibility
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.assembly.knownTools
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.task.DeviceStateWatcher
import com.ganguydhrubo.aira.task.TaskCenterState
import com.ganguydhrubo.aira.task.TaskRun
import com.ganguydhrubo.aira.task.TaskService
import com.ganguydhrubo.aira.task.TaskService.Companion.isActive
import com.ganguydhrubo.aira.takeover.TakeoverQueue
import com.ganguydhrubo.aira.chat.ui.FollowUpMode
import com.ganguydhrubo.aira.chat.ui.ChatViewModel
import com.ganguydhrubo.aira.chat.ui.Exchange
import com.ganguydhrubo.aira.chat.ui.ExchangeStatus
import com.ganguydhrubo.aira.ui.ToolLabels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * Wiring of the floating capsule: hands the task states ([TaskCenterState.runs] and each [TaskRun] state, takeover stage, activity), the switch,
 * whether the Aira UI is in the foreground ([AppForeground]), whether the screen is on ([DeviceStateWatcher]) and whether the accessibility service is up to [CapsuleModel],
 * and by its result adds, moves or removes the overlay windows through [com.ganguydhrubo.aira.cap.phone.a11y.OverlayHost].
 * Tapping a dot or the capsule expands the card ([CapsuleCards] decides the content, saying only one thing); tapping outside the card, the collapse button or back returns it to a dot (seen ones do not expand again, the model remembers); buttons on the card and capsule all map to existing actions of the task service.
 * The dot and the card each live in their own window, each staying in its own place (see [window]): when expanded the dot window is explicitly hidden, and the card scales and fades in from the dot direction in its own window,
 * and on collapse shrinks back and the dot pops up again at the edge ([OverlayMotion]: only layers move, no window moves, and the window size is not changed every frame).
 * Double-tapping a dot or the capsule (see [DoubleTap]: a single tap waits for the double-tap time limit to pass before expanding, and the two taps must come from the same source and land close together) captures the user current screen into the input box preview of that card,
 * without sending it directly; only after the user looks at the preview and presses send does it take the same path as sending a message in the card. The screenshot button left of the card input box also attaches above the input box, and a sentence can be added before sending.
 * While capturing, the overlay hides first and comes back after, and the dot flashes once.
 * The overlay can receive the keyboard only when the input box at the bottom of the card is opened, and it is given back at once on send, collapse, tapping outside or back; when the keyboard is up the capsule and card move above it.
 * Press and hold a dot or the capsule to talk (see [CapsuleTalk], [CapsuleVoicePanel]): while held the whole screen dims, a panel floats beside the capsule with two drop targets "Cancel" and "Edit",
 * on release it goes straight to the card a tap would expand (the same target lookup as double-tap sending the screen); dragging to "Edit" opens the card with the text in the input box, dragging to "Cancel" discards;
 * when sent, not heard or unavailable the capsule flashes a line ([note]). The panel is in another window below the dot window and does not take touches.
 * Only while the card is expanded does it receive that item picture (at most [PREVIEW_FPS] frames per second, none pushed when unchanged). Normally a single icon, and when there is something to say it expands into a capsule (decided by the model);
 * it can be dragged, and on release docks to the nearest left or right edge; the resting position is stored by edge and height fraction in [FeatureFlags], and after rotation it is placed again by fraction.
 * With edge auto-hide on ([CapsuleEdge]) it shrinks to an edge half-circle: the window **stays the size of one dot**, and the whole thing is just moved off screen leaving only [SLIVER_DP],
 * and on a state change only the window moves, its size is not changed (the system does not run a window scale transition). Collapse first plays the collapse motion ([CapsuleOverlays]), and tapping the half-circle expands as usual,
 * only **dragging out of the half-circle** lands at once and follows the hand from the first frame.
 * The card is centred horizontally (a chat card has a fixed height, a task card follows its content height, at most the same); dragging the title bar moves it up and down, the top fraction is stored separately, and on switching cards the top stays put;
 * the exchange in a chat card is read from [ConversationStore] (the same copy as the conversation page),
 * and apps operated are read from the run record of that turn ([RunStore]).
 * When the overlay cannot be drawn (the service just disconnected, the system disallows it) no retry is made on this service instance, the capsule does not appear, and notifications continue as before. All on the main thread.
 */
class CapsuleController(
    internal val context: Context,
    internal val tasks: TaskCenterState,
    internal val foreground: AppForeground,
    /** The takeover queue shared by several tasks: the card and that bar read the order from here. */
    internal val takeoverQueue: TakeoverQueue,
) {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val model = CapsuleModel(::reasonLabel)
    internal val flags = FeatureFlags.get(context)
    /** The page left running in the background after a task ended (with no task the capsule talks about it, and the card can show its picture and close it). */
    internal val keeper get() = (context.applicationContext as AiraApp).pageKeeper
    internal val toolLabels by lazy { ToolLabels(knownTools()) }
    internal val appLabels = HashMap<String, String>()
    /** How each task exchange looks now, derived the same way as on the conversation page (steps, what you need to do, result). */
    internal val exchanges = HashMap<String, Exchange>()

    internal var view by mutableStateOf<CapsuleView.Shown?>(null)
    internal var card by mutableStateOf<CardView?>(null)
    /** The in-process queue; the card shows items explicitly queued by its own conversation count. */
    internal var followUps by mutableStateOf<List<com.ganguydhrubo.aira.task.QueuedFollowUp>>(emptyList())
    internal var preview by mutableStateOf<Bitmap?>(null)
    internal var zoomed by mutableStateOf(false)
    internal var dock by mutableStateOf(flags.capsuleDock())
    internal var edgeHidden by mutableStateOf(false)
    internal var inputUi by mutableStateOf(CardInputUi())
    /** Plus one each time a screen is captured: the dot flashes once. */
    internal var flash by mutableIntStateOf(0)
    internal val taps = DoubleTap(
        ViewConfiguration.getDoubleTapTimeout().toLong(),
        ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
    )
    internal data class Touch(val at: Long, val x: Float, val y: Float, val source: Int)
    /** The most recent ACTION_DOWN on the capsule window; Compose onClick carries no touch info, so it is supplied here. */
    internal var capsuleTouch: Touch? = null
    internal var tapJob: Job? = null

    /** Any interaction that is not an ordinary second tap interrupts the pending tap from here, to avoid forming a double tap across operations. */
    internal fun resetTaps() {
        tapJob?.cancel()
        taps.reset()
        capsuleTouch = null
    }

    /** Capturing the screen (overlay hidden): taps and further captures during this do not count. */
    internal var capturing = false
    /** The conversation the user just spoke in from the card: when expanded it follows that task so the answer can be seen. */
    internal var follow: String? = null
    /** The most recent conversation an idle card continues (read once when the idle icon is tapped). */
    internal var idle: CardView.Chat? = null
    /** The power button in the card title bar was tapped: the card switches to an "Exit completely" confirmation, without exiting at once. */
    internal var quitConfirm by mutableStateOf(false)

    /** Press-to-talk; [talkIdle] is the most recent conversation read when talking starts on the idle icon (what is said is sent to it). */
    internal val talk = CapsuleTalk(context, { (context.applicationContext as AiraApp).voice }, scope, ::spoken)
    internal var talkIdle: Deferred<CardView.Chat>? = null
    /** A line flashed temporarily on the capsule (sent, not heard, unavailable); it disappears by itself when time is up. */
    internal var note by mutableStateOf<CapsuleNote?>(null)
    internal var noteJob: Job? = null
    internal var noteCount = 0

    /**
     * The exchange of the chat card: all turns recorded by conversation [threadOf] ([past], read in the background from [ConversationStore], the same copy as the conversation page; null if not read yet),
     * the last [shownTurns] turns, joined with tasks not yet recorded; [thread] is what is given to the UI now. [threadMark] is which tasks were in this conversation at the last read and whether they ended,
     * and when it changes (a task ended, was removed, and that turn is only now recorded in the conversation) it is read again. [placesOf] keeps by run record id the apps and websites that turn operated.
     */
    internal var thread by mutableStateOf<ChatThread?>(null)
    internal var threadOf: String? = null
    internal var past: List<PastTurn>? = null
    /** The title set for this conversation (when there is none the card uses the first sentence). */
    internal var pastTitle: String? = null
    internal var shownTurns = CapsuleThreads.PAGE
    internal var threadMark: Any? = null
    internal var threadJob: Job? = null
    internal val placesOf = HashMap<String, List<String>>()
    internal val runStore by lazy { RunStore(context) }

    /** The tallest visible height of the card (pixels, set by screen and keyboard); 0 means not yet placed. [cardFraction] is the top fraction of the card, stored in [FeatureFlags]. */
    internal var cardHeight by mutableIntStateOf(0)
    internal var cardFraction = flags.capsuleCardFraction()
    /** Position of the card title bar in the window: only holding it can drag the card. */
    internal var cardHandle: Rect? = null
    /** Top of the keyboard on the user screen; null when not shown. The capsule and card both stay clear of it. */
    internal var imeTop: Int? = null
    /**
     * The top used to place the card during this keyboard-up stretch: follows at once when the keyboard grows taller, and when it shrinks ignores one-row heights such as a candidate row or toolbar
     * (see [CapsuleDocking.tallestImeTop]). When an IME shows an extra candidate row while typing, the card does not keep growing and shrinking and shifting up and down.
     * Cleared when the keyboard closes and recorded afresh the next time it appears.
     */
    internal var cardImeTop: Int? = null
    internal var imeJob: Job? = null

    /** The capsule opacity now (it fades after a few seconds untouched); [lastActive] is the moment of the last touch or state change. */
    internal var alpha by mutableStateOf(1f)
    internal var lastActive = 0L
    internal var look: CapsuleLook? = null
    internal var lastLook: CapsuleLook? = null
    internal var fadeJob: Job? = null

    /** The card is expanded; [closing] means it is shrinking back toward the capsule (it really closes when the motion ends). */
    internal var expanded = false
    internal var closing by mutableStateOf(false)
    /** The card has really started to appear: only now does the dot make way (the card is laid out, and before it appears the dot stays in place so the spot is not empty); when the card starts to shrink back the dot returns. */
    internal var cardOut by mutableStateOf(false)
    /** Center of the dot before expanding (screen y) and the top of the card window: the card grows out from the dot direction and shrinks back to it. */
    internal var anchorY = 0
    internal var cardTop by mutableIntStateOf(0)
    internal var previewKey: String? = null
    internal var previewJob: Job? = null

    /** Height fraction of the "Your turn" bar (remembered only in this run). */
    internal var barFraction = 0f
    internal var dragging = false
    /** This time it was dragged out of the edge half-circle: the dot lands at once (see [CapsuleOverlay]) with no expand motion, following the hand from the first frame. */
    internal var revealInstant by mutableStateOf(false)
    /** Playing the tuck-away motion: this dot is shrinking and fading toward the edge, and only when done ([finishTuck]) is it replaced by the edge half-circle. */
    internal var tucking by mutableStateOf(false)
    /** The tuck-away motion finished and the window has moved off screen; wait for the next frame before swapping to the half-circle (this frame shows nothing on screen, so no flicker). */
    internal var tuckPending by mutableStateOf(false)
    internal var tuckJob: Job? = null
    internal var dragStartX = 0
    internal var dragStartY = 0
    internal var placedY = 0
    /** The top of the card window. */
    internal var cardY = 0
    internal var snap: ValueAnimator? = null

    /**
     * Two overlay windows, each staying in its own place, and neither moves on expand or collapse: [window] holds the dot, the capsule and the bar, resting at the edge; [cardWindow] holds the card,
     * centred horizontally (explicitly set invisible when collapsed, then emptied inside, so it does not block the app below). If one window moved back and forth between the dot position and the card position, the system would turn the move into a slide animation
     * (the original Android window move animation), so it would look like the dot sliding from the middle back to the edge and the card sliding from the edge to the middle.
     */
    internal var window: OverlayWindow? = null
    internal var cardWindow: OverlayWindow? = null
    /** The panel for press-to-talk, in a window below the dot window (dims without covering the capsule); empty with no size normally. If it cannot be added, press-to-talk is unavailable. */
    internal var panelWindow: OverlayWindow? = null
    /** Which service instance the windows were added on; when the service is replaced the old windows were torn down with the old instance. */
    internal var windowOn: ScreenAccessibility? = null
    /** Adding a window on this service instance failed before: no more tries, wait for the service to reconnect. */
    internal var failedOn: ScreenAccessibility? = null
    internal var tick: Job? = null
    internal val ticks = MutableStateFlow(0)
    internal var last: Snapshot? = null

    internal val _showing = MutableStateFlow(false)
    /** The capsule is really showing on a lit screen; the task service uses this to send "needs you" notifications more quietly. */
    val showing: StateFlow<Boolean> = _showing.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start() {
        val screen = DeviceStateWatcher(context) { -1 }
        // The user tapped "Exit completely": count the switch as off until the user opens Aira again ([resume] clears the flag, then it shows up again)
        val mode = combine(flags.capsuleModeChanges(), flags.quitChanges()) { m, quit -> if (quit) CapsuleMode.Off else m }
        val fullscreen = combine(flags.capsuleHideFullscreenChanges(), ScreenAccessibility.instance, mode) { enabled, service, m ->
            service.takeIf { enabled && m != CapsuleMode.Off }
        }.flatMapLatest { service -> service?.overlays()?.fullscreenChanges() ?: flowOf(false) }
        scope.launch {
            combine(
                combine(
                    runs(),
                    combine(
                        mode,
                        flags.capsuleIdleOpacityChanges(),
                        flags.capsuleHideAtEdgeChanges(),
                        flags.capsuleCardScaleChanges(),
                    ) { m, opacity, hideAtEdge, cardScale -> RenderSettings(m, opacity, hideAtEdge, cardScale) },
                    foreground.visible, screen.locked, ScreenAccessibility.instance,
                ) { r, settings, f, l, a ->
                    Snapshot(r, settings.mode, f, l, a,
                        opacity = settings.opacity, hideAtEdge = settings.hideAtEdge, cardScale = settings.cardScale)
                }.combine(fullscreen) { s, full -> s.copy(fullscreen = full) },
                ticks,
                keeper.page,
                // Count of items judged worth a reminder and not yet seen (only the number)
                com.ganguydhrubo.aira.proactive.NoticeHintList.unseenCount(context),
            ) { s, _, kept, notices -> s.copy(kept = kept, notices = notices) }.collect(::render)
        }
        // The speech panel fills the whole screen when it appears (dimming the background), and is explicitly removed on collapse (see [syncPanelWindow])
        scope.launch { snapshotFlow { talk.active }.collect { syncPanelWindow() } }
        // Queue bar: the card shows how many more items there are for its own conversation
        scope.launch { (context.applicationContext as AiraApp).followUpQueue.changes.collect { followUps = it } }
        // When the wrap-up after a stop is written (or cannot be written), that turn has been added to the conversation: re-read the recorded turns
        scope.launch { tasks.summarizing.collect { threadOf?.let(::loadPast) } }
        // Conversation deleted: see [forget]
        scope.launch { ConversationStore.shared(context).deletions.collect(::forget) }
        // The title of this conversation on the card changed (the user renamed it in the sidebar, or the title was made in the background): the "Continue ..." line at the top of the card changes with it
        scope.launch {
            val store = ConversationStore.shared(context)
            store.changes.collect { id ->
                if (id != threadOf) return@collect
                val title = withContext(Dispatchers.IO) { store.title(id) }
                if (id == threadOf && title != pastTitle) {
                    pastTitle = title
                    rebuildThread()
                }
            }
        }
        // Rotation: place again by the stored edge and fraction; the system may give the new size a little late, so place once more after a moment
        context.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                resetTaps()
                // The screen size changed, so the keyboard position recorded last time no longer counts; wait for the next change of the keyboard window and record again
                cardImeTop = null
                place()
                scope.launch {
                    delay(ROTATE_SETTLE_MS)
                    place()
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = Unit
        })
    }

    /** The user tapped "Exit completely": tear down the overlay at once. The process may be restarted by the accessibility service, and then by the exit flag it no longer draws (see [start]). */
    fun stopNow() {
        quitConfirm = false
        hide(clearLastLook = true)
    }

    /** The user opened Aira again: the exit flag is cleared, and it is drawn again from the current state (useful when the process was not killed and returns to the foreground). */
    fun resume() {
        quitConfirm = false
        refresh()
    }

    internal data class RenderSettings(
        val mode: CapsuleMode,
        val opacity: CapsuleIdleOpacity,
        val hideAtEdge: Boolean,
        val cardScale: CapsuleCardScale,
    )

    internal data class Snapshot(
        val runs: List<CapsuleRun>, val mode: CapsuleMode, val airaInForeground: Boolean, val locked: Boolean,
        val service: ScreenAccessibility?,
        /** The page left running in the background after a task ended. */
        val kept: KeptPage? = null,
        val opacity: CapsuleIdleOpacity = CapsuleIdleOpacity.DEFAULT,
        val notices: Int = 0,
        /** The scale level of the expanded card; a change takes effect on the spot (see [CardOverlay]). */
        val cardScale: CapsuleCardScale = CapsuleCardScale.DEFAULT,
        val hideAtEdge: Boolean = false,
        val fullscreen: Boolean = false,
    )

    /**
     * How each task looks right now. After a task wraps up it is removed from [TaskCenterState.runs]; when removed its state is already final,
     * and it is still carried along (until the task list changes), so the model can record "done" and stay a while, and once that time is up the model does not count it even if it is still listed.
     * One removed before reaching a final state (service destroyed) is simply not counted.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun runs(): Flow<List<CapsuleRun>> {
        var previous = emptyList<TaskRun>()
        return tasks.runs.flatMapLatest { current ->
            val gone = previous.filter { r -> current.none { it === r } && !r.state.value.isActive() }
            previous = current
            val all = current + gone
            exchanges.keys.retainAll(all.map { it.key }.toSet())
            if (all.isEmpty()) flowOf(emptyList())
            else combine(all.map { r ->
                // Operating a screen right now: it has its own virtual screen, or is using the built-in browser (the card uses this to choose a task card or a chat card)
                combine(r.state, r.takeoverStage, r.activities, r.displayId, r.webOpen) { s, st, acts, display, web ->
                    CapsuleRun(
                        r.key, r.conversationId, s, st, r.goal, exchange(r, s, acts),
                        runId = r.runId.value, onScreen = display >= 0 || web,
                    )
                }.combine(r.steers) { c, steers -> c.copy(steers = steers) }
            }) { it.toList() }.combine(takeoverQueue.changes) { list, _ ->
                // Order in the takeover queue: when the queue changes (the one ahead was handed back) re-read, and the next one at once becomes "needs you"
                list.map { c ->
                    val owner = all.firstOrNull { it.key == c.key }?.takeover ?: return@map c
                    val ahead = takeoverQueue.ahead(owner)
                    if (ahead < 0) c else c.copy(queueAhead = ahead, queueBehind = takeoverQueue.behind(owner))
                }
            }
        }
    }

    internal fun exchange(r: TaskRun, s: TaskState, acts: List<RunEvent.Activity>): Exchange {
        val before = exchanges[r.key] ?: Exchange(r.goal, emptyList(), ExchangeStatus.Working, live = true)
        return ChatViewModel.reduce(before.copy(activities = acts), s, ::appLabel, toolLabels::label).also { exchanges[r.key] = it }
    }

    /** After a demo starts, collapse the card so it does not cover where the user wants to point. */
    fun yieldToTeaching() {
        if (expanded) collapse()
    }

    /** Dragging the card up and down by the title bar (centred horizontally, unmoved); on release the top fraction is stored, and the next expand, card switch and rotation place by it. */
    internal val cardDrag = object : OverlayDrag {
        override fun start() {
            dragging = true
            dragStartY = cardY
        }

        override fun move(dx: Float, dy: Float) {
            val w = cardWindow ?: return
            val a = cardArea() ?: return
            if (!dragging) return
            val base = area(ime = false) ?: a
            w.place(OverlayPlacement(Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, CardDocking.dragY(dragStartY, dy, base, a, cardFull(base), w.height)))
        }

        override fun end(dx: Float, dy: Float) {
            val w = cardWindow
            val a = cardArea()
            val was = dragging
            dragging = false
            if (!was || w == null || a == null) return
            val base = area(ime = false) ?: a
            val full = cardFull(base)
            cardFraction = CardDocking.release(CardDocking.dragY(dragStartY, dy, base, a, full, w.height), base, full)
            flags.setCapsuleCardFraction(cardFraction)
            place()
        }
    }

    /** Dragging the capsule (left, right, up, down) or the "Your turn" bar (up and down only); for the card see [cardDrag]. */
    internal val drag = object : OverlayDrag {
        override fun start() {
            val w = window ?: return
            val a = area() ?: return
            resetTaps()
            snap?.cancel()
            val wasHidden = edgeHidden || tuckPending
            // Just collapsed, one frame short of swapping to the half-circle: if grabbed now, treat it as already hidden
            tuckPending = false
            // Raise dragging first: the wake() right after fades, and seeing a drag in progress it does not place, so the window does not jump back to the docked position first.
            // Dragging out of the half-circle lands at once (the drag must follow the hand), while tapping it open and auto-hide still play the motion as usual
            dragging = true
            revealInstant = wasHidden
            wake()
            // The window stays the size of the dot that can be dragged (also when hidden, see [CapsuleEdge.tuckedOffset]):
            // dragging out only moves the position, not the window size, the system runs no scale transition, and it follows the hand from the first frame
            dragStartX = if (wasHidden) CapsuleDocking.tuckedX(dock.side, a, w.width)
                else CapsuleDocking.dockedX(dock.side, a, w.width)
            dragStartY = placedY
        }

        override fun move(dx: Float, dy: Float) {
            val w = window ?: return
            val a = area() ?: return
            if (!dragging) return
            val y = CapsuleDocking.fitY(dragStartY + dy.toInt(), a, w.height)
            if (isBar()) w.place(OverlayPlacement(Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, y))
            else w.place(OverlayPlacement(Gravity.TOP or Gravity.LEFT, CapsuleDocking.dragX(dragStartX + dx.toInt(), a, w.width), y))
        }

        override fun end(dx: Float, dy: Float) {
            val w = window
            val a = area()
            if (!dragging || w == null || a == null) {
                dragging = false
                revealInstant = false
                return
            }
            dragging = false
            revealInstant = false
            val y = CapsuleDocking.fitY(dragStartY + dy.toInt(), a, w.height)
            if (isBar()) {
                barFraction = CapsuleDocking.fraction(y, a, dp(BAR_DP))
                place()
                return
            }
            val x = CapsuleDocking.dragX(dragStartX + dx.toInt(), a, w.width)
            val base = area(ime = false) ?: a
            dock = CapsuleDocking.release(x, y, w.width, w.height, a, base)
            flags.setCapsuleDock(dock)
            wake()
            snapTo(x, y, CapsuleDocking.dockedX(dock.side, a, w.width))
        }
    }

    /** The long press handed over by the dot window: start speaking, work out the drop target as the finger moves, finish by the drop target on release. */
    internal val talkHold = object : OverlayHold {
        override fun start(rawX: Float, rawY: Float) = beginTalk(byTouch = true)

        override fun move(rawX: Float, rawY: Float) {
            if (talk.byTouch) talk.move(rawX, rawY, dp(TARGET_SLOP_DP))
        }

        override fun end(rawX: Float, rawY: Float) {
            if (!talk.byTouch) return
            talk.finish(CapsuleVoice.drop(rawX, rawY, talk.cancelAt, talk.editAt, dp(TARGET_SLOP_DP)))
        }

        override fun cancel() {
            if (talk.byTouch) talk.abort()
        }
    }

    internal val actions = object : CardActions {
        override fun collapse() = this@CapsuleController.collapse()
        override fun stop(runKey: String) = TaskService.cancel(context, runKey)
        override fun takeOver(runKey: String) {
            // Like "I will handle it" on the notification it carries the id of this wait: a tap on an old wait that has been replaced does not count
            TaskService.takeOver(context, waitKey = runFor(runKey)?.takeover?.waitKey, runKey = runKey)
            collapse()
        }
        override fun resume(runKey: String) = TaskService.resume(context, runKey)
        override fun answer(runKey: String, text: String) = TaskService.answer(context, text, runKey)
        override fun approve(runKey: String, requestKey: Int) = TaskService.approve(context, requestKey, runKey)
        override fun decline(runKey: String, requestKey: Int) = TaskService.decline(context, requestKey, runKey)
        override fun openAira(conversationId: String) {
            open(conversationId)
            collapse()
        }
        override fun zoom(on: Boolean) = this@CapsuleController.zoom(on)
        override fun openInput() = this@CapsuleController.openInput()
        override fun draft(text: String) {
            inputUi = inputUi.copy(draft = text)
        }
        override fun send() = this@CapsuleController.send()
        override fun freshChat(fresh: Boolean) = this@CapsuleController.freshChat(fresh)
        override fun loadEarlier() = this@CapsuleController.loadEarlier()
        override fun captureScreen() = captureForCard()
        override fun dropScreen() {
            inputUi = inputUi.copy(screen = null)
        }
        override fun setFollowUpMode(mode: FollowUpMode) {
            inputUi = inputUi.copy(followUpMode = mode)
        }
        override fun askQuit() {
            closeInput()
            // The confirmation card has no title bar of its own to drag, so do not use the previous card position as the handle
            cardHandle = null
            applyDrag()
            quitConfirm = true
        }
        override fun cancelQuit() {
            quitConfirm = false
        }
        override fun quit() {
            com.ganguydhrubo.aira.AiraQuit.quit(context)
        }
        override fun closeKeptPage() {
            keeper.close(KeptPageClose.User)
            collapse()
        }
        override fun teach() {
            val hint = inputUi.draft.trim().takeIf { it.isNotEmpty() }
            val intent = com.ganguydhrubo.aira.task.TaskService.openAppIntent(context)
                .putExtra(com.ganguydhrubo.aira.ui.MainActivity.EXTRA_OPEN_TEACH, true)
            if (hint != null) intent.putExtra(com.ganguydhrubo.aira.ui.MainActivity.EXTRA_TEACH_GOAL, hint)
            runCatching { context.startActivity(intent) }
            collapse()
        }
        override fun voiceChat() {
            val intent = com.ganguydhrubo.aira.task.TaskService.openAppIntent(context)
                .putExtra(com.ganguydhrubo.aira.ui.MainActivity.EXTRA_OPEN_VOICE_CALL, true)
            runCatching { context.startActivity(intent) }
            collapse()
        }
        override fun hideCapsule() {
            // The same place as choosing "Off" in Settings > Floating capsule: once the switch changes, render closes the capsule and card per CapsuleModel (hide), and tasks and notifications are not affected
            flags.setCapsuleMode(CapsuleMode.Off)
            android.widget.Toast.makeText(context, CardCopy.hiddenHint(), android.widget.Toast.LENGTH_LONG).show()
        }
    }

    internal fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    internal companion object {
        const val TAG = "AiraCapsule"
        /** How far the visible capsule is from the left and right screen edges, and from the status bar and the bottom. */
        const val EDGE_MARGIN_DP = 12
        const val TOP_GAP_DP = 8
        /** Window height of the capsule and the bar including the shadow margin (used when placing by height fraction). */
        const val PILL_DP = 40 + 16
        /**
         * Window width and height of one dot (round icon) including the shadow margin all round: the capsule window is normally this size and **does not shrink when hidden**,
         * it is just moved off screen as a whole leaving only [SLIVER_DP]; when it comes out the window size is unchanged, the system runs no scale transition, and the first frame of dragging follows the hand.
         */
        const val BALL_DP = 40 + 16
        /** Width of the half-circle showing at the screen edge when hidden. */
        const val SLIVER_DP = 20
        const val BAR_DP = 48 + 16
        const val SNAP_MS = 220L
        /** After the collapse motion finishes it waits for the next frame before swapping to the half-circle; if no frame arrives for this long (overlay frames stopped) it swaps directly. */
        const val TUCK_COMMIT_MS = 50L

        const val ROTATE_SETTLE_MS = 300L
        /**
         * The keyboard must get this much shorter (dp) in one go before it counts as a changed panel (emoji, handwriting and the like) and the card follows to restore; one candidate row or toolbar
         * more or less is far below this height and is not followed, so the card does not keep changing size while typing (see [CapsuleDocking.tallestImeTop]).
         */
        const val IME_SHRINK_JUMP_DP = 120
        /** How much each of the two drop targets is grown while talking for a drag onto them to count as a hit. */
        const val TARGET_SLOP_DP = 14
        /** How long the line flashed on the capsule stays: sent, not heard, error or unavailable. */
        const val NOTE_SENT_MS = 1_500L
        const val NOTE_SHORT_MS = 2_000L
        const val NOTE_LONG_MS = 3_500L
        /** Before a screenshot, how long to wait at most for the keyboard in the card to go down. */
        const val IME_GONE_MS = 700L
        const val IME_POLL_MS = 30L
    }
}

/** Whether the dot and the card two windows should show now; once the card finishes closing it must never show again, whichever frame the animation stopped at. */
internal data class CapsuleWindowVisibility(val capsule: Boolean, val card: Boolean)

internal fun capsuleWindowVisibility(expanded: Boolean, cardOut: Boolean, closing: Boolean): CapsuleWindowVisibility =
    CapsuleWindowVisibility(capsule = !expanded || !cardOut || closing, card = expanded)

/** A line flashed temporarily on the capsule: [kind] decides the marker in front (done is a tick, failed is an exclamation mark); with [opensAira] tapping it opens Aira; [id] differs for every line (the capsule resets its width by it). */
internal data class CapsuleNote(val text: String, val kind: CapsuleKind, val opensAira: Boolean, val id: Int)

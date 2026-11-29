package com.ganguydhrubo.aira.cap.phone.a11y

import com.ganguydhrubo.aira.i18n.AppLanguage
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.util.Log
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import android.graphics.Rect
import android.view.KeyEvent
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import android.view.Display
import com.ganguydhrubo.aira.capsule.CapsuleAppBounds
import com.ganguydhrubo.aira.capsule.CapsuleFullscreen
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlin.coroutines.resume
import kotlin.math.hypot
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Where the overlay window goes: [gravity] uses a combination of [android.view.Gravity], [x]/[y] are pixels from that edge.
 * Coordinates are computed for the whole screen (including the status bar, cutout and bottom gesture bar); what to avoid is decided by the caller through [OverlayArea].
 */
data class OverlayPlacement(val gravity: Int, val x: Int = 0, val y: Int = 0)

/** The screen's width and height now (in the current orientation), and the pixels taken on the four sides by the status bar, cutout, navigation bar or gesture bar. */
data class OverlayArea(
    val width: Int, val height: Int,
    val insetLeft: Int = 0, val insetTop: Int = 0, val insetRight: Int = 0, val insetBottom: Int = 0,
)

/**
 * Dragging the window: it counts as a drag only after the finger moves past the system touch threshold after pressing; the button being pressed in the window then receives a cancel and is no longer treated as a tap.
 * Only a part of the window (a handle, see [OverlayWindow.draggable]) can be made draggable, while swipes elsewhere go to the content inside as usual (for example scrolling).
 * [move]/[end] give how many pixels the finger has moved on screen since pressing (in screen coordinates, so the window moving with the finger does not jitter).
 */
interface OverlayDrag {
    fun start()
    fun move(dx: Float, dy: Float)
    fun end(dx: Float, dy: Float)
}

/**
 * Long press: after pressing the finger does not move (does not pass the touch threshold) for holdMs to count as a long press; passing the threshold first means a drag, and it is no longer a long press afterwards (see [HoldGesture]).
 * After the long press starts the window does not follow a drag, the finger position on screen (screen coordinates) is passed here; the button being pressed in the window receives a cancel then, and a single tap no longer holds.
 */
interface OverlayHold {
    fun start(rawX: Float, rawY: Float)
    fun move(rawX: Float, rawY: Float)
    fun end(rawX: Float, rawY: Float)
    /** The system took this touch sequence away (for example the window was torn down, an incoming call): this long press does not count. */
    fun cancel()
}

/**
 * Whether a touch sequence counts as a tap, drag or long press (pure logic, the clock is managed by the caller): after [down] it is first [Kind.Tap] (may still be a tap);
 * if the finger gets more than [slopPx] from the press point it is [Kind.Drag]; if it is still a Tap when time is up ([timeout]) it is [Kind.Hold]. Once drag or long press is decided it does not change, the next [down] starts over.
 */
class HoldGesture(private val slopPx: Float) {
    enum class Kind { Tap, Drag, Hold }

    var kind = Kind.Tap
        private set

    fun down(): Kind {
        kind = Kind.Tap
        return kind
    }

    /** The finger is [dist] pixels from the press point now. */
    fun move(dist: Float): Kind {
        if (kind == Kind.Tap && dist > slopPx) kind = Kind.Drag
        return kind
    }

    fun timeout(): Kind {
        if (kind == Kind.Tap) kind = Kind.Hold
        return kind
    }
}

/**
 * Draws overlays on the user's screen (main screen) through the accessibility service: the window type is the accessibility overlay and does not need the "display over other apps" permission.
 * Mechanism only: add a window, change position, drag, switch whether it can receive the keyboard, remove a window; what to draw is decided by the Compose content the caller gives.
 * The window is only as large as its content, and places outside the content go to the app below as usual.
 * When the service disconnects, [ScreenAccessibility] calls [closeAll] and the windows are removed with it. Use on the main thread only.
 */
class OverlayHost internal constructor(private val service: ScreenAccessibility) {
    private val windows = mutableListOf<OverlayWindow>()
    private val injectedGestures = InjectedGestures { isolate ->
        forEachGestureWindow(windows.toList()) { it.isolateInjectedGestures(isolate) }
    }

    /**
     * Adds an overlay window wrapping the content size. Normally it does not take focus, and places it does not cover go to the app below as usual;
     * when [onOutside] is given, a press outside the window notifies it (used to collapse the card). When [touchable] is false the window only draws and takes no touch (pressing on it is the same as pressing on the app below).
     * When [allowOffscreen] is true the window may be placed off screen and the system no longer clamps it back on screen; only for windows that really must be half off screen (the capsule docked to the edge), other overlays keep this protection.
     * Returns null when it cannot be added (service disconnected, system refuses), without throwing.
     */
    fun open(
        placement: OverlayPlacement,
        onOutside: (() -> Unit)? = null,
        touchable: Boolean = true,
        secure: Boolean = false,
        allowOffscreen: Boolean = false,
        content: @Composable () -> Unit,
    ): OverlayWindow? {
        val owners = OverlayOwners()
        val frame = OverlayFrame(service).apply {
            setViewTreeLifecycleOwner(owners)
            setViewTreeSavedStateRegistryOwner(owners)
            setViewTreeViewModelStoreOwner(owners)
            addView(
                ComposeView(AppLanguage.wrap(service)).apply { setContent(content) },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            this.onOutside = onOutside
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                // When the capsule docks to the edge the whole window is moved out leaving only a half circle, so tell the system not to clamp it back on screen
                (if (allowOffscreen) WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS else 0) or
                (if (touchable && !injectedGestures.isolated) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) or
                (if (secure) WindowManager.LayoutParams.FLAG_SECURE else 0),
            PixelFormat.TRANSLUCENT,
        ).apply {
            // Placed by the whole screen, so the system does not squeeze the window inside the status bar and navigation bar: what to avoid is decided by the caller through area().
            // fitInsetsTypes exists only from Android 11; earlier systems do not have it, and the window is placed by the whole screen anyway.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) fitInsetsTypes = 0
            // Extending into the cutout needs ALWAYS (Android 11+); earlier systems use SHORT_EDGES, which can also draw into the cutout area in portrait.
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            place(placement)
        }
        val window = OverlayWindow(this, frame, params, owners, touchable)
        owners.start()
        return try {
            wm().addView(frame, params)
            windows += window
            window
        } catch (e: RuntimeException) {
            // Just after the service disconnects the window token is invalid, or the system does not allow this kind of window: treat as no overlay
            Log.w(TAG, "overlay unavailable", e)
            owners.destroy()
            null
        }
    }

    /** The screen size now and the parts taken on four sides by system bars and the cutout (changes after rotation). When unreadable, falls back to the display size, leaving a typical status-bar height at top and bottom. */
    fun area(): OverlayArea = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) fallbackArea() else runCatching {
        val m = wm().currentWindowMetrics
        val i = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        OverlayArea(m.bounds.width(), m.bounds.height(), i.left, i.top, i.right, i.bottom)
    }.getOrElse { fallbackArea() }

    private fun fallbackArea(): OverlayArea {
        val d = service.resources.displayMetrics
        val bar = (FALLBACK_INSET_DP * d.density).toInt()
        return OverlayArea(d.widthPixels, d.heightPixels, insetTop = bar, insetBottom = bar)
    }

    /**
     * Top edge of the input method on the user's screen (screen coordinates); null when it is not showing. Whichever app the input method pops up for (including Aira's own overlay),
     * the capsule and card make way accordingly. Re-read whenever windows change; when windows cannot be read it counts as not showing.
     */
    fun imeTop(): Flow<Int?> = service.windowChanges().onStart { emit(Unit) }
        .map { readImeTop() }
        .distinctUntilChanged()

    /** Enabled only for the optional fullscreen preference. No screenshots, text or app content. */
    fun fullscreenChanges(): Flow<Boolean> = flow {
        while (currentCoroutineContext().isActive) {
            // Reading window size and status bar visibility needs Android 11; earlier systems do not recognise full screen
            emit(if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) false else runCatching {
                val metrics = wm().currentWindowMetrics
                val windows = service.windowsOn(Display.DEFAULT_DISPLAY)
                val app = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }
                val bounds = app?.let { Rect().also(it::getBoundsInScreen) }
                val safe = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars() or WindowInsets.Type.displayCutout())
                CapsuleFullscreen.matches(metrics.bounds.width(), metrics.bounds.height(),
                    metrics.windowInsets.isVisible(WindowInsets.Type.statusBars()),
                    bounds?.let { CapsuleAppBounds(it.left, it.top, it.right, it.bottom) },
                    safe.bottom, safe.left, safe.top, safe.right)
            }.getOrDefault(false))
            delay(500)
        }
    }.distinctUntilChanged()

    private fun readImeTop(): Int? = runCatching {
        service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            ?.let { w -> Rect().also(w::getBoundsInScreen) }
            ?.takeIf { !it.isEmpty }?.top
    }.getOrNull()

    /**
     * While Aira's own injected gesture runs, all overlays take no touch, and a gesture landing where the capsule or card is goes to the app below as well.
     * Afterwards each window's original touchable state is restored; a panel that originally took no touch is not wrongly changed to touchable. Nested gestures are restored only when the outer one ends.
     * When the caller cancels the coroutine it still waits for the system gesture to finish before restoring: cancelling the wait does not undo touches already injected into the system.
     */
    suspend fun <T> passInjectedGesturesThrough(block: suspend () -> T): T = injectedGestures.passThrough(block)

    /** Removes all overlays (when the service disconnects). */
    fun closeAll() {
        windows.toList().forEach(OverlayWindow::close)
    }

    internal fun wm(): WindowManager = service.getSystemService(WindowManager::class.java)

    internal fun forget(window: OverlayWindow) {
        windows.remove(window)
    }

    private companion object {
        const val TAG = "AiraOverlay"
        const val FALLBACK_INSET_DP = 24
    }
}

/** A window added by [OverlayHost.open]. After removal anything called does nothing. */
class OverlayWindow internal constructor(
    private val host: OverlayHost,
    private val frame: OverlayFrame,
    private val params: WindowManager.LayoutParams,
    private val owners: OverlayOwners,
    private val touchable: Boolean,
) {
    var isOpen = true
        private set

    /** The window's width and height now (pixels); 0 before layout. */
    val width: Int get() = frame.width
    val height: Int get() = frame.height

    /** Change position. */
    fun place(placement: OverlayPlacement) {
        if (!isOpen || params.gravity == placement.gravity && params.x == placement.x && params.y == placement.y) return
        params.place(placement)
        update()
    }

    /**
     * Give [drag] when it can be dragged, null when it cannot. [handle] is the only area where pressing drags (pixel coordinates inside the window, such as a card's title bar);
     * null means it can be dragged wherever pressed; an empty one means it can be dragged nowhere.
     */
    fun draggable(drag: OverlayDrag?, handle: Rect? = null) {
        if (!isOpen) return
        frame.drag = drag
        frame.handle = handle?.let(::Rect)
    }

    /**
     * Give [hold] when it can be long-pressed, null when it cannot: pressing without moving for [holdMs] milliseconds is a long press (mutually exclusive with [draggable]'s drag; moving first makes it a drag).
     * A light vibration when the long press starts, and the button in the window receives a cancel.
     */
    fun holdable(hold: OverlayHold?, holdMs: Long = 400) {
        if (!isOpen) return
        frame.setHold(hold, holdMs)
    }

    /**
     * Fill the whole screen (for example the layer that dims the background while pressing to talk), or return to wrapping the content size. An idle window wrapping its content has no size
     * and takes no full-screen canvas; fill only when needed (for a content-wrapping window the system first measures at a dialog width, so even filling content would not reach full screen).
     */
    fun setFullScreen(full: Boolean) {
        if (!isOpen) return
        val size = if (full) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT
        if (params.width == size && params.height == size) return
        params.width = size
        params.height = size
        update()
    }

    /** When it can receive the keyboard (see [setFocusable]) the user pressed Back; when the input method is open Back first closes the input method and does not reach here. */
    fun onBack(onBack: (() -> Unit)?) {
        if (isOpen) frame.onBack = onBack
    }

    /** Calls [onTouch] when pressed inside the window (wherever): the caller uses it to restore opacity and read the landing point and source of this real touch. */
    fun onTouch(onTouch: ((MotionEvent) -> Unit)?) {
        if (isOpen) frame.onTouch = onTouch
    }

    /** Temporarily takes no touch during an injected gesture; restored at the end by this window's [touchable] at creation. */
    internal fun isolateInjectedGestures(isolate: Boolean) {
        if (!isOpen) return
        val flags = if (touchable && !isolate) params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            else params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (flags == params.flags) return
        params.flags = flags
        update()
    }

    /** Calls [onResize] when the content size changes (the capsule becomes a card, relayout after rotation); the caller uses it to place it again. */
    fun onResize(onResize: (() -> Unit)?) {
        if (isOpen) frame.onResize = onResize
    }

    /**
     * Show or hide the whole window. Only clearing the Compose content waits for the next layout and frame, and the old frame may still stay on the system's window canvas;
     * when closing or alternating two windows, visibility must be switched explicitly, empty content cannot be treated as already invisible.
     */
    fun setVisible(visible: Boolean) {
        if (!isOpen) return
        frame.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    /**
     * Whether it can receive the keyboard: turn on to type in the overlay (so the input method pops up for it), turn off at once when collapsed to give focus back to the app below.
     */
    fun setFocusable(focusable: Boolean) {
        if (!isOpen) return
        val flags = if (focusable) params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            else params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (flags == params.flags) return
        params.flags = flags
        params.softInputMode = if (focusable) {
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        } else WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
        update()
    }

    /**
     * Hide what is in the window first, wait until it has really left the screen, then run [block] (for example taking a screenshot of the user's screen), and show it again afterwards.
     * "Really left": after the frame with it hidden is drawn and handed to the system (frame-commit callback), wait [GONE_FRAMES] more refreshes until the compositor swaps in that frame;
     * if the frame-commit callback never comes (the window is not drawing then) wait at most [GONE_WAIT_MS]. The window itself stays (position and state unchanged), it is just transparent during this time.
     */
    suspend fun <T> hiddenWhile(block: suspend () -> T): T {
        val content = frame.getChildAt(0)
        if (!isOpen || content == null) return block()
        content.visibility = View.INVISIBLE
        try {
            withTimeoutOrNull(GONE_WAIT_MS) {
                suspendCancellableCoroutine { cont ->
                    frame.viewTreeObserver.registerFrameCommitCallback { if (cont.isActive) cont.resume(Unit) }
                    frame.invalidate()
                }
            }
            repeat(GONE_FRAMES) {
                suspendCancellableCoroutine { cont -> Choreographer.getInstance().postFrameCallback { if (cont.isActive) cont.resume(Unit) } }
            }
            return block()
        } finally {
            if (isOpen) content.visibility = View.VISIBLE
        }
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        frame.release()
        host.forget(this)
        runCatching { host.wm().removeViewImmediate(frame) }
        owners.destroy()
    }

    private fun update() {
        runCatching { host.wm().updateViewLayout(frame, params) }.onFailure { close() }
    }

    private companion object {
        /** How many more refreshes to wait after the hidden frame is handed to the system: the compositor swaps it in at the next refresh. */
        const val GONE_FRAMES = 2
        const val GONE_WAIT_MS = 300L
    }
}

/**
 * The root of the overlay window, containing Compose content. Receives presses outside the window ([onOutside]); when draggable ([drag]) and the finger presses in the handle ([handle], the whole window if none)
 * and moves past the touch threshold it intercepts the touch sequence and buttons inside receive a cancel. Dragging is computed in screen coordinates.
 * When long-pressable ([hold]) the timer starts on press, and if it does not move for the time limit it intercepts the sequence and hands it to [hold] (tap and drag no longer hold).
 */
internal class OverlayFrame(context: Context) : FrameLayout(context) {
    var onOutside: (() -> Unit)? = null
    var onResize: (() -> Unit)? = null
    var onBack: (() -> Unit)? = null
    var onTouch: ((MotionEvent) -> Unit)? = null
    var drag: OverlayDrag? = null
    var handle: Rect? = null
    private var hold: OverlayHold? = null
    private var holdMs = 400L
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val gesture = HoldGesture(slop.toFloat())
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var tracking = false
    private var dragging = false
    private var holding = false
    /** The cancel the long press itself sends to the content inside when it starts: when it passes through [track] it is not treated as a system cancel. */
    private var ownCancel = false
    private val holdTimer = Runnable(::holdReached)
    /** The long press timer uses the main thread Handler, not View.postDelayed: the latter waits until the window is attached when it is not yet attached. */
    private val timer = Handler(Looper.getMainLooper())

    init {
        addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) onResize?.invoke()
        }
    }

    /**
     * Change the long press receiver ([hold] null means long press is no longer possible). Installing the same receiver again (done on every redraw) changes nothing;
     * when it is replaced or removed, the long press in progress first notifies the old one with a cancel, and the lift after this touch sequence is handed to nobody, otherwise the old one would never get its wrap-up.
     */
    fun setHold(hold: OverlayHold?, holdMs: Long) {
        this.holdMs = holdMs
        if (hold === this.hold) return
        val old = this.hold
        this.hold = hold
        timer.removeCallbacks(holdTimer)
        if (holding) {
            holding = false
            tracking = false
            old?.cancel()
        }
    }

    fun release() {
        timer.removeCallbacks(holdTimer)
        hold = null
        holding = false
        drag = null
        handle = null
        onResize = null
        onOutside = null
        onBack = null
        onTouch = null
        tracking = false
        dragging = false
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            val outside = onOutside ?: return false
            outside()
            return true
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) onTouch?.invoke(e)
        return super.dispatchTouchEvent(e)
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val back = onBack
        if (back != null && e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (e.action == KeyEvent.ACTION_UP && !e.isCanceled) back()
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean = track(e) && (dragging || holding)

    /** Can also be dragged when pressing where nothing in the content takes it. */
    @SuppressLint("ClickableViewAccessibility") // Dragging only moves the position; when reading the screen use "move to the other side" on the capsule
    override fun onTouchEvent(e: MotionEvent): Boolean = track(e)

    /** Follows this touch sequence; returns true if it should keep receiving (when it can be dragged or long-pressed). */
    private fun track(e: MotionEvent): Boolean {
        if (ownCancel) return true
        val d = drag
        val h = hold
        if (d == null && h == null) {
            timer.removeCallbacks(holdTimer)
            tracking = false
            dragging = false
            holding = false
            return false
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX
                downY = e.rawY
                lastX = e.rawX
                lastY = e.rawY
                tracking = handle?.contains(e.x.toInt(), e.y.toInt()) ?: true
                dragging = false
                holding = false
                gesture.down()
                timer.removeCallbacks(holdTimer)
                if (tracking && h != null) timer.postDelayed(holdTimer, holdMs)
            }
            MotionEvent.ACTION_MOVE -> if (tracking) {
                lastX = e.rawX
                lastY = e.rawY
                val dx = e.rawX - downX
                val dy = e.rawY - downY
                if (holding) {
                    hold?.move(e.rawX, e.rawY)
                } else if (gesture.move(hypot(dx, dy)) == HoldGesture.Kind.Drag) {
                    timer.removeCallbacks(holdTimer)
                    if (d != null) {
                        if (!dragging) {
                            dragging = true
                            d.start()
                        }
                        d.move(dx, dy)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                timer.removeCallbacks(holdTimer)
                val up = e.actionMasked == MotionEvent.ACTION_UP
                if (holding) {
                    if (up) hold?.end(e.rawX, e.rawY) else hold?.cancel()
                } else if (dragging) d?.end(e.rawX - downX, e.rawY - downY)
                tracking = false
                dragging = false
                holding = false
            }
        }
        return tracking
    }

    /** Pressed without moving until the time limit: it became a long press. The button being pressed inside receives a cancel at once (without waiting for the next touch event), and tap and double tap no longer hold. */
    private fun holdReached() {
        val h = hold ?: return
        if (!tracking || dragging || gesture.timeout() != HoldGesture.Kind.Hold) return
        holding = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        ownCancel = true
        try {
            super.dispatchTouchEvent(cancel)
        } finally {
            ownCancel = false
            cancel.recycle()
        }
        h.start(lastX, lastY)
    }
}

private fun WindowManager.LayoutParams.place(p: OverlayPlacement) {
    gravity = p.gravity
    x = p.x
    y = p.y
}

/** A host that Compose needs outside an Activity to set up lifecycle, state saving and ViewModel itself; enters RESUMED when the window is added and is destroyed when it is removed. */
internal class OverlayOwners : SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    override val viewModelStore = ViewModelStore()

    fun start() {
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        if (registry.currentState == Lifecycle.State.DESTROYED) return
        // One that never started (failed before the window was added) must also enter CREATED before it can be destroyed
        if (registry.currentState == Lifecycle.State.INITIALIZED) registry.currentState = Lifecycle.State.CREATED
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}

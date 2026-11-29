package com.ganguydhrubo.aira.capsule




import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import android.graphics.Bitmap
import android.graphics.Rect
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ganguydhrubo.aira.core.screen.user.CapturedScreen
import com.ganguydhrubo.aira.chat.ui.FollowUpMode
import androidx.compose.ui.graphics.ImageBitmap
import com.ganguydhrubo.aira.ui.theme.AiraMotion
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.voice.HoldToTalk
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withTimeoutOrNull

internal val CardShape = RoundedCornerShape(22.dp)
internal val ScreenShape = RoundedCornerShape(14.dp)
internal val BubbleShape = RoundedCornerShape(16.dp, 16.dp, 5.dp, 16.dp)
internal val ScreenWidth = 104.dp
internal val ZoomWidth = 300.dp
internal val Title = TextStyle(fontSize = 14.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
internal val Sub = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
internal val Body = TextStyle(fontSize = 13.5.sp, lineHeight = 20.sp)
internal val Strong = Body.copy(fontWeight = FontWeight.SemiBold)
internal val Step = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)

/** Fixed wording on the card (buttons, links, screen-reader descriptions). */
object CardCopy {
    val STOP: String get() = tr(R.string.chat_stop)
    val TAKE_OVER: String get() = tr(R.string.action_take_over)
    val RESUME: String get() = tr(R.string.chat_continue)
    val APPROVE_ONCE_ONLY: String get() = tr(R.string.card_approve_once)
    val DECLINE: String get() = tr(R.string.action_decline)
    val SEE_PROCESS: String get() = tr(R.string.card_see_process)
    val BACK_TO_AIRA: String get() = tr(R.string.card_back_to_aira)
    val SEND: String get() = tr(R.string.chat_send)
    val NEW_CHAT: String get() = tr(R.string.chat_new)
    val CONTINUE_LAST: String get() = tr(R.string.card_continue_last)
    val COLLAPSE: String get() = tr(R.string.collapse)
    val SCREEN: String get() = tr(R.string.card_screen)
    val SCREEN_LABEL: String get() = tr(R.string.card_screen_label)
    val ZOOMED: String get() = tr(R.string.card_zoomed)
    val ZOOM_HINT: String get() = tr(R.string.card_zoom_hint)
    val HIDE_CAPSULE: String get() = tr(R.string.capsule_hide)

    /** Notice after the capsule is turned off: where to reopen it ("Settings > Floating capsule", the name matches the one in Settings). */
    fun hiddenHint(): String = tr(R.string.capsule_hidden_hint, tr(R.string.settings_title), tr(R.string.capsule_settings_title))
}

/** Buttons on the card; all map to existing actions of the task service (see [CapsuleController]). [runKey] is the id of the item at the moment of the press. */
interface CardActions {
    fun collapse()
    fun stop(runKey: String)
    fun takeOver(runKey: String)
    fun resume(runKey: String)
    fun answer(runKey: String, text: String)
    fun approve(runKey: String, requestKey: Int)
    fun decline(runKey: String, requestKey: Int)
    fun openAira(conversationId: String)
    fun zoom(on: Boolean)
    /** Tapped the input box at the bottom: only now does the overlay become able to receive the keyboard. */
    fun openInput()
    fun draft(text: String)
    /** Send the text in the input box (see [CapsuleCards.input] for who it goes to). */
    fun send()
    /** Idle card: [fresh] true starts a new conversation, false continues the most recent one. */
    fun freshChat(fresh: Boolean)
    /** The chat card scrolled to the top: load a few more earlier turns. */
    fun loadEarlier()
    /** Screenshot button left of the input box: the card hides first, captures the user current screen, and attaches it above the input box. */
    fun captureScreen()
    /** The x on the attachment bar: discard this screenshot. */
    fun dropScreen()
    /** "Close page" on the card of the page kept running in the background. */
    fun closeKeptPage() {}
    /** "Close floating capsule" at the very bottom of the card: the switch in Settings is turned off, the capsule and card close on the spot (tasks keep running and notifications still come). */
    fun hideCapsule() {}
    /** "Teach Aira" on the idle card. */
    fun teach() {}
    /** "Voice chat" on the idle card: opens Aira straight to the call page. */
    fun voiceChat() {}
    /** Toggle "Guide / Queue" in the capsule card. */
    fun setFollowUpMode(mode: FollowUpMode) {}
    /** The power button in the title bar: in the card it turns into an "Exit completely" confirmation, without exiting at once. */
    fun askQuit() {}
    /** "Cancel" in the exit confirmation: back to the card from before. */
    fun cancelQuit() {}
    /** "Exit" in the exit confirmation: really quit Aira completely. */
    fun quit() {}
}

/** A captured screen attached above the input box waiting to be sent: [thumb] is a thumbnail (none for pages that disallow screenshots). */
data class PendingScreen(val shot: CapturedScreen, val thumb: ImageBitmap?)

/**
 * How the card bottom input box looks now: with [open] it is a box that can be typed in (the overlay can receive the keyboard), otherwise a one-line hint, which opens when tapped;
 * [screen] is the captured screen attached above it (sent with the next message, sending it alone is also fine).
 */
data class CardInputUi(val open: Boolean = false, val draft: String = "", val screen: PendingScreen? = null,
    /** Who this text goes to while a task is running; goes back to guiding when the card closes or after sending. */
    val followUpMode: FollowUpMode = FollowUpMode.Steer) {
    /** Text written or a screen attached: can send. */
    val canSend: Boolean get() = draft.isNotBlank() || screen != null

    /** When the card closes or the capsule hides: the input box closes, the captured screen is not kept, unsent text is kept and can be edited next time it expands. */
    fun collapsed(): CardInputUi = CardInputUi(draft = draft)

    /** Spoken text is appended after the unsent text (the same way as the input box on the conversation page). */
    fun withSpoken(text: String): CardInputUi = copy(draft = HoldToTalk.join(draft, text))
}

/**
 * The card opened by tapping the capsule, stateless, saying only one thing (see [CapsuleCards.of] for how it is picked).
 * The task card ([CardView.Detail]) has the virtual-screen thumbnail [preview] on the left (only when that item has a picture), and on the right steps, what you need to do and buttons by state;
 * the chat card ([CardView.Chat]) is the exchange [thread] of that conversation (null while still loading, the middle left empty for now).
 * A chat card is always [height] tall (the visible card, without the shadow margin; when not given, [CardDocking.SHARE] of the screen height) and does not change with content; a task card
 * follows its content height, at most [height], with no empty space below: the middle section of a task card takes the taller of the thumbnail (by its aspect ratio) and the text on the right. Steps while working are at most as tall as
 * the thumbnail (before there is a picture it uses the main screen aspect ratio so the card does not jump when the picture arrives); more steps never make the card taller: the latest is at the bottom and older ones scroll up; other content that does not fit scrolls inside,
 * and the buttons you must tap and the input box stay fixed at the bottom. When the height changes (switching cards, content changes) it lands at once: the overlay window follows the content size, changing once, not every frame; the top stays put (see [CardDocking]).
 * The expand and collapse motion is wrapped outside ([OverlayMotion]).
 * [onHandle] reports the position of the title bar in the window (pixels): holding it drags the card.
 * With [zoomed] the whole card is replaced by the enlarged picture, and one tap returns. [elapsed] turns the start time into elapsed time (updated every second).
 */
@Composable
fun CapsuleCard(
    card: CardView,
    preview: Bitmap?,
    zoomed: Boolean,
    actions: CardActions,
    elapsed: @Composable (Long?) -> String?,
    modifier: Modifier = Modifier,
    input: CardInputUi = CardInputUi(),
    thread: ChatThread? = null,
    height: Dp = Dp.Unspecified,
    onHandle: (Rect) -> Unit = {},
    /** Number of items in this conversation explicitly queued and not yet started; shown as one line on the card, tapping it goes to the conversation page to manage them. */
    queuedCount: Int = 0,
    onQueued: (() -> Unit)? = null,
) {
    val field = CapsuleCards.input(card)
    // While a task is running (working, Aira asks, waiting for a condition) Stop sits to the right of the input box as on the conversation page, not taking a separate button
    val stopKey = CapsuleCards.stopKey(card)
    val h = if (height == Dp.Unspecified) (LocalConfiguration.current.screenHeightDp * CardDocking.SHARE).dp else height
    val report by rememberUpdatedState(onHandle)
    val handle = Modifier.testTag("capsule-header").onGloballyPositioned { c ->
        val b = c.boundsInWindow()
        report(Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt()))
    }
    val inputRow: @Composable () -> Unit = {
        field?.let { InputRow(it, input, actions, stop = stopKey?.let { k -> { actions.stop(k) } }) }
    }
    Box(modifier.padding(CapsuleShadowRoom)) {
        when {
            zoomed && preview != null -> Zoomed(preview, actions)
            card is CardView.Detail -> Detail(card, preview, actions, elapsed, h, handle, inputRow, queuedCount, onQueued)
            card is CardView.Chat -> ChatCard(card, thread, actions, elapsed, h, handle, inputRow, queuedCount, onQueued)
            card is CardView.Kept -> KeptCard(card, preview, actions, h, handle)
        }
    }
}

/**
 * Motion for things in the overlay appearing and closing (card expand and collapse, and after closing a dot returns to the edge): the overlay window is at its final size and position at once, and the things inside only grow from the [origin] side
 * by layer scale and alpha (the direction given by the current size, e.g. the card from the capsule side), calling [onOpened] when it really starts to appear;
 * when [open] becomes false it shrinks back to that side and fades, calling [onClosed] when done.
 * Only layers move, no layout change, so the window is not changed every frame. With animation off it lands at once, and on close [onClosed] is called immediately.
 * Expand and close cannot wait for endless frames: when the overlay gets no next frame it times out into place (see [runOverlayOpen], [runOverlayClose]), so the card is not left half open.
 */
@Composable
fun OverlayMotion(
    open: Boolean, origin: (Size) -> TransformOrigin, onClosed: () -> Unit, onOpened: () -> Unit = {},
    /** This one lands at once with no motion: a dot coming out of the edge half-circle must follow the hand, and waiting for it to fade in and scale up would look stuck. */
    instant: Boolean = false,
    content: @Composable () -> Unit,
) {
    val still = AiraTheme.reduceMotion || instant
    val shown = remember { Animatable(if (still) 1f else 0f) }
    val closed by rememberUpdatedState(onClosed)
    val opened by rememberUpdatedState(onOpened)
    val from by rememberUpdatedState(origin)
    LaunchedEffect(open, still) {
        if (open) {
            if (still) {
                shown.snapTo(1f)
                opened()
            } else {
                var openedCalled = false
                var finished = false
                runOverlayOpen(still) {
                    // The first frame after appearing needs layout and a window resize and is the slowest: wait until it is drawn before starting, so the first frames of the animation are not eaten by it
                    if (shown.value == 0f) repeat(SETTLE_FRAMES) { withFrameNanos { } }
                    openedCalled = true
                    opened()
                    shown.animateTo(1f, tween(CARD_IN_MS, easing = AiraMotion.Decelerate))
                    finished = true
                }
                // When frames stop (the overlay gets no next frame) the above cannot finish: put values in place and call the callback, so the card is not left at a half-open scale and the window state is not stuck at opening (#323)
                if (!finished) shown.snapTo(1f)
                if (!openedCalled) opened()
            }
        } else {
            runOverlayClose(still) {
                shown.animateTo(0f, tween(CARD_OUT_MS, easing = FastOutLinearInEasing))
                // Let the fully invisible frame draw first, then swap content and move the window, so no frame of a half-transparent card is left
                withFrameNanos { }
            }
            // Even if animation frames stop, a middle frame must never stay on screen forever; the finish callback swaps content and restores the window state.
            if (!still) shown.snapTo(0f)
            closed()
        }
    }
    Box(
        Modifier.graphicsLayer {
            val v = shown.value
            val scale = CARD_FROM_SCALE + (1f - CARD_FROM_SCALE) * v
            scaleX = scale
            scaleY = scale
            // Alpha moves faster than scale: clearly visible as soon as it appears, and on close it fades out last
            alpha = (v * 2f).coerceAtMost(1f)
            transformOrigin = from(size)
        },
    ) { content() }
}

/**
 * Wait for the close animation and the last frame, but it must also finish when the overlay gets no later frames. The wait follows the system animation speed;
 * a huge slow-motion multiplier counts as at most ten times, so the window state does not stay at closing indefinitely.
 */
internal suspend fun runOverlayClose(reduceMotion: Boolean, animate: suspend () -> Unit) {
    if (reduceMotion) return
    val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor
        ?.takeIf { it.isFinite() && it > 0f }?.coerceAtMost(10f) ?: 1f
    withTimeoutOrNull((CARD_OUT_MS * scale).toLong() + CLOSE_GRACE_MS) { animate() }
}

/**
 * Wait for the expand animation to finish, but it must also land in place when the overlay gets no later frames: the same shape as close ([runOverlayClose]), and after a frame-stop timeout the caller
 * puts values in place and calls the expand callback. The wait follows the system animation speed; a huge slow-motion multiplier counts as at most ten times, so the time stuck in a middle scale is not unbounded.
 */
internal suspend fun runOverlayOpen(reduceMotion: Boolean, animate: suspend () -> Unit) {
    if (reduceMotion) return
    val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor
        ?.takeIf { it.isFinite() && it > 0f }?.coerceAtMost(10f) ?: 1f
    withTimeoutOrNull((CARD_IN_MS * scale).toLong() + OPEN_GRACE_MS) { animate() }
}

private const val CARD_IN_MS = 240
private const val CARD_OUT_MS = 180
private const val CLOSE_GRACE_MS = 500L
private const val OPEN_GRACE_MS = 500L
private const val CARD_FROM_SCALE = 0.6f
private const val SETTLE_FRAMES = 2

/** The current scale level of the card: loaded by [CapsuleController] from the settings flow (the scaling itself works by swapping [LocalDensity], see [Density.zoomed]). */
val LocalCapsuleCardScale = staticCompositionLocalOf { CapsuleCardScale.DEFAULT }

/** Card scaling: dp and sp scale up in proportion (which component takes effect follows the measured results of CapsuleCardScaleDensityTest). */
internal fun Density.zoomed(factor: Float): Density = Density(density * factor, fontScale * factor)

@Composable
internal fun cardWidth() = LocalCapsuleCardScale.current.width(LocalConfiguration.current.screenWidthDp)

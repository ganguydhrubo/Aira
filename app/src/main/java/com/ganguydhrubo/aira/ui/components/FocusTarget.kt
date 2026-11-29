package com.ganguydhrubo.aira.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import kotlinx.coroutines.delay

/** A request to locate something within a page: [id] is the item identifier agreed by the caller (see `SettingsFocusKey` in settings), and [nonce] makes tapping the same item again trigger it once more. */
data class FocusTarget(val id: String, val nonce: Long)

/**
 * Coordinates locating and highlighting for "jump to an item on a page" (currently used by settings search): [request] is written before the jump,
 * and consumed through [consume] once the target row has really entered composition and taken over the animation, so it is not cleared too early while not yet loaded (such as an asynchronously read block).
 */
class FocusTargetHost {
    var current by mutableStateOf<FocusTarget?>(null)
        private set
    private var seq = 0L

    fun request(id: String) {
        current = FocusTarget(id, ++seq)
    }

    fun clear() {
        current = null
    }

    fun consume(target: FocusTarget) {
        if (current == target) current = null
    }
}

val LocalFocusTarget = staticCompositionLocalOf<FocusTargetHost?> { null }

/**
 * Marks a row or a group of settings as locatable by search: when the current [LocalFocusTarget] points at [id],
 * it first scrolls itself into view (leaving a little space above and below so it does not touch the edge), then fades in a highlight in the accent color and slowly fades it out.
 * Attach it to a row or inner container inside a card, not to the outer layer of a `GroupCard` with a solid background, otherwise the card color covers it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.focusHighlightTarget(id: String): Modifier {
    val host = LocalFocusTarget.current ?: return this
    val pending = host.current?.takeIf { it.id == id }
    var activeNonce by remember { mutableLongStateOf(0L) }
    LaunchedEffect(pending) {
        if (pending != null) {
            // Record the nonce before consuming: do not share one LaunchedEffect keyed on pending with the animation, otherwise the animation is cancelled right after consumption
            activeNonce = pending.nonce
            host.consume(pending)
        }
    }
    val highlight = remember { Animatable(0f) }
    val requester = remember { BringIntoViewRequester() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val reduceMotion = AiraTheme.reduceMotion
    LaunchedEffect(activeNonce) {
        if (activeNonce == 0L) return@LaunchedEffect
        // Wait two frames, so the first measurement and cards whose footnote expands one frame later in the simple list are all laid out before scrolling
        withFrameNanos { }
        withFrameNanos { }
        val padPx = with(density) { 72.dp.toPx() }
        val rect = if (size.width > 0 && size.height > 0) {
            Rect(0f, -padPx, size.width.toFloat(), size.height.toFloat() + padPx)
        } else null
        requester.bringIntoView(rect)
        if (reduceMotion) {
            // System has animations off: light up directly, and switch off directly after the hold, with no fade in or out
            highlight.snapTo(1f)
            delay(650L)
            highlight.snapTo(0f)
        } else {
            highlight.snapTo(0f)
            highlight.animateTo(1f, tween(durationMillis = 180, easing = FastOutSlowInEasing))
            delay(650L)
            highlight.animateTo(0f, tween(durationMillis = 600, easing = FastOutSlowInEasing))
        }
    }
    val colors = AiraTheme.colors
    val peakAlpha = if (colors.isDark) 0.28f else 0.16f
    return this
        .onSizeChanged { size = it }
        .bringIntoViewRequester(requester)
        .drawBehind {
            val a = highlight.value
            if (a > 0f) drawRect(colors.accent.copy(alpha = peakAlpha * a))
        }
}

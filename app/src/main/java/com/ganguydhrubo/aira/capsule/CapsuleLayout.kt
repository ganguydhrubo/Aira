package com.ganguydhrubo.aira.capsule

import android.animation.ValueAnimator
import android.view.Gravity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.graphics.Rect
import com.ganguydhrubo.aira.cap.phone.a11y.OverlayPlacement
import com.ganguydhrubo.aira.ui.theme.animationsOff
import com.ganguydhrubo.aira.capsule.CapsuleController.Companion.EDGE_MARGIN_DP
import com.ganguydhrubo.aira.capsule.CapsuleController.Companion.TOP_GAP_DP
import com.ganguydhrubo.aira.capsule.CapsuleController.Companion.PILL_DP
import com.ganguydhrubo.aira.capsule.CapsuleController.Companion.BALL_DP
import com.ganguydhrubo.aira.capsule.CapsuleController.Companion.SLIVER_DP
import com.ganguydhrubo.aira.capsule.CapsuleController.Companion.BAR_DP
import com.ganguydhrubo.aira.capsule.CapsuleController.Companion.SNAP_MS

// Capsule: position calculation, dragging and snapping to the edge
/** The range where things can be placed; when [ime] is true it keeps clear of the keyboard ([at], the default is the top of the keyboard right now). */
internal fun CapsuleController.area(ime: Boolean = true, at: Int? = imeTop): DockArea? = windowOn?.overlays()?.area()?.let {
    val room = room()
    DockArea.of(it, margin = dp(EDGE_MARGIN_DP), gap = dp(TOP_GAP_DP), room = room)
        .let { a -> if (ime) a.above(at, dp(TOP_GAP_DP), room) else a }
}

/** The range used by the card: it keeps clear of the tallest the keyboard gets in this round; when the pinyin candidate row appears and goes away the card does not change height or move up and down. */
internal fun CapsuleController.cardArea(): DockArea? = area(at = cardImeTop)

internal fun CapsuleController.room() = dp(CapsuleShadowRoom.value.toInt())

internal fun CapsuleController.isBar() = view?.kind == CapsuleKind.HandedOver

/**
 * Places the window by the saved position: the capsule sticks to the saved side, the "you handle it" strip is at the top center, the card is horizontally centered with its top edge by the saved ratio;
 * if it does not fit or the keyboard covers it, it moves up (and the maximum height of the card gets shorter at the same time). When the card changes height (a different card, or the content changed) the window follows and is placed again, with the top edge staying put.
 */
internal fun CapsuleController.place() {
    val w = window ?: return
    if (dragging || snap?.isRunning == true) return
    val a = area() ?: return
    placeCard()
    val h = w.height.coerceAtLeast(dp(PILL_DP))
    if (isBar()) {
        placedY = CapsuleDocking.fitY(CapsuleDocking.y(barFraction, a, dp(BAR_DP)), a, h)
        w.place(OverlayPlacement(Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, placedY))
        return
    }
    // While the card is expanded this window is empty, and it still stays at the edge: when collapsed, the dot comes out in the same place
    val d = dock
    // The keyboard covers the original position: the capsule and the card both move above it, and return to the original place after collapsing
    val base = area(ime = false) ?: a
    val natural = CapsuleDocking.fitY(CapsuleDocking.y(d.fraction, base, dp(PILL_DP)), base, h)
    placedY = CapsuleDocking.fitY(natural, a, h)
    val side = if (d.side == DockSide.Left) Gravity.LEFT else Gravity.RIGHT
    // When hidden the window is still as big as a dot, and the whole thing moves off screen leaving only the half circle (see [CapsuleEdge.tuckedOffset]): the window size does not change when the state changes.
    // [tuckPending]: the collapse animation has just finished and the content is a dot that has faded out; the window has already moved first, and the half circle is switched in on the next frame
    val offset = if (edgeHidden || tuckPending) CapsuleEdge.tuckedOffset(d.side, a, room(), dp(BALL_DP - SLIVER_DP))
        else CapsuleDocking.edgeOffset(d.side, a)
    w.place(OverlayPlacement(Gravity.TOP or side, offset, placedY))
}

/**
 * Places the card window: horizontally centered, top edge by the saved ratio. The maximum height of the card is decided by the screen and the keyboard, the content re-lays out when it changes, and when the window changes size it is placed again.
 * The keyboard is counted at its tallest this round ([cardArea]): while typing, the candidate row appearing and going away does not make the card change height or move up and down.
 * Right after expanding, while the window is still empty, it is first placed by the height the card will have (a conversation card has a fixed height; a task card is as tall as its content, counted first by the shortest), so it does not need to move again when the content appears.
 */
internal fun CapsuleController.placeCard() {
    val w = cardWindow ?: return
    val c = card ?: return
    val a = cardArea() ?: return
    windowOn?.overlays()?.area()?.let { cardHeight = CardDocking.maxHeight(it.height, a, room()) }
    val base = area(ime = false) ?: a
    val expected = if (c is CardView.Chat) cardHeight + 2 * room() else dp(PILL_DP)
    cardY = CardDocking.y(cardFraction, base, a, cardFull(base), maxOf(w.height, expected))
    cardTop = cardY
    w.place(OverlayPlacement(Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, cardY))
}

/** The window height (including the shadow edge) of the tallest card (the conversation card) in the range [base] that does not keep clear of the keyboard: the ratio of the top edge of the card is computed from it. */
internal fun CapsuleController.cardFull(base: DockArea): Int =
    CardDocking.maxHeight(windowOn?.overlays()?.area()?.height ?: 0, base, room()) + 2 * room()

/**
 * Where it can be dragged: the capsule and the strip can be dragged all over; the card can only be dragged by pressing on the title bar (sliding up and down in the middle is scrolling), and not while the picture is enlarged.
 * The dot and the capsule can also be long-pressed to talk (the strip cannot; nor can they when voice input is set to off, and then a long press is still a tap).
 */
internal fun CapsuleController.applyDrag() {
    window?.draggable(drag)
    val talkable = canTalk()
    // It becomes unable to talk while talking (for example the App is handed to you at that moment and the capsule changes to the strip): this segment is dropped and not sent, because the user has no chance to release and pick a landing spot
    if (!talkable && talk.active) talk.abort()
    window?.holdable(talkHold.takeIf { talkable }, CapsuleTalk.HOLD_MS)
    cardWindow?.draggable(cardDrag, cardHandle.takeIf { !zoomed } ?: Rect())
}

/** The card reports the position of the title bar. */
internal fun CapsuleController.onHandle(r: Rect) {
    if (r == cardHandle) return
    cardHandle = r
    applyDrag()
}

/** Slides to the edge after release; with animations off it is placed directly. */
internal fun CapsuleController.snapTo(fromX: Int, y: Int, toX: Int) {
    val w = window ?: return
    placedY = y
    if (animationsOff(context) || fromX == toX) {
        place()
        return
    }
    snap = ValueAnimator.ofInt(fromX, toX).setDuration(SNAP_MS).apply {
        addUpdateListener { w.place(OverlayPlacement(Gravity.TOP or Gravity.LEFT, it.animatedValue as Int, y)) }
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                snap = null
                place()
            }
        })
        start()
    }
}

/** Replaces dragging for screen readers: switches to the other side. */
internal fun CapsuleController.swapSide() {
    resetTaps()
    dock = dock.copy(side = if (dock.side == DockSide.Left) DockSide.Right else DockSide.Left)
    flags.setCapsuleDock(dock)
    place()
}

package com.ganguydhrubo.aira.capsule

import com.ganguydhrubo.aira.cap.phone.a11y.OverlayArea
import kotlin.math.roundToInt

enum class DockSide { Left, Right }

/** Where the capsule rests: [side] is the edge it clings to, [fraction] is its height within the allowed range (0 top, 1 bottom). Stored as a fraction so it returns to the same spot after rotation. */
data class CapsuleDock(val side: DockSide = DockSide.Right, val fraction: Float = 0f)

/**
 * The range the capsule window can occupy, all in window coordinates (pixels, the window includes the shadow margin): when docked the window left is at [left] or its right is at [right];
 * top and bottom lie between [top]..[bottom] (clear of status bar, notch and bottom gesture bar). While dragging, left and right can go all the way to [edgeLeft]..[edgeRight]
 * (so the visible capsule touches the screen edge).
 */
data class DockArea(
    val width: Int, val left: Int, val top: Int, val right: Int, val bottom: Int,
    val edgeLeft: Int, val edgeRight: Int,
) {
    /**
     * When the keyboard is up (its top at [imeTop], screen coordinates) the allowed range is pulled above it, leaving [gap] for the visible part; [room] is the shadow margin.
     * When it is not up ([imeTop] is null) nothing changes.
     */
    fun above(imeTop: Int?, gap: Int, room: Int): DockArea =
        if (imeTop == null) this else copy(bottom = minOf(bottom, imeTop - gap + room).coerceAtLeast(top))

    companion object {
        /**
         * Computed from the screen and system bars: when docked the visible capsule is [margin] from the left and right screen edges and [gap] from the status bar and bottom gesture bar;
         * [room] is the ring of margin in the window kept for the shadow.
         */
        fun of(area: OverlayArea, margin: Int, gap: Int, room: Int) = DockArea(
            width = area.width,
            left = area.insetLeft + margin - room,
            top = area.insetTop + gap - room,
            right = area.width - area.insetRight - margin + room,
            bottom = area.height - area.insetBottom - gap + room,
            edgeLeft = area.insetLeft - room,
            edgeRight = area.width - area.insetRight + room,
        )
    }
}

/** Algorithms for dragging, snapping to an edge and placing by height fraction (pure functions, pixels). */
object CapsuleDocking {
    /** Top of a window of height [h] when placed at [fraction]. */
    fun y(fraction: Float, area: DockArea, h: Int): Int = area.top + (fraction.coerceIn(0f, 1f) * range(area, h)).roundToInt()

    /**
     * The top used to place the card while the keyboard is up: the smaller the top, the taller the keyboard (an extra candidate or toolbar row).
     * When it grows, follow at once so the card bottom is never covered by the keyboard; when it shrinks, follow only if it dropped by more than [jump] in one go (such as switching to an emoji panel),
     * so one candidate row more or less is ignored and the card does not keep growing and shrinking. Cleared when the keyboard closes ([top] is null) and recorded afresh next time.
     */
    fun tallestImeTop(seen: Int?, top: Int?, jump: Int): Int? = when {
        top == null -> null
        seen == null -> top
        top <= seen -> top
        top - seen > jump -> top
        else -> seen
    }

    /** Height fraction when the top is at [y]. */
    fun fraction(y: Int, area: DockArea, h: Int): Float {
        val r = range(area, h)
        return if (r == 0) 0f else ((y - area.top).toFloat() / r).coerceIn(0f, 1f)
    }

    /** For a window of height [h] (the card is taller than the capsule) that does not fit when placed down from [y], shift it up, never past the status bar or the bottom. */
    fun fitY(y: Int, area: DockArea, h: Int): Int = y.coerceIn(area.top, maxOf(area.top, area.bottom - h))

    /** Window left while dragging: the visible capsule can reach the screen edge at most. */
    fun dragX(x: Int, area: DockArea, w: Int): Int = x.coerceIn(area.edgeLeft, maxOf(area.edgeLeft, area.edgeRight - w))

    /** Window left when docked to [side]. */
    fun dockedX(side: DockSide, area: DockArea, w: Int): Int = if (side == DockSide.Left) area.left else area.right - w

    /**
     * Where a capsule dragged out of the edge half-circle starts: the visible one sits against the straight edge where the half-circle was, and the extra width all grows toward the screen interior,
     * so dragging does not jump first. [w] is the window width of one capsule (including the shadow margin).
     */
    fun tuckedX(side: DockSide, area: DockArea, w: Int): Int = if (side == DockSide.Left) area.edgeLeft else area.edgeRight - w

    /** Distance from the edge when docked to [side] (the x when the window is aligned by its left or right edge). */
    fun edgeOffset(side: DockSide, area: DockArea): Int = if (side == DockSide.Left) area.left else area.width - area.right

    /**
     * On release: [x] is the window left, [y] is the window top. If the midline is in the left half of the screen it docks left, otherwise right.
     * The height fraction is always recorded against [fractionArea], the range without keyboard avoidance; [area] is the range actually draggable now (possibly already pulled above the keyboard).
     * So when later place calls restore from the full area, they first get exactly this release height and then clamp to the current keyboard range, with no second offset.
     */
    fun release(x: Int, y: Int, w: Int, h: Int, area: DockArea, fractionArea: DockArea = area): CapsuleDock {
        val side = if (x + w / 2 < area.width / 2) DockSide.Left else DockSide.Right
        return CapsuleDock(side, fraction(fitY(y, area, h), fractionArea, h))
    }

    private fun range(area: DockArea, h: Int) = maxOf(0, area.bottom - area.top - h)
}

/**
 * Where the expanded card sits and how tall it is (pure functions, pixels): the card is wide, centred horizontally and dragged only vertically. A chat card is always [maxHeight] tall; a task card follows its content height,
 * at most [maxHeight] too, and scrolls inside beyond that. The position is recorded by the card top: the fraction of the top within the allowed range ([release]), stored separately from the capsule.
 * The range for the top is computed for the tallest card (window height [full], i.e. [maxHeight] plus the top and bottom shadow margins), so cards of different heights align at the same fractional top;
 * when switching cards the top stays put and the card grows or shrinks downward; when it does not fit below (bottom gesture bar, keyboard) it shifts up just enough to fit. After rotation it is placed back by fraction.
 */
object CardDocking {
    /** Maximum card height as a fraction of the screen height. */
    const val SHARE = 0.58f
    /** Card top fraction when nothing was recorded: the tallest card sits in the middle of the allowed range. */
    const val DEFAULT_FRACTION = 0.5f

    /**
     * How tall the visible card is at most (a chat card is exactly this tall): [SHARE] of the screen height [screenHeight], but no more than fits in [area]
     * (shadow margin [room] left at top and bottom); when the keyboard is up [area] is already pulled above it, so the card gets shorter, the middle part shrinks and the input box stays visible.
     */
    fun maxHeight(screenHeight: Int, area: DockArea, room: Int): Int =
        minOf((screenHeight * SHARE).roundToInt(), area.bottom - area.top - 2 * room).coerceAtLeast(0)

    /**
     * Top of a card window of height [h] placed at fraction [fraction]: first fix the top in the keyboard-free range [base] using the tallest card (window height [full]),
     * then move it into the current range [area] (shift up if it does not fit below).
     */
    fun y(fraction: Float, base: DockArea, area: DockArea, full: Int, h: Int): Int =
        CapsuleDocking.fitY(base.top + (fraction.coerceIn(0f, 1f) * topRange(base, full)).roundToInt(), area, h)

    /** Window top while dragging the title bar: the finger moved [dy], the top stays within the range allowed in [base], and the whole card stays within [area]. */
    fun dragY(startY: Int, dy: Float, base: DockArea, area: DockArea, full: Int, h: Int): Int =
        CapsuleDocking.fitY(minOf(startY + dy.roundToInt(), base.top + topRange(base, full)), area, h)

    /** Top fraction recorded on release (computed against the keyboard-free range [base], so it stays put after the keyboard closes). */
    fun release(y: Int, base: DockArea, full: Int): Float {
        val r = topRange(base, full)
        return if (r == 0) 0f else ((y - base.top).toFloat() / r).coerceIn(0f, 1f)
    }

    /** How far the top can move: from the top to the bottom for the tallest card. */
    private fun topRange(base: DockArea, full: Int) = maxOf(0, base.bottom - base.top - full)
}

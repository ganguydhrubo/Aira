package com.ganguydhrubo.aira.core.cap.phone

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Algorithms for wheel pickers (time, date, region and the like that turn notch by notch), independent of how they turn: read values, work out direction and notch count, estimate the height of a notch.
 * The port turns to the target within one tool call by these, so the model need not look notch by notch.
 *
 * "Forward" means the value on the wheel moves later (the item below turns to the middle, numbers usually grow); whether it grows is corrected by the values read back.
 */
object WheelMath {
    private val ONLY_NUMBER = Regex("""^-?\d{1,6}$""")
    private val LEADING_NUMBER = Regex("""^\D{0,3}?(\d{1,6})(?!\d)""")
    private val DIGITS = Regex("""(?<!\d)\d{1,6}(?!\d)""")
    /** Punctuation separating the value from status words ("selected" and so on) and units in an item's text. */
    private val SEPARATORS = Regex("""[,:;|/()\[\]<>·•]+""")

    /** For comparing text: strip whitespace, convert full-width digits to half-width, ignore case. */
    fun normalize(s: String): String = buildString {
        for (c in s.trim()) when {
            c.isWhitespace() -> Unit
            c.code in 0xFF10..0xFF19 -> append('0' + (c.code - 0xFF10))
            else -> append(c.lowercaseChar())
        }
    }

    /**
     * The integer in the displayed text: "09" -> 9, "9 AM" -> 9, "Year 2026" -> 2026, "Week 3" -> 3;
     * accessibility names often carry a status word before or after the value ("Selected, 21", "21 (selected)"); when the whole text has just one number it is that one.
     * When there are several numbers take the first one near the start (null if more than three characters come before it); null when there are no digits.
     */
    fun number(s: String?): Int? {
        val t = s?.let(::normalize)?.ifEmpty { null } ?: return null
        if (ONLY_NUMBER.matches(t)) return t.toIntOrNull()
        DIGITS.findAll(t).toList().singleOrNull()?.let { return it.value.toIntOrNull() }
        return LEADING_NUMBER.find(t)?.groupValues?.get(1)?.toIntOrNull()
    }

    /** The parts split by punctuation (already processed by [normalize]): "Selected, 21" -> [selected, 21]. */
    fun segments(s: String): List<String> = normalize(s).split(SEPARATORS).filter { it.isNotEmpty() }

    /**
     * The value reported to the model: when the name carries a status word keep only the value part ("Selected, 21" -> "21");
     * if no unique part with digits can be cut out keep it as is (for text values do not guess which part is the status word).
     */
    fun clean(label: String?): String? {
        val t = label?.trim()?.ifEmpty { null } ?: return null
        val parts = t.split(SEPARATORS).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return t
        return parts.filter { p -> p.any { it.isDigit() || it.code in 0xFF10..0xFF19 } }.singleOrNull() ?: t
    }

    /** The target is itself a number ("9", "09", full-width digits), not text containing a number. */
    fun numericTarget(target: String): Int? = normalize(target).takeIf(ONLY_NUMBER::matches)?.toIntOrNull()

    /**
     * Whether the wheel's currently shown [shown] is the wanted [target]: when the target is a pure number compare as numbers ("09" is "9", "40 min" is "40",
     * "Selected, 21" is "21"); otherwise the text is the same, or the shown one (or one part split by punctuation) starts or ends with the target ("New York City" for "New York").
     */
    fun matches(shown: String?, target: String): Boolean {
        val s = shown?.let(::normalize)?.ifEmpty { null } ?: return false
        val t = normalize(target).ifEmpty { return false }
        numericTarget(target)?.let { return number(s) == it }
        fun affix(x: String) = x == t || x.startsWith(t) || x.endsWith(t)
        return affix(s) || segments(s).any(::affix)
    }

    /**
     * From the items seen top to bottom, estimate the cycle length: among the numbers "going down" happens once (...58 59 00 01...), cycle length = largest before the break - smallest after the break + 1;
     * null if no cycle is visible (all increasing, not numbers, too few).
     */
    fun modulus(visible: List<String>): Int? {
        val n = visible.map { number(it) ?: return null }
        if (n.size < 2) return null
        val drops = (1 until n.size).filter { n[it] < n[it - 1] }
        if (drops.size != 1) return null
        val i = drops.single()
        return (n.subList(0, i).max() - n.subList(i, n.size).min() + 1).takeIf { it >= 2 }
    }

    /** How many notches from [current] to [target] toward the larger side (negative toward the smaller side): when the cycle length [modulus] is known take the nearer side. */
    fun distance(current: Int, target: Int, modulus: Int?): Int {
        val d = target - current
        if (modulus == null || modulus < 2) return d
        val m = ((d % modulus) + modulus) % modulus
        return if (m <= modulus / 2) m else m - modulus
    }

    /** How many notches the number went from [before] to [after] (with a known cycle length 59->0 is +1, not -59); null if not numbers. */
    fun moved(before: String?, after: String?, modulus: Int?): Int? {
        val b = number(before) ?: return null
        val a = number(after) ?: return null
        return distance(b, a, modulus)
    }

    /** Height of one notch: the median of the center gaps between neighbouring items; null if fewer than two items or the gap is too small. */
    fun itemHeight(centers: List<Int>): Int? {
        val sorted = centers.sorted()
        val gaps = (1 until sorted.size).map { sorted[it] - sorted[it - 1] }.filter { it > 2 }
        if (gaps.isEmpty()) return null
        return gaps.sorted()[gaps.size / 2]
    }

    /**
     * The selected item: if only one item is marked selected ([Item.selected], accessibility isSelected) it is that one; when each item carries its own height,
     * it is the one whose own vertical range covers the center line [centerY] (-1 if none covers it: the middle notch was not reported, do not stand in a neighbour above or below);
     * otherwise find the one on the center line by [selected].
     */
    fun selectedIndex(items: List<Item>, centerY: Int, itemHeight: Int?): Int {
        items.indices.filter { items[it].selected }.singleOrNull()?.let { return it }
        if (items.isNotEmpty() && items.all { it.height > 0 }) {
            return items.indices.filter { abs(items[it].centerY - centerY) * 2 <= items[it].height }
                .minByOrNull { abs(items[it].centerY - centerY) } ?: -1
        }
        return selected(items.map { it.centerY }, centerY, itemHeight)
    }

    /**
     * When the notch on the center line was not reported (some wheels only report the notches above and below) and the two adjacent items above and below are both numbers, the text of the middle notch:
     * if the difference is 2 it is the number in between; if the difference is larger only wraparound is recognised (between 59 and 1 is 0, between 22 and 0 is 23, between 12 and 2 is 1,
     * between 11 and 1 is 12, between 1 and 59 is 0). When a 1-12 hour wheel does not report the 12 notch, above and below are 11 and 1, and it must not be inferred as 0 by "smaller side minus one"
     * (0 is not on this wheel); in reversed order (1 above, 11 below) it is also 12. Written like the item above (unit; zero-padded if the neighbours are zero-padded); null if it cannot be inferred.
     */
    fun between(above: String, below: String): String? {
        val a = number(above) ?: return null
        val b = number(below) ?: return null
        val mid = when {
            abs(b - a) == 2 -> (a + b) / 2
            // 1-12: between 11 and 1 is 12. This must come before "smaller side minus one", otherwise it would be inferred as 0
            (a == 11 && b == 1) || (a == 1 && b == 11) -> 12
            b < a && b <= 2 -> if (b >= 1) b - 1 else a + 1
            a < b && a <= 2 -> if (a >= 1) a - 1 else b + 1
            else -> return null
        }
        if (mid < 0) return null
        val token = DIGITS.find(above.trim())?.value ?: return null
        val other = DIGITS.find(below.trim())?.value.orEmpty()
        // Zero-padded wheel (an item above or below starts with 0, such as 09, 01): pad with zeros to the same width
        val padded = listOf(token, other).any { it.length > 1 && it.startsWith('0') }
        return above.trim().replaceFirst(token, if (padded) mid.toString().padStart(token.length, '0') else mid.toString())
    }

    /**
     * Among the items from top to bottom, the run joined to item [anchor] in one column with similar gaps: titles and buttons above and below the wheel in the same block do not count.
     * The notch height is computed from its gaps to the neighbouring items above and below (taking the smaller). Returned as is when there are fewer than three items or the notch height cannot be estimated.
     */
    fun column(items: List<Item>, anchor: Int): List<Item> {
        if (items.size < 3 || anchor !in items.indices) return items
        val near = listOfNotNull(
            items.getOrNull(anchor - 1)?.let { items[anchor].centerY - it.centerY },
            items.getOrNull(anchor + 1)?.let { it.centerY - items[anchor].centerY },
        ).filter { it > 2 }
        val h = near.minOrNull() ?: return items
        fun even(gap: Int) = gap > h * 0.4 && gap < h * 1.8
        var lo = anchor
        var hi = anchor
        while (lo > 0 && even(items[lo].centerY - items[lo - 1].centerY)) lo--
        while (hi < items.lastIndex && even(items[hi + 1].centerY - items[hi].centerY)) hi++
        return items.subList(lo, hi + 1)
    }

    /** Index of the item on the center line [centerY]: the one whose center is nearest; -1 if farther than most of a notch (none squarely on the center line). */
    fun selected(centers: List<Int>, centerY: Int, itemHeight: Int?): Int {
        val best = centers.indices.minByOrNull { abs(centers[it] - centerY) } ?: return -1
        if (itemHeight != null && abs(centers[best] - centerY) > itemHeight * 0.75) return -1
        return best
    }

    /**
     * How many notches forward to reach it (negative backward): when the target is among the visible items compute by position difference (the one below is forward); when the target and the selected one are both numbers compute by number difference
     * (if a cycle is visible take the nearer side, if not visible now use the earlier [knownModulus]; when [increasingForward] is false forward means smaller);
     * null if neither works (text list, target not in view).
     */
    fun stepsTo(visible: List<String>, selectedIndex: Int, target: String, increasingForward: Boolean = true, knownModulus: Int? = null): Int? {
        if (selectedIndex !in visible.indices) return null
        visible.indexOfFirst { matches(it, target) }.takeIf { it >= 0 }?.let { return it - selectedIndex }
        val t = numericTarget(target) ?: return null
        val cur = number(visible[selectedIndex]) ?: return null
        val d = distance(cur, t, modulus(visible) ?: knownModulus)
        return if (increasingForward) d else -d
    }

    /**
     * The distance to drag to turn [steps] notches (pixels, positive finger up = forward), one notch [itemHeight]; one drag does not exceed [maxDrag], more is split into several.
     * Returns the distance of each drag.
     */
    fun drags(steps: Int, itemHeight: Int, maxDrag: Int): List<Int> {
        if (steps == 0 || itemHeight <= 0) return emptyList()
        val perDrag = (maxDrag / itemHeight).coerceAtLeast(1)
        val sign = if (steps > 0) 1 else -1
        val out = mutableListOf<Int>()
        var left = abs(steps)
        while (left > 0) {
            val n = minOf(left, perDrag)
            out += sign * n * itemHeight
            left -= n
        }
        return out
    }

    /** An item visible in the wheel: text and center (pixels); [selected] accessibility marks it selected; [height] its own height (0 if unknown). */
    data class Item(val text: String, val centerX: Int, val centerY: Int, val selected: Boolean = false, val height: Int = 0)

    /**
     * Whether a vertically scrollable container looks like a wheel, preferring to miss rather than misjudge: three to nine items, every item a short value (at most [MAX_ITEM_CHARS] characters), all different,
     * all at the horizontal center of the container (off by less than 15% of the width), evenly spaced from top to bottom (largest gap under 1.5 times the smallest).
     * Left-aligned short labels like a settings page and chat lists do not look like it.
     */
    fun looksLikeWheel(items: List<Item>, left: Int, right: Int): Boolean {
        if (items.size !in 3..9 || right <= left) return false
        val texts = items.map { normalize(it.text) }
        if (texts.any { it.isEmpty() || it.length > MAX_ITEM_CHARS } || texts.toSet().size != texts.size) return false
        val mid = (left + right) / 2.0
        if (items.any { abs(it.centerX - mid) > (right - left) * 0.15 }) return false
        val ys = items.map { it.centerY }
        if (ys.zipWithNext().any { (a, b) -> b <= a }) return false
        val gaps = ys.zipWithNext { a, b -> b - a }
        return gaps.max() < gaps.min() * 1.5
    }

    private const val MAX_ITEM_CHARS = 8

    /** After dragging [dragged] pixels it actually turned [moved] notches: how tall one notch really is; null if it did not turn. */
    fun calibrated(dragged: Int, moved: Int): Int? =
        if (moved == 0) null else abs((dragged.toDouble() / moved).roundToInt()).takeIf { it > 2 }
}

/**
 * The next step when turning the wheel by accessibility "scroll forward/backward": after each batch the values read back are passed in, and it says which way to scroll how many times, or stop.
 * One scroll does not always turn one notch (a list scrolls a page at a time), so after each batch it is recomputed from the values read back:
 * - Target is a number: direction and count from the number difference; on the first read-back see whether "forward" grows or shrinks; if the value does not move this side is at its end and the target is out of range, stop;
 *   if it crosses the target back and forth several times (more than one notch per scroll, cannot stop exactly) also stop, and leave it to dragging to calibrate.
 * - Target is text: if in view by position difference; if not, scan forward one scroll at a time, reverse at the end, stop when both ends are reached.
 */
class WheelSteps(private val target: String, private val cap: Int = 80, private val burst: Int = 5) {
    sealed interface Step {
        data object Done : Step
        /** Scroll [count] times toward [forward]. */
        data class Act(val forward: Boolean, val count: Int) : Step
        /**
         * Stop: [reason] is at_end (reached the end, target not on this side), not_moving (a cyclic wheel did not move when scrolled), cap (scrolled too many times),
         * overshoot (cannot stop exactly), unknown_value (cannot read the value).
         */
        data class Stop(val reason: String) : Step
    }

    /** How many scrolls so far. */
    var actions: Int = 0
        private set
    private val numeric = WheelMath.numericTarget(target)
    private var increasingForward = true
    private var calibrated = false
    private var modulus: Int? = null
    private var last: String? = null
    private var lastAct: Step.Act? = null
    private var reversals = 0
    private var scanForward = true
    private var scanReversed = false

    /** After the batch just done: the currently selected value [current] and the visible items [visible] (top to bottom). On the first call nothing has been scrolled yet. */
    fun next(current: String?, visible: List<String> = emptyList()): Step {
        if (WheelMath.matches(current, target)) return Step.Done
        if (current == null) return Step.Stop("unknown_value")
        WheelMath.modulus(visible)?.let { modulus = it }
        val prev = lastAct
        val unchanged = prev != null && current == last
        if (actions >= cap) return Step.Stop("cap")
        if (numeric != null && WheelMath.number(current) != null) {
            if (prev != null) {
                // Value did not move: a wheel with a visible cycle has no end, so this scroll had no effect, it is not the end
                if (unchanged) return Step.Stop(if (modulus != null) "not_moving" else "at_end")
                val moved = WheelMath.moved(last, current, modulus)
                if (!calibrated && moved != null && moved != 0) {
                    calibrated = true
                    if ((moved > 0) != prev.forward) increasingForward = false
                }
            }
            val d = WheelMath.distance(WheelMath.number(current)!!, numeric, modulus).let { if (increasingForward) it else -it }
            val forward = d > 0
            val turned = prev != null && forward != prev.forward
            if (turned && ++reversals > 3) return Step.Stop("overshoot")
            // Just crossed the target going back: go one scroll at a time
            val n = if (turned) 1 else minOf(abs(d), burst)
            return act(forward, n.coerceAtMost(cap - actions), current)
        }
        val sel = visible.indexOfFirst { it == current }
        val at = visible.indexOfFirst { WheelMath.matches(it, target) }
        if (sel >= 0 && at >= 0) return act(at > sel, minOf(abs(at - sel), burst, cap - actions), current)
        if (unchanged) {
            if (scanReversed) return Step.Stop("at_end")
            scanReversed = true
            scanForward = !scanForward
        }
        return act(scanForward, 1, current)
    }

    private fun act(forward: Boolean, count: Int, current: String?): Step {
        val a = Step.Act(forward, count.coerceAtLeast(1))
        last = current
        lastAct = a
        actions += a.count
        return a
    }
}

/**
 * The next step when turning a wheel by dragging (one the app draws itself that cannot be accessibility-scrolled): after each drag the column read back is passed in, and it says how many more notches to drag and how, or stop.
 * - Notch count by [WheelMath.stepsTo] (numbers by number difference, with a visible cycle go the nearer side, a cycle length seen before is remembered); on the first turn see whether "drag up"
 *   grows or shrinks, and calibrate the notch height by the notches actually turned.
 * - A drag that does not move the value does not mean the end: it is the end (at_end) only when no cycle is visible and there are no more items toward where it is going; otherwise this drag had no effect,
 *   next time change the speed (drag farther if only one notch away), and [maxStill] drags in a row with no movement report not_moving.
 * - Text list, target not in view: sweep one side by the visible items per pass, reverse at the end, stop when both ends are reached.
 */
class WheelDrags(private val target: String, rowHeight: Int, private val maxMoves: Int = 5, private val maxStill: Int = 3) {
    sealed interface Step {
        data object Done : Step
        /** Drag [steps] notches (positive finger up = forward), distance multiplied by [boost]; [slow] is a slow drag without fling, otherwise a quick swipe. */
        data class Drag(val steps: Int, val boost: Double, val slow: Boolean) : Step
        /** Stop: [reason] is at_end, not_moving, not_reached (turned several rounds without reaching, or by number it should have arrived but the value is not there), unknown_value. */
        data class Stop(val reason: String) : Step
    }

    /** Notch height (pixels): first estimated from the visible items, then calibrated after turning by the notches actually turned. */
    var itemHeight: Int = rowHeight.coerceAtLeast(1)
        private set
    private val numeric = WheelMath.numericTarget(target)
    private var started = false
    private var increasingForward = true
    private var directionKnown = false
    private var modulus: Int? = null
    private var last: String? = null
    private var lastDrag: Step.Drag? = null
    private var lastScanning = false
    private var scanForward = true
    private var scanReversed = false
    private var moves = 0
    private var still = 0

    /**
     * After the drag just done: the items of this column from top to bottom [items], the y of each center [centers], the selected index [selected] (-1 if not found),
     * and the pixels the finger actually moved [dragged] (positive up; on the first call nothing has been dragged yet, pass 0).
     */
    fun next(items: List<String>, selected: Int, centers: List<Int> = emptyList(), dragged: Int = 0): Step {
        val current = items.getOrNull(selected)
        if (WheelMath.matches(current, target)) return Step.Done
        if (items.isEmpty()) return Step.Stop("unknown_value")
        if (!started) {
            started = true
            WheelMath.itemHeight(centers)?.let { itemHeight = it }
        }
        WheelMath.modulus(items)?.let { modulus = it }
        val prev = lastDrag
        if (prev != null) {
            if (current != last) {
                still = 0
                moves++
                val moved = WheelMath.moved(last, current, modulus)
                if (moved != null && moved != 0) {
                    if (!directionKnown && numeric != null) {
                        directionKnown = true
                        if ((moved > 0) != (dragged > 0)) increasingForward = false
                    }
                    WheelMath.calibrated(dragged, moved)?.let { itemHeight = it }
                }
            } else if (atEnd(items, selected, forward = prev.steps > 0)) {
                if (!lastScanning || scanReversed) return Step.Stop("at_end")
                scanReversed = true
                scanForward = !scanForward
            } else {
                still++
            }
        }
        if (still >= maxStill) return Step.Stop("not_moving")
        if (moves >= maxMoves) return Step.Stop("not_reached")
        val planned = WheelMath.stepsTo(items, selected, target, increasingForward, modulus)
        // By number it should have arrived but did not match: this value is not on the wheel (for example looking for 75 in 0-59)
        if (planned == 0) return Step.Stop("not_reached")
        lastScanning = planned == null
        val steps = planned ?: ((items.size - 1).coerceAtLeast(1) * if (scanForward) 1 else -1)
        last = current
        // The last drag had no effect: change the speed and go again; for one notch away drag shorter, then farther (a big drag is not increased, so that if it takes effect at once it does not overturn and spoil the calibration)
        val boost = if (abs(steps) <= 1) 1.0 + BOOST * still else 1.0
        return Step.Drag(steps, boost, slow = still % 2 == 0).also { lastDrag = it }
    }

    /** No cycle visible, and no more items toward where it is going (forward is down). */
    private fun atEnd(items: List<String>, selected: Int, forward: Boolean): Boolean {
        if (modulus != null || items.size < 2 || selected !in items.indices) return false
        return if (forward) selected == items.lastIndex else selected == 0
    }

    private companion object {
        const val BOOST = 0.6
    }
}

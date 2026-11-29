package com.ganguydhrubo.aira.core.cap.web.cdp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import com.ganguydhrubo.aira.core.screen.uistate.Pace
import kotlin.random.Random

/**
 * Pacing of DevTools mouse and keyboard: the mouse moves along a short arc and then presses, holds for a moment and then releases, keys have uneven gaps between them, and the wheel turns notch by notch.
 * All durations and amplitudes have lower and upper limits ([Limits]), so the total duration of one action is bounded. [Instant] adds no pause and no intermediate points
 * (the event sequence is the same as without pacing, for tests and callers that need no pacing).
 */
class InputPacing(private val random: Random?, val limits: Limits = Limits()) {
    /**
     * Lower and upper limits. Durations in milliseconds, distances in CSS pixels.
     * [approachPx]: when the pointer position is unknown, how far from the target it comes from; [bowFraction] / [maxBowPx]: the largest deviation of the path from the straight line (relative to distance / absolute);
     * [maxKeyedChars]: text longer than this is handed to the input field as a whole (like a paste) and no longer typed key by key.
     */
    data class Limits(
        val moveSteps: IntRange = 4..9,
        val moveStepMs: LongRange = 8L..22L,
        val approachPx: IntRange = 60..180,
        val bowFraction: Double = 0.12,
        val maxBowPx: Double = 40.0,
        val dwellMs: LongRange = 40L..120L,
        val pressMs: LongRange = 50L..120L,
        val keyHoldMs: LongRange = 25L..70L,
        val keyGapMs: LongRange = 35L..120L,
        val modifierGapMs: LongRange = 15L..45L,
        val wheelNotchPx: Double = 53.0,
        val maxNotches: Int = 12,
        val wheelGapMs: LongRange = 25L..70L,
        val maxKeyedChars: Int = 30,
    )

    /** Has pacing (is not [Instant]). */
    val paced: Boolean get() = random != null

    fun dwell(): Long = pick(limits.dwellMs)
    fun press(): Long = pick(limits.pressMs)
    fun keyHold(): Long = pick(limits.keyHoldMs)
    fun keyGap(): Long = pick(limits.keyGapMs)
    fun modifierGap(): Long = pick(limits.modifierGapMs)
    fun moveStep(): Long = pick(limits.moveStepMs)
    fun wheelGap(): Long = pick(limits.wheelGapMs)

    private fun pick(r: LongRange): Long = random?.let { Pace.pick(it, r) } ?: 0L

    /** The start point when the pointer position is unknown: somewhere [Limits.approachPx] away around the target (coordinates not below 0). [Instant] means the target itself. */
    fun origin(x: Double, y: Double): Pair<Double, Double> {
        val r = random ?: return x to y
        val dist = Pace.pick(r, limits.approachPx).toDouble()
        val angle = r.nextDouble(0.0, 2 * PI)
        return (x + dist * cos(angle)).coerceAtLeast(0.0) to (y + dist * sin(angle)).coerceAtLeast(0.0)
    }

    /**
     * The intermediate points from [from] to [to] (excluding the start, the last being exactly the end): a quadratic Bezier arc, slow at both ends and fast in the middle.
     * With [Instant] or a distance under 3 pixels there is only the end point.
     */
    fun path(from: Pair<Double, Double>, to: Pair<Double, Double>): List<Pair<Double, Double>> {
        val r = random ?: return listOf(to)
        val (x0, y0) = from
        val (x1, y1) = to
        val dist = hypot(x1 - x0, y1 - y0)
        if (dist < 3.0) return listOf(to)
        val n = Pace.pick(r, limits.moveSteps)
        val c = Pace.control(from, to, Pace.bow(r, dist, limits.bowFraction, limits.maxBowPx))
        return (1..n).map { i -> if (i == n) to else Pace.bezier(from, c, to, Pace.ease(i.toDouble() / n)) }
    }

    /**
     * Splits the scroll distance [distance] (positive is down) into wheel increments notch by notch, which add up to exactly [distance]: each notch [Limits.wheelNotchPx],
     * the last notch is the remainder; when the number of notches exceeds [Limits.maxNotches] it becomes [Limits.maxNotches] notches shared equally (each notch larger, so the total duration is bounded).
     * With [Instant] it is scrolled all at once. 0 gives an empty list.
     */
    fun notches(distance: Double): List<Double> {
        if (distance == 0.0) return emptyList()
        if (random == null) return listOf(distance)
        val sign = if (distance < 0) -1.0 else 1.0
        val total = abs(distance)
        val count = ceil(total / limits.wheelNotchPx - 1e-9).toInt().coerceAtLeast(1)
        if (count > limits.maxNotches) return List(limits.maxNotches) { sign * total / limits.maxNotches }
        return List(count) { i -> sign * if (i < count - 1) limits.wheelNotchPx else total - limits.wheelNotchPx * (count - 1) }
    }

    companion object {
        /** No pause, no intermediate points. */
        val Instant = InputPacing(null)

        /** Pacing like a human hand; [random] can be replaced with a fixed seed (tests). */
        fun human(random: Random = Random.Default, limits: Limits = Limits()) = InputPacing(random, limits)
    }
}

package com.ganguydhrubo.aira.core.cap.phone

import com.ganguydhrubo.aira.core.screen.uistate.DOUBLE_TAP_GAP_MS
import com.ganguydhrubo.aira.core.screen.uistate.Pace
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * Pacing of phone gestures: a pause before the finger lands, the press time of a tap varies in length, the landing point is slightly off the element center (always within the element),
 * a swipe follows a short arc, speeds up and then slows down, and its duration varies around the given value. All durations and amplitudes have lower and upper limits ([Limits]), so the total duration of one action is bounded.
 * [Instant] adds no pause, offset or arc, and the durations are as before (tap [TAP_MS], double-tap gap [DOUBLE_TAP_GAP_MS], swipe a straight line at uniform speed for the given duration).
 */
class GesturePacing(private val random: Random?, val limits: Limits = Limits()) {
    /**
     * Lower and upper limits. Durations in milliseconds, distances in pixels.
     * [approachMs]: the pause before the finger lands; [pressMs]: the press time of a single tap; [doublePressMs] / [doubleGapMs]: the press time of each tap of a double-tap and the gap between the two
     * (the system needs 40-300 ms between the two taps of a double-tap); [jitterFraction] / [maxJitterPx] / [minJitterSpanPx]: when tapping an element the landing point is off center
     * by at most this fraction of the element width (height) and this many pixels, and a direction narrower (shorter) than [minJitterSpanPx] is not offset; [pointJitterPx]: the offset when tapping by coordinates;
     * [durationJitter]: the fraction by which a swipe duration varies up and down; [holdStretch]: a press in place (start and end almost coincide, such as a long press) is only lengthened, never shortened, by at most this fraction;
     * [stillPx]: start and end closer than this count as a press in place; [bowFraction] / [maxBowPx]: the largest deviation of the arc from the straight line;
     * [sampleMs]: the time between adjacent points while the finger moves; [maxPoints]: at most this many points in one stroke;
     * [dragMs]: a swipe at least this long is a slow drag, slowing to a stop at the end without fling on release; a shorter one is a quick swipe whose release speed is [flingEndSpeed] times the average speed
     * (comparable with the release speed of the earlier uniform swipe, so scroll distance is unchanged).
     */
    data class Limits(
        val approachMs: LongRange = 30L..120L,
        val pressMs: LongRange = 50L..120L,
        val doublePressMs: LongRange = 40L..90L,
        val doubleGapMs: LongRange = 80L..140L,
        val jitterFraction: Double = 0.2,
        val maxJitterPx: Int = 12,
        val minJitterSpanPx: Int = 24,
        val pointJitterPx: Int = 3,
        val durationJitter: Double = 0.08,
        val holdStretch: Double = 0.12,
        val stillPx: Double = 3.0,
        val bowFraction: Double = 0.06,
        val maxBowPx: Double = 30.0,
        val sampleMs: LongRange = 8L..16L,
        val maxPoints: Int = 600,
        val dragMs: Long = 800L,
        val flingEndSpeed: ClosedFloatingPointRange<Double> = 0.9..1.0,
    )

    /** One point of a stroke: the finger is at ([x],[y]) at [t] milliseconds after touch-down. */
    data class Point(val x: Double, val y: Double, val t: Long)

    /** One stroke: the points from press to lift (the first t is 0, the last is the time and position of the lift). */
    data class Stroke(val points: List<Point>) {
        val durationMs: Long get() = points.last().t
    }

    /** Has pacing (is not [Instant]). */
    val paced: Boolean get() = random != null

    fun approach(): Long = pick(limits.approachMs, 0L)
    fun press(): Long = pick(limits.pressMs, TAP_MS)
    fun doublePress(): Long = pick(limits.doublePressMs, TAP_MS)
    fun doubleGap(): Long = pick(limits.doubleGapMs, DOUBLE_TAP_GAP_MS)

    private fun pick(r: LongRange, instant: Long): Long = random?.let { Pace.pick(it, r) } ?: instant

    /**
     * Landing point when tapping the element ([left],[top])-([right],[bottom]) (right and bottom exclusive): near the center (rounded like Rect.centerX/centerY),
     * off by no more than [Limits.jitterFraction] of the width (height) and [Limits.maxJitterPx], more often near the center; a narrow direction is not offset. The landing point is always inside the element.
     */
    fun within(left: Int, top: Int, right: Int, bottom: Int): Pair<Int, Int> {
        val cx = (left + right) shr 1
        val cy = (top + bottom) shr 1
        val r = random ?: return cx to cy
        fun reach(span: Int) = if (span < limits.minJitterSpanPx) 0 else minOf((span * limits.jitterFraction).toInt(), limits.maxJitterPx)
        return (cx + offset(r, reach(right - left))).coerceIn(left, maxOf(left, right - 1)) to
            (cy + offset(r, reach(bottom - top))).coerceIn(top, maxOf(top, bottom - 1))
    }

    /** Landing point when tapping by coordinates: within [Limits.pointJitterPx] of the given point (under 1dp, so it does not miss onto another control); coordinates not below 0. */
    fun near(x: Int, y: Int): Pair<Int, Int> {
        val r = random ?: return x to y
        return (x + offset(r, limits.pointJitterPx)).coerceAtLeast(0) to (y + offset(r, limits.pointJitterPx)).coerceAtLeast(0)
    }

    // The sum of two uniform numbers (triangular distribution): more landing near the center, never more than +/-reach
    private fun offset(r: Random, reach: Int): Int =
        if (reach <= 0) 0 else ((r.nextDouble() + r.nextDouble() - 1.0) * reach).roundToInt().coerceIn(-reach, reach)

    /** Duration of a gesture where several fingers move together (points not scheduled through [stroke]): the given value varies by [Limits.durationJitter] up and down. */
    fun duration(durationMs: Long): Long {
        val r = random ?: return durationMs
        return (durationMs * (1 + r.nextDouble(-limits.durationJitter, limits.durationJitter))).roundToLong().coerceAtLeast(1)
    }

    /**
     * One finger stroke of about [durationMs] along [path] (at least two points). Start and end stay unchanged; when [bow] is true a short arc is taken between the two points
     * (only for a two-point path; a multi-point path is drawn by the caller and is followed as is). When [bounds] (width, height) is given all points are clamped inside the screen.
     * When start and end almost coincide it is a press in place: only start and end points, and the duration is only lengthened, never shortened (a long press is still long enough).
     * [Instant]: the points are just [path], time is distributed at uniform speed by path length, and the duration is exactly [durationMs].
     */
    fun stroke(path: List<Pair<Double, Double>>, durationMs: Long, bow: Boolean = false, bounds: Pair<Int, Int>? = null): Stroke {
        require(path.size >= 2) { "a stroke needs at least two points" }
        val total = durationMs.coerceAtLeast(1)
        val r = random ?: return Stroke(uniform(path, total))
        val start = path.first()
        val end = path.last()
        val length = lengthOf(path)
        if (length < limits.stillPx) {
            val hold = (total * (1 + r.nextDouble(0.0, limits.holdStretch))).roundToLong()
            return Stroke(listOf(Point(start.first, start.second, 0), Point(end.first, end.second, hold)))
        }
        val t = (total * (1 + r.nextDouble(-limits.durationJitter, limits.durationJitter))).roundToLong().coerceAtLeast(1)
        val shape = if (bow && path.size == 2) {
            val c = Pace.control(start, end, Pace.bow(r, length, limits.bowFraction, limits.maxBowPx))
            (0..CURVE_SEGMENTS).map { Pace.bezier(start, c, end, it.toDouble() / CURVE_SEGMENTS) }
        } else path
        val endSpeed = if (t >= limits.dragMs) 0.0 else r.nextDouble(limits.flingEndSpeed.start, limits.flingEndSpeed.endInclusive)
        val step = Pace.pick(r, limits.sampleMs).coerceAtLeast(1)
        val n = ceil(t.toDouble() / step).toInt().coerceIn(1, limits.maxPoints - 1)
        val cum = cumulative(shape)
        val points = (0..n).map { i ->
            val tm = if (i == n) t else (t * i.toDouble() / n).roundToLong()
            val (x, y) = when (i) {
                0 -> start
                n -> end
                else -> at(shape, cum, cum.last() * progress(i.toDouble() / n, endSpeed))
            }
            Point(x, y, tm)
        }
        return Stroke(if (bounds == null) points else points.map { it.copy(x = it.x.coerceIn(0.0, bounds.first - 1.0), y = it.y.coerceIn(0.0, bounds.second - 1.0)) })
    }

    companion object {
        /** Press time of a tap without pacing. */
        const val TAP_MS = 50L

        /** The arc is split into this many small segments and then points are taken by time. */
        private const val CURVE_SEGMENTS = 32

        /** No pause, offset or arc. */
        val Instant = GesturePacing(null)

        /** Pacing like a human hand; [random] can be replaced with a fixed seed (tests). */
        fun human(random: Random = Random.Default, limits: Limits = Limits()) = GesturePacing(random, limits)

        /**
         * The fraction of the distance covered when time reaches [u] (0..1): cubic Hermite, starting speed 0 and ending speed [endSpeed] times the average speed (monotonic between 0 and 3).
         * With [endSpeed] 0 it is slow at both ends and fast in the middle, settling before lifting; with 1 the release speed equals uniform speed.
         */
        internal fun progress(u: Double, endSpeed: Double): Double {
            val u2 = u * u
            val u3 = u2 * u
            return (-2 * u3 + 3 * u2) + endSpeed * (u3 - u2)
        }

        private fun lengthOf(path: List<Pair<Double, Double>>): Double = cumulative(path).last()

        private fun cumulative(path: List<Pair<Double, Double>>): DoubleArray {
            val out = DoubleArray(path.size)
            for (i in 1 until path.size) out[i] = out[i - 1] + hypot(path[i].first - path[i - 1].first, path[i].second - path[i - 1].second)
            return out
        }

        /** Position after walking [s] along the polyline. */
        private fun at(path: List<Pair<Double, Double>>, cum: DoubleArray, s: Double): Pair<Double, Double> {
            var i = 1
            while (i < path.size - 1 && cum[i] < s) i++
            val seg = cum[i] - cum[i - 1]
            val f = if (seg <= 0) 1.0 else ((s - cum[i - 1]) / seg).coerceIn(0.0, 1.0)
            val (x0, y0) = path[i - 1]
            val (x1, y1) = path[i]
            return x0 + (x1 - x0) * f to y0 + (y1 - y0) * f
        }

        /** One stroke without pacing: just the given points, time distributed at uniform speed by distance (same as the system moving uniformly along one path). */
        private fun uniform(path: List<Pair<Double, Double>>, total: Long): List<Point> {
            val cum = cumulative(path)
            val length = cum.last()
            return path.mapIndexed { i, (x, y) ->
                val t = when {
                    i == path.lastIndex -> total
                    length <= 0 -> 0L
                    else -> (total * cum[i] / length).roundToLong()
                }
                Point(x, y, t)
            }
        }
    }
}

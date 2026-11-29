package com.ganguydhrubo.aira.core.screen.uistate

import kotlin.math.hypot
import kotlin.math.min
import kotlin.random.Random

/**
 * The pacing primitives shared by the web mouse ([com.ganguydhrubo.aira.core.cap.web.cdp.InputPacing]) and phone gestures ([com.ganguydhrubo.aira.core.cap.phone.GesturePacing]):
 * bounded random values in a range, a slightly curved quadratic Bezier, and an ease that is slow at both ends and fast in the middle.
 */
object Pace {
    /** Pick a random value in [r] (both ends included); when the range has a single value it is that. */
    fun pick(random: Random, r: LongRange): Long = if (r.first >= r.last) r.first else random.nextLong(r.first, r.last + 1)

    /** Pick a random integer in [r] (both ends included). */
    fun pick(random: Random, r: IntRange): Int = if (r.first >= r.last) r.first else random.nextInt(r.first, r.last + 1)

    /** How far the arc deviates from the straight line: no more than [fraction] of the distance and no more than [maxPx]; which side is random (signed). */
    fun bow(random: Random, dist: Double, fraction: Double, maxPx: Double): Double =
        min(dist * fraction, maxPx) * random.nextDouble(-1.0, 1.0)

    /** The control point of a quadratic Bezier: the midpoint of the line from [from] to [to] moved along the normal by [bow]. When the two points coincide it is the midpoint. */
    fun control(from: Pair<Double, Double>, to: Pair<Double, Double>, bow: Double): Pair<Double, Double> {
        val (x0, y0) = from
        val (x1, y1) = to
        val dist = hypot(x1 - x0, y1 - y0)
        if (dist == 0.0) return (x0 + x1) / 2 to (y0 + y1) / 2
        return (x0 + x1) / 2 - (y1 - y0) / dist * bow to (y0 + y1) / 2 + (x1 - x0) / dist * bow
    }

    /** The point of a quadratic Bezier at [t] (0..1). */
    fun bezier(from: Pair<Double, Double>, control: Pair<Double, Double>, to: Pair<Double, Double>, t: Double): Pair<Double, Double> {
        val u = 1 - t
        return (u * u * from.first + 2 * u * t * control.first + t * t * to.first) to
            (u * u * from.second + 2 * u * t * control.second + t * t * to.second)
    }

    /** Slow at both ends and fast in the middle (smoothstep): 0->0, 1->1, speed 0 at both ends. */
    fun ease(t: Double) = t * t * (3 - 2 * t)
}

package com.ganguydhrubo.aira.capsule

/**
 * Single and double taps on the capsule (pure logic; the clock, landing point and input source are given by the caller): a single tap expands the card, a double tap captures the screen into the card preview.
 * A press ([tap]) does not count as a single tap at first: only another tap from the same input source within [slopPx] and within [timeoutMs] is a double tap;
 * if no second tap has arrived when time runs out ([settle]), it is a single tap. A far landing point, a different source or a clock that goes backwards treats this tap as a new first tap.
 */
class DoubleTap(val timeoutMs: Long, private val slopPx: Float) {
    enum class Tap {
        /** The first tap: wait [timeoutMs], then [settle]. */
        First,
        Double,
    }

    private data class Point(val at: Long, val x: Float, val y: Float, val source: Int)

    private var first: Point? = null

    fun tap(now: Long, x: Float, y: Float, source: Int): Tap {
        val previous = first
        val elapsed = previous?.let { now - it.at }
        val samePlace = previous != null && run {
            val dx = x - previous.x
            val dy = y - previous.y
            dx * dx + dy * dy <= slopPx * slopPx
        }
        return if (previous != null && elapsed != null && elapsed in 0..timeoutMs && samePlace && source == previous.source) {
            first = null
            Tap.Double
        } else {
            first = Point(now, x, y, source)
            Tap.First
        }
    }

    /** Time is up after the first tap: if still waiting for the second tap it is a single tap (returns true, only once); returns false if it already became a double tap or time is not up yet. */
    fun settle(now: Long): Boolean {
        val previous = first ?: return false
        if (now - previous.at < timeoutMs) return false
        first = null
        return true
    }

    /** Stop waiting (clear hint, drag, long press, capsule collapsed or changed to another form). */
    fun reset() {
        first = null
    }
}

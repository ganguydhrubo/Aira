package com.ganguydhrubo.aira.chat.ui

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow

/**
 * Gesture physics for the picture-in-picture small window, in pixels and seconds, independent of the UI so it can be tested.
 * On release it projects the landing point from the velocity (like list inertial scrolling slowing to a stop), then finds the nearest corner;
 * settling uses a critically damped spring (damping ratio 1, response 0.4 seconds): no bounce, it carries on from the current velocity, and can be interrupted at any time.
 */
object PipPhysics {
    enum class Corner { TopStart, TopEnd, BottomStart, BottomEnd }

    /**
     * The region where the small window can rest: [width]x[height] is the whole picture, [pipWidth]x[pipHeight] is the current size of the small window;
     * [top]/[bottom] are the heights of the top bar and input box to keep clear of, and [margin] is the distance from the edge.
     */
    data class Bounds(
        val width: Float,
        val height: Float,
        val pipWidth: Float,
        val pipHeight: Float,
        val margin: Float,
        val top: Float,
        val bottom: Float,
    ) {
        /** When there is not enough room (the window is too narrow or too short, for example when the keyboard is up), it prefers the top left over tucking under the top bar. */
        fun position(c: Corner): Pair<Float, Float> {
            val left = margin
            val right = maxOf(left, width - pipWidth - margin)
            val upper = top + margin
            val lower = maxOf(upper, height - pipHeight - bottom - margin)
            return when (c) {
                Corner.TopStart -> left to upper
                Corner.TopEnd -> right to upper
                Corner.BottomStart -> left to lower
                Corner.BottomEnd -> right to lower
            }
        }
    }

    private const val DECELERATION = 0.998f

    /**
     * How far the small window must stay from the top and bottom edges of the screen. [collapsedShare] of 1 is the collapsed small window: it keeps clear of the top bar and input bar ([collapsedTop]/[collapsedBottom]);
     * 0 is the expanded large window: it keeps clear of only the system bars ([safeTop]/[safeBottom]) -- the whole background is already dimmed then, and the top bar and input bar cannot be touched anyway,
     * so the small window can go anywhere on the whole screen, not only in a small band in the middle. In between it interpolates proportionally, moving slowly along while expanding and collapsing.
     */
    fun restingInsets(
        collapsedTop: Float, collapsedBottom: Float,
        safeTop: Float, safeBottom: Float, collapsedShare: Float,
    ): Pair<Float, Float> {
        val s = collapsedShare.coerceIn(0f, 1f)
        fun at(safe: Float, collapsed: Float) = safe + (collapsed - safe) * s
        return at(safeTop, collapsedTop) to at(safeBottom, collapsedBottom)
    }

    /** After flinging with [velocity] (pixels/second), with deceleration where every millisecond decays to 0.998 times, how much farther it finally slides. */
    fun project(velocity: Float): Float = (velocity / 1000f) * DECELERATION / (1f - DECELERATION)

    /** The corner to snap to after release from ([x],[y]) with velocity ([vx],[vy]). */
    fun snapCorner(x: Float, y: Float, vx: Float, vy: Float, bounds: Bounds): Corner {
        val px = x + project(vx)
        val py = y + project(vy)
        return Corner.entries.minBy { c ->
            val (cx, cy) = bounds.position(c)
            hypot(cx - px, cy - py)
        }
    }

    /** State of a one-dimensional spring: position and velocity. */
    data class Motion(val position: Float, val velocity: Float)

    class Spring(response: Float = 0.4f, dampingRatio: Float = 1f) {
        private val stiffness = (2 * PI / response).pow(2).toFloat()
        private val damping = (4 * PI * dampingRatio / response).toFloat()

        /** Advance by [dt] seconds (semi-implicit Euler; a single frame counts at most 32 ms, so it does not diverge when frames drop). */
        fun step(m: Motion, target: Float, dt: Float): Motion {
            val t = dt.coerceIn(0f, MAX_DT)
            val v = m.velocity + (-stiffness * (m.position - target) - damping * m.velocity) * t
            return Motion(m.position + v * t, v)
        }

        fun settled(m: Motion, target: Float) = abs(m.position - target) < REST_DISTANCE && abs(m.velocity) < REST_VELOCITY
    }

    private const val MAX_DT = 0.032f
    private const val REST_DISTANCE = 0.5f
    private const val REST_VELOCITY = 5f
}

package com.ganguydhrubo.aira.voicecall.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** The call ball's forms: connecting = net, normal = ball (quietly rotating slowly), listening/speaking = wave (following the real level), working on a task = orbit. */
enum class VoiceCallShape { Web, Globe, Wave, Orbits }

/** Default dot colours: near ones cyan-white, far ones dark blue, interpolated by projected depth (the call page passes another set by theme). */
private val NearColor = Color(0xFF8EFAFF)
private val FarColor = Color(0xFF123A72)

/** The camera distance (a multiple of the unit sphere radius): the strength of perspective, near large and far small. */
private const val CAMERA = 3.4f

private const val DEFAULT_DOT_RADIUS = 0.023f

/** How far the level must go before the ball changes from ring to wave. */
const val VOICE_WAVE_LEVEL = 0.04f

/**
 * A self-drawn 3D dot ball: a Fibonacci spherical point cloud rotating slowly about the Y axis + a slight X tilt, perspective projection (near large, far small),
 * with depth shading (near cyan-white -> far dark blue). The form fades between four by [shape]: [level] is the real level driving the waveform
 * (0..1, taking the larger of listening and speaking). All the maths is written by ourselves, with no external library; the size is given by the caller (dp parameterised).
 * Frames stop outside the lifecycle: it follows [Lifecycle.State.STARTED], and nothing is drawn for a frame when not visible; when the system turns animation off it is still,
 * and only rises and falls with the level (it does not move by itself).
 */
@Composable
fun VoiceCallBall(
    shape: VoiceCallShape,
    level: Float,
    modifier: Modifier = Modifier,
    dotCount: Int = 340,
    /** The radius of a dot (relative to the ball radius); a small ball needs larger dots to be seen clearly. */
    dotRadius: Float = DEFAULT_DOT_RADIUS,
    near: Color = NearColor,
    far: Color = FarColor,
) {
    val reduceMotion = AiraTheme.reduceMotion
    val ball = remember(dotCount) { DotBall(dotCount) }
    var timeNanos by remember { mutableLongStateOf(0L) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, reduceMotion) {
        if (reduceMotion) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                withFrameNanos { timeNanos = it }
            }
        }
    }
    Canvas(modifier) {
        ball.draw(this, shape, level, if (reduceMotion) 0f else timeNanos / 1e9f, reduceMotion, dotRadius, near, far)
    }
}

/** One dot: its resting position on the sphere, initial azimuth, the orbit it belongs to and the orbit phase. */
private class Dot(val x: Float, val y: Float, val z: Float, val theta: Float, val orbit: Int, val orbitAngle: Float)

/** The point cloud and the per-frame projection calculation; geometry constants are initialised once, and within a frame there is only maths and no allocation. */
private class DotBall(count: Int) {
    private val dots: Array<Dot>
    private val webPairs: IntArray
    private val sx: FloatArray
    private val sy: FloatArray
    private val sr: FloatArray
    private val sd: FloatArray
    private val sz: FloatArray
    private val order: IntArray
    private val weights = FloatArray(VoiceCallShape.entries.size)
    private var lastT = -1f
    private var smoothLevel = 0f

    init {
        val golden = PI.toFloat() * (3f - sqrt(5f))
        dots = Array(count) { i ->
            val y = 1f - 2f * (i + 0.5f) / count
            val r = sqrt(1f - y * y)
            val theta = golden * i
            Dot(
                x = r * cos(theta), y = y, z = r * sin(theta), theta = theta,
                orbit = i % ORBIT_COUNT, orbitAngle = (i / ORBIT_COUNT) * (2f * PI.toFloat()) / (count / ORBIT_COUNT),
            )
        }
        // The edges of the net: pairs of points on the sphere whose chord length is below a threshold, computed once at initialisation
        val pairs = ArrayList<Int>(count * 3)
        for (i in dots.indices) for (j in i + 1 until dots.size) {
            val dx = dots[i].x - dots[j].x
            val dy = dots[i].y - dots[j].y
            val dz = dots[i].z - dots[j].z
            if (dx * dx + dy * dy + dz * dz < WEB_CHORD2) {
                pairs.add(i)
                pairs.add(j)
            }
        }
        webPairs = pairs.toIntArray()
        sx = FloatArray(count)
        sy = FloatArray(count)
        sr = FloatArray(count)
        sd = FloatArray(count)
        sz = FloatArray(count)
        order = IntArray(count) { it }
    }

    /** The tilt and rotation speed of the orbit planes: three tilted orbits, each with its own direction and speed. */
    private val orbitTiltX = floatArrayOf(0.5f, -0.9f, 1.9f)
    private val orbitTiltY = floatArrayOf(0f, 0.7f, -0.5f)
    private val orbitSpeed = floatArrayOf(0.9f, -0.7f, 1.15f)

    fun draw(
        scope: androidx.compose.ui.graphics.drawscope.DrawScope,
        shape: VoiceCallShape,
        level: Float,
        t: Float,
        static: Boolean,
        dotRadius: Float,
        near: Color,
        far: Color,
    ) {
        val radius = scope.size.minDimension / 2f
        val cx = scope.size.width / 2f
        val cy = scope.size.height / 2f
        val dt = if (lastT < 0f || static) 0f else (t - lastT).coerceIn(0f, 0.05f)
        // The form weights fade; when still they go straight into place
        for (k in weights.indices) {
            val target = if (k == shape.ordinal) 1f else 0f
            weights[k] = when {
                lastT < 0f || static -> target
                else -> weights[k] + (target - weights[k]) * (dt * 8f).coerceAtMost(1f)
            }
        }
        lastT = t
        smoothLevel = if (static) level else smoothLevel + (level - smoothLevel) * (dt * 18f).coerceAtMost(1f)

        val angleY = t * 0.45f
        val cosY = cos(angleY)
        val sinY = sin(angleY)
        val cosT = cos(TILT_X)
        val sinT = sin(TILT_X)
        val w = weights
        // The standby ball breathes quietly (very lightly), looking alive without being noisy
        val breath = 1f + 0.02f * w[1] * sin(t * 0.7f)
        val n = dots.size
        for (i in 0 until n) {
            val d = dots[i]
            // The net / ball share the whole sphere surface (the ball rotates quietly and slowly); the wave rises and falls along the radius with the level; the orbit runs along the tilted orbits
            val wave = 1f + WAVE_AMP * smoothLevel * (0.35f + 0.65f * sin(3f * d.theta + t * 3.5f) * sin(2.5f * d.y + t * 2f))
            val orbitAngle = d.orbitAngle + t * orbitSpeed[d.orbit]
            var ox = cos(orbitAngle)
            var oy = 0f
            var oz = sin(orbitAngle)
            // Orbit plane: X tilt and then Y tilt
            var ty = oy * cos(orbitTiltX[d.orbit]) - oz * sin(orbitTiltX[d.orbit])
            var tz = oy * sin(orbitTiltX[d.orbit]) + oz * cos(orbitTiltX[d.orbit])
            oy = ty
            oz = tz
            val tx = ox * cos(orbitTiltY[d.orbit]) + oz * sin(orbitTiltY[d.orbit])
            tz = -ox * sin(orbitTiltY[d.orbit]) + oz * cos(orbitTiltY[d.orbit])
            ox = tx
            oz = tz

            val bx = (w[0] + w[1]) * d.x + w[2] * d.x * wave + w[3] * ox
            val by = (w[0] + w[1]) * d.y + w[2] * d.y * wave + w[3] * oy
            val bz = (w[0] + w[1]) * d.z + w[2] * d.z * wave + w[3] * oz
            // The whole slowly rotates about Y + a light tilt about X
            val rx = bx * cosY + bz * sinY
            val rz1 = -bx * sinY + bz * cosY
            val ry = by * cosT - rz1 * sinT
            val rz = by * sinT + rz1 * cosT
            val persp = CAMERA / (CAMERA - rz)
            sx[i] = cx + rx * radius * persp * BALL_SCALE * breath
            sy[i] = cy + ry * radius * persp * BALL_SCALE * breath
            sr[i] = radius * dotRadius * persp
            sd[i] = ((rz + 1.3f) / 2.6f).coerceIn(0f, 1f)
            sz[i] = rz
        }
        // Far ones are drawn first and near ones cover them; the order between frames is almost never disordered, so insertion sort is close to O(n)
        for (i in 1 until n) {
            val v = order[i]
            val vz = sz[v]
            var j = i - 1
            while (j >= 0 && sz[order[j]] > vz) {
                order[j + 1] = order[j]
                j--
            }
            order[j + 1] = v
        }
        // The net's lines go under the dots
        val webW = w[0]
        if (webW > 0.01f) {
            for (p in 0 until webPairs.size / 2) {
                val a = webPairs[2 * p]
                val b = webPairs[2 * p + 1]
                val depth = (sd[a] + sd[b]) / 2f
                scope.drawLine(
                    lerp(far, near, depth),
                    androidx.compose.ui.geometry.Offset(sx[a], sy[a]),
                    androidx.compose.ui.geometry.Offset(sx[b], sy[b]),
                    strokeWidth = radius * 0.006f,
                    alpha = webW * (0.05f + 0.3f * depth),
                )
            }
        }
        for (k in 0 until n) {
            val i = order[k]
            val depth = sd[i]
            var alpha = 0.38f + 0.62f * depth
            if (webW > 0.01f) alpha *= 1f - webW * (0.3f + 0.3f * sin(t * 2.4f - dots[i].y * 5f))
            scope.drawCircle(lerp(far, near, depth), sr[i], androidx.compose.ui.geometry.Offset(sx[i], sy[i]), alpha = alpha)
        }
    }

    private companion object {
        const val ORBIT_COUNT = 3
        const val WEB_CHORD2 = 0.09f
        const val WAVE_AMP = 0.26f
        const val TILT_X = 0.32f
        const val BALL_SCALE = 0.82f
    }
}

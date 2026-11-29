package com.ganguydhrubo.aira.cap.phone.display

/**
 * The input port of the virtual display's small window in the conversation: the user taps / swipes on the preview picture, converted to virtual display logical coordinates and injected.
 * [fx] / [fy] are 0..1 coordinates relative to the preview picture (top-left 0,0, bottom-right 1,1), converted by the implementation by the virtual display's current logical width and height.
 * Called only when the user turned on "allow me to operate directly in the small window" and the small window is expanded.
 */
interface PipInput {
    /** Taps once at the point (fx, fy) of the preview picture. */
    suspend fun tap(fx: Float, fy: Float)

    /** One finger swipes a stroke along [points] (0..1 coordinates), about [durationMs] milliseconds from press to lift; at least two points. */
    suspend fun swipe(points: List<Pair<Float, Float>>, durationMs: Long)

    /** Presses Back once on the virtual display. */
    suspend fun back()
}

package com.ganguydhrubo.aira.cap.phone.a11y

import com.ganguydhrubo.aira.cap.phone.display.FrameMath

/**
 * What is required of the picture before and after recognising text on screen (OCR). A self-drawn UI sends almost no accessibility events, and "events quiet" does not mean drawing is finished:
 * when recognised just after entering a page or while the keyboard is rising, what is recognised is a transition frame, or the picture has changed by the time recognition finishes and the result has to be dropped.
 *
 * - Before recognising, wait for the picture to settle: two successive frames are close ([FrameMath.differs] is false), waiting at most [STILL_CAP_MS]; if parts keep moving (animated avatars, a cursor) it recognises at the time limit anyway.
 * - If the whole page changed after recognition ([FrameMath.pageChanged]): the text positions no longer match, so recognise again on the new page, at most [ATTEMPTS] times; a partial change does not affect text positions and is used as it is.
 *
 * The clock, waiting and frame fetching are all injected by the caller, to make testing on the JVM easy.
 */
internal object StillFrameRead {
    const val POLL_MS = 120L
    const val STILL_CAP_MS = 1_200L
    const val ATTEMPTS = 2

    /** [recognize] recognises the current frame; when it gives null (no picture) it returns null at once. It also returns null if the whole page changed every time. */
    suspend fun <T : Any> read(now: () -> Long, sleep: suspend (Long) -> Unit, frame: () -> IntArray?, recognize: suspend () -> T?): T? {
        repeat(ATTEMPTS) {
            awaitStill(now, sleep, frame)
            val before = frame()
            val result = recognize() ?: return null
            if (!FrameMath.pageChanged(before, frame())) return result
        }
        return null
    }

    /** Waits until two successive frames are close; returns false if still moving at the time limit. Does not wait when there is no picture. */
    suspend fun awaitStill(now: () -> Long, sleep: suspend (Long) -> Unit, frame: () -> IntArray?): Boolean {
        val deadline = now() + STILL_CAP_MS
        var prev = frame() ?: return true
        while (true) {
            sleep(minOf(POLL_MS, (deadline - now()).coerceAtLeast(0)))
            val cur = frame() ?: return true
            if (!FrameMath.differs(prev, cur)) return true
            if (now() >= deadline) return false
            prev = cur
        }
    }
}

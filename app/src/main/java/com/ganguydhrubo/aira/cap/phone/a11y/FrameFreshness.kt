package com.ganguydhrubo.aira.cap.phone.a11y

/**
 * Freshness of the agent display's picture (for the frame time see [AgentDisplay.lastFrameAt]): the picture handed to the model after launching an app must come from a frame rendered after that launch,
 * comparing the virtual display producer's timestamp with the same-source monotonic clock (nanoseconds) recorded at launch, to avoid letting through an old frame that was queued before the launch and read after it.
 * The waiting budget is timed separately in milliseconds.
 * The clock, waiting and latest frame time are all injected by the caller, to make testing on the JVM easy (same as [StillFrameRead]).
 */
internal object FrameFreshness {
    /** The limit of waiting for the first frame after this launch at the end of launching: the first frame of a cold start and the splash animation are overwhelmingly within it. */
    const val FRAME_WAIT_MS = 1_500L
    const val POLL_MS = 60L

    /** Returns true once a frame later than [since] is reached; returns false if there is still none at [timeoutMs] (or there never was a frame). */
    suspend fun awaitNewFrame(
        now: () -> Long, sleep: suspend (Long) -> Unit, frameAt: () -> Long?, since: Long, timeoutMs: Long = FRAME_WAIT_MS,
    ): Boolean {
        val deadline = now() + timeoutMs
        while (true) {
            if ((frameAt() ?: 0L) > since) return true
            if (now() >= deadline) return false
            sleep(minOf(POLL_MS, deadline - now()))
        }
    }

    /** Whether the existing latest frame can be handed to the model now: [Fresh] can; [Guarded] means there is no new frame yet after launch, and the old frame is not given. */
    fun serve(frameAt: () -> Long?, since: Long?): Serve = when {
        since == null || (frameAt() ?: 0L) > since -> Serve.Fresh
        else -> Serve.Guarded
    }

    enum class Serve { Fresh, Guarded }
}

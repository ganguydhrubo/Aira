package com.ganguydhrubo.aira.voice

/**
 * The generation token of playback requests: each new playback request (begin) voids all earlier generations, and a deliberate stop (invalidate) does the same.
 * The old request's file-write completion callback and the MediaPlayer callbacks (prepared/completion/error/focus) are first compared with [owns],
 * and if they do not match they are simply dropped - across pages or on quick switching an old request does not leak into a new one.
 * Read and written only on the main thread.
 */
internal class PlaybackTickets {
    private var generation = 0L

    /** A new playback request: voids all earlier generations and returns this one's generation. */
    fun begin(): Long = ++generation

    /** A deliberate stop: callbacks already sent and still on the way (such as prepare completion) are all voided. */
    fun invalidate() {
        generation++
    }

    /** Whether [ticket] is the current generation: only then may it change the player state. */
    fun owns(ticket: Long): Boolean = ticket == generation
}

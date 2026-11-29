package com.ganguydhrubo.aira.voice

/**
 * Whether and after how long to reopen when, while held, the recognition service ended a segment but heard no words (no match, no speech, empty result).
 * A normal empty segment (the user pauses for a few seconds) is reopened at once; some services return empty again right after reopening, and when they return empty quickly in a row the reopen is delayed a little,
 * and after too many times it is no longer reopened and finishes with what was heard, so the main thread does not keep spinning in open, error, open. Pure logic, with time given by the caller.
 */
class Restarts {
    sealed interface Decision {
        data class Restart(val delayMs: Long) : Decision
        data object GiveUp : Decision
    }

    private var quick = 0
    private var last = Long.MIN_VALUE

    /** Another empty segment, [now] is the moment (milliseconds, monotonic clock). */
    fun onEmpty(now: Long): Decision {
        quick = if (last != Long.MIN_VALUE && now - last <= WINDOW_MS) quick + 1 else 1
        last = now
        return when {
            quick > MAX_QUICK -> Decision.GiveUp
            quick > QUICK -> Decision.Restart(BACKOFF_MS)
            else -> Decision.Restart(0)
        }
    }

    /** Words were heard: count again. */
    fun onSpeech() {
        quick = 0
        last = Long.MIN_VALUE
    }

    companion object {
        /** Within this long after the previous empty segment counts as "returned empty again quickly". */
        const val WINDOW_MS = 2_000L
        /** After this many quick empties in a row, reopening is delayed a little. */
        const val QUICK = 3
        /** After more than this many quick empties in a row it is no longer reopened. */
        const val MAX_QUICK = 8
        const val BACKOFF_MS = 250L
    }
}

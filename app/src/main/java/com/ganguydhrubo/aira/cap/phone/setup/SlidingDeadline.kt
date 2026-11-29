package com.ganguydhrubo.aira.cap.phone.setup

import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A time limit that can be pushed back: counted from the last [extend] for [lengthMs]. [PairingCoordinator] uses it to decide how long to watch pairing,
 * and each time the user returns to the pairing matter (taps "go to wireless debugging", or leaves the guide page that stopped on the pairing step) it is counted again from then.
 */
internal class SlidingDeadline(private val lengthMs: Long, private val now: () -> Long) {
    @Volatile private var until = 0L

    fun extend() {
        until = now() + lengthMs
    }

    /** Waits for [job] to finish; the time limit can be pushed back while waiting. True when it finished, false when the time limit came first. */
    suspend fun await(job: Job): Boolean {
        while (true) {
            val left = until - now()
            if (left <= 0) return false
            if (withTimeoutOrNull(left) { job.join() } != null) return true
        }
    }
}

package com.ganguydhrubo.aira.core.proactive

/**
 * Catch-up after unlock: notifications still in the shade, taking only those posted after the lock (and after the feature was turned on).
 * Ones posted before the lock were already received live while unlocked; the backlog from before the feature was turned on is never taken.
 */
object CatchUp {
    fun select(active: List<NoticeRecord>, enabledAtMs: Long, lastLockedAtMs: Long): List<NoticeRecord> {
        val since = maxOf(enabledAtMs, lastLockedAtMs)
        return active.filter { it.postedAtMs > since }.sortedBy { it.postedAtMs }
    }
}

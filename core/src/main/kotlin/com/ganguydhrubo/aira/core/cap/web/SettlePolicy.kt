package com.ganguydhrubo.aira.core.cap.web

import kotlinx.coroutines.delay

/**
 * How long to wait after a web action. Waiting for page quiet is as before ([domQuiet] with the old limit [domCapMs]; if the page keeps changing it waits the full limit, without reporting);
 * the network is another condition: it waits further only when requests sent by this action are still in flight ([networkBusy]), at most [netCapMs] in total from the start of the action,
 * and after the requests end it looks once more at page quiet in the remaining time. When the network was idle anyway it waits as long as when there is no network record.
 * Returns whether the network went quiet within the limit (true when it did not wait for the network).
 */
object SettlePolicy {
    suspend fun settle(
        clock: () -> Long,
        domQuiet: suspend (capMs: Long) -> Boolean,
        networkBusy: () -> Boolean,
        domCapMs: Long,
        netCapMs: Long,
        pollMs: Long,
    ): Boolean {
        val deadline = clock() + netCapMs
        domQuiet(domCapMs)
        if (!networkBusy()) return true
        while (networkBusy()) {
            if (clock() >= deadline) return false
            delay(pollMs)
        }
        val left = deadline - clock()
        if (left > 0) domQuiet(minOf(left, domCapMs))
        return true
    }

    /**
     * Before reading a page, waits for the body to stabilise (not just page quiet: with lazy loading and batched rendering the DOM may be quiet for a moment and moving again the next).
     * Every [intervalMs] it samples the body's (length, digest), and [stableIntervals] samples in a row identical to the previous one count as stable;
     * when there is not a single character yet it needs [emptyIntervals] in a row (the page is probably still loading). If still not stable at [capMs] it returns false; when no sample can be taken it also returns false.
     */
    suspend fun contentStable(
        clock: () -> Long,
        sample: suspend () -> Pair<Int, Int>?,
        intervalMs: Long,
        stableIntervals: Int,
        emptyIntervals: Int,
        capMs: Long,
    ): Boolean {
        val deadline = clock() + capMs
        var last = sample() ?: return false
        var same = 0
        while (true) {
            if (clock() + intervalMs > deadline) return false
            delay(intervalMs)
            val now = sample() ?: return false
            same = if (now == last) same + 1 else 0
            last = now
            if (same >= if (now.first == 0) emptyIntervals else stableIntervals) return true
        }
    }
}

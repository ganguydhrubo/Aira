package com.ganguydhrubo.aira.core.action

import com.ganguydhrubo.aira.core.net.UrlHost
import kotlin.random.Random

/**
 * Gaps between outward actions (pure logic, touches no clock or UI): sends and submits recognised by the irreversibility judgement (contacting someone, applying), deletes, orders,
 * when done in a row in the same site or App, are separated by a random length of time, like a person handling them one by one, not clicked in rapid succession.
 * It does not matter whether the page changed in between: the dwell for page changes is managed separately by the web pacing. Phone and web share one scheme because the judgement is the same one.
 *
 * - The first one in a site (App) does not wait;
 * - After that each one is at least a random span from [Limits.firstGapMs] after the previous one; the more done in this window, the more each of the lower and upper bounds grows ([Limits.perActionMs]),
 *   neither exceeding [Limits.maxGapMs];
 * - The gap counts from when the previous one finished, including time spent reading pages and thinking about the next step, and only the shortfall is made up;
 * - Web pages are identified by registrable domain (www.example.com and m.example.com are the same), phones by package name; other sites and Apps count separately.
 *
 * [Off] never waits (for tests and callers that need no pacing).
 */
class OutwardPacing(private val random: Random?, val limits: Limits = Limits()) {
    /** Duration unit is milliseconds. */
    data class Limits(
        /** The gap range between the second and the first. */
        val firstGapMs: LongRange = 8_000L..20_000L,
        /** For each further action afterwards, how much the lower and upper bounds each grow (lower, upper). */
        val perActionMs: Pair<Long, Long> = 500L to 1_000L,
        /** Upper limit of the gap. */
        val maxGapMs: Long = 30_000L,
        /** The time window for counting "how many were done recently". */
        val windowMs: Long = 30 * 60_000L,
    )

    private class Done(val site: String, val atMs: Long, val gapMs: Long)

    private val done = ArrayDeque<Done>()

    /** Has pacing (not [Off]). */
    val paced: Boolean get() = random != null

    /** How long still to wait before the next outward action on [site]: the remainder when not enough time has passed since the last one, otherwise 0. */
    @Synchronized
    fun waitBefore(site: String, nowMs: Long): Long {
        if (random == null) return 0
        prune(nowMs)
        val last = done.lastOrNull { it.site == site } ?: return 0
        return (last.gapMs - (nowMs - last.atMs)).coerceIn(0, limits.maxGapMs)
    }

    /** An outward action was done on [site]: the count of those done in this window decides how long it must be before the next. */
    @Synchronized
    fun noteDone(site: String, nowMs: Long) {
        if (random == null) return
        prune(nowMs)
        val count = done.count { it.site == site } + 1
        done.addLast(Done(site, nowMs, gapAfter(count)))
    }

    /** After [n] times (n >= 1) done, the gap to the next one. */
    private fun gapAfter(n: Int): Long {
        val r = random ?: return 0
        val extra = (n - 1).toLong()
        val lo = (limits.firstGapMs.first + extra * limits.perActionMs.first).coerceAtMost(limits.maxGapMs)
        val hi = (limits.firstGapMs.last + extra * limits.perActionMs.second).coerceAtMost(limits.maxGapMs)
        return if (lo >= hi) hi else r.nextLong(lo, hi + 1)
    }

    private fun prune(nowMs: Long) {
        while (done.isNotEmpty() && nowMs - done.first().atMs > limits.windowMs) done.removeFirst()
    }

    companion object {
        /** Never waits. */
        val Off = OutwardPacing(null)

        /** Pacing like a person handling them one by one; [random] can take a fixed seed (for tests). */
        fun human(random: Random = Random.Default, limits: Limits = Limits()) = OutwardPacing(random, limits)

        /** Which site or App a screen belongs to: a web page ([web] true) by registrable domain, a phone by package name. */
        fun siteOf(packageName: String?, web: Boolean): String? {
            val p = packageName?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
            return if (web) UrlHost.registrable(p) ?: p else p
        }
    }
}

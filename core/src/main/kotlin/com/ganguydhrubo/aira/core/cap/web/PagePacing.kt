package com.ganguydhrubo.aira.core.cap.web

import com.ganguydhrubo.aira.core.net.UrlHost
import kotlin.random.Random
import com.ganguydhrubo.aira.core.screen.uistate.PlacePace

/**
 * Pacing of looking at web pages one after another (pure logic, touches neither the clock nor the page): a person always looks at a page for a while before turning to the next or opening the next item.
 * For each new page of content ([noteLoad]: a new address was opened, or the page pulled in another batch while scrolling down) it decides how long to stay on this page by how many pages of this site were seen recently;
 * before actions that change pages (opening a same-site URL, click, back, scroll down, key press) ask [waitBefore]: if this page has not been stayed on long enough the remaining time is made up.
 *
 * - The first page within a site does not wait (just arrived at this site, the first action goes as usual);
 * - From the second page on, the dwell is picked at random within [Limits.firstDwellMs], and the more seen within the last [Limits.windowMs], the more is added to the lower and upper limits ([Limits.perPageMs]),
 *   never exceeding [Limits.maxDwellMs];
 * - The dwell counts from when that page arrived, and the time the model spends thinking and reading the page is included, only the shortfall is made up;
 * - A site is recognised by its registrable domain (www.example.com and m.example.com are the same); going to another site does not wait, and counting starts from its first page.
 * - When site knowledge says this site limits browsing speed ([PlacePace.CAREFUL]), this site's pages dwell in the range of [careful] (longer).
 * - When a page cap ([Limits.pageCap]) is given, a task may bring at most this many pages from the same site, after which [capReached] is true and the caller no longer changes pages;
 *   by default none is set (hard-stopping to ask a person would keep reading and summarising tasks, and tasks with nobody around, from finishing, and the risk of being blocked is reduced by dwelling);
 *   the count restarts after the user answers ([userAnswered]). The cap only governs browsing: after this task has done an outward action on this site ([outwardDone], such as send or submit),
 *   no cap is set for this site for the rest of the task (bulk contacting and applying must reach the site's own limits), and the dwell stays as before.
 *
 * [Off] never waits and sets no page cap (for tests and callers that need no pacing).
 */
class PagePacing(private val random: Random?, val limits: Limits = Limits(), val careful: Limits = Limits.CAREFUL) {
    /** Durations are in milliseconds. */
    data class Limits(
        /** Dwell range of the second page of a site. */
        val firstDwellMs: LongRange = 4_000L..7_000L,
        /** For each further page, how much is added to the lower and upper limits (lower limit, upper limit). */
        val perPageMs: Pair<Long, Long> = 600L to 1_000L,
        /** Upper limit of the dwell: no matter how many pages, it never exceeds this. */
        val maxDwellMs: Long = 12_000L,
        /** The time window for counting "pages seen recently". */
        val windowMs: Long = 10 * 60_000L,
        /** The most pages one site may bring in one task (between user answers); null means no cap (default). */
        val pageCap: Int? = null,
    ) {
        companion object {
            /** Sites that limit browsing speed: longer dwell on each page. */
            val CAREFUL = Limits(firstDwellMs = 10_000L..16_000L, perPageMs = 600L to 1_000L, maxDwellMs = 30_000L)
        }
    }

    private class Load(val site: String, val atMs: Long, var dwellMs: Long, val limits: Limits)

    private val loads = ArrayDeque<Load>()

    /** In this task (since the user last answered), how many pages each site has brought; not cleared by the time window. */
    private val pages = HashMap<String, Int>()

    /** Sites in which this task did an outward action: the page cap no longer counts for them; a user answer does not clear it either. */
    private val outward = HashSet<String>()

    /** Has pacing (is not [Off]). */
    val paced: Boolean get() = random != null

    /**
     * A new page of content arrived on the site [site] (a host name or a URL both work); returns the dwell fixed for this page.
     * [pace] is what site knowledge says about this site's browsing speed.
     */
    @Synchronized
    fun noteLoad(site: String, nowMs: Long, pace: PlacePace = PlacePace.NORMAL): Long {
        if (random == null) return 0
        val key = key(site) ?: return 0
        prune(nowMs)
        val l = limitsFor(pace)
        val seen = loads.count { it.site == key }
        val dwell = if (seen == 0) 0 else dwellFor(seen + 1, l)
        loads.addLast(Load(key, nowMs, dwell, l))
        pages[key] = (pages[key] ?: 0) + 1
        return dwell
    }

    /** In this task (since the user last answered), how many pages have arrived on [site]. */
    @Synchronized
    fun pagesOn(site: String): Int = key(site)?.let { pages[it] } ?: 0

    /** The page cap by [pace]; null means none. */
    fun capFor(pace: PlacePace): Int? = limitsFor(pace).pageCap

    /** The pages arriving from [site] have hit the cap: stop before changing pages again (look again once the user agrees). Always false for sites with an outward action done ([outwardDone]) and for [Off]. */
    @Synchronized
    fun capReached(site: String, pace: PlacePace = PlacePace.NORMAL): Boolean =
        random != null && key(site)?.let { it in outward } != true && capFor(pace)?.let { pagesOn(site) >= it } == true

    /** This task did an outward action (send, submit) on [site]: for the rest of the time no page cap is set for this site. */
    @Synchronized
    fun outwardDone(site: String) {
        key(site)?.let(outward::add)
    }

    /** The user answered (replied to a follow-up question, handed back a handover): each site's page count starts again. */
    @Synchronized
    fun userAnswered() = pages.clear()

    /**
     * How much longer to wait before an action on [site] that may change pages: the remaining time if the most recent page came from this site and has not been stayed on long enough, otherwise 0.
     * [Off] is always 0.
     */
    @Synchronized
    fun waitBefore(site: String?, nowMs: Long): Long {
        if (random == null) return 0
        val key = site?.let(::key) ?: return 0
        val last = loads.lastOrNull() ?: return 0
        if (last.site != key) return 0
        return (last.dwellMs - (nowMs - last.atMs)).coerceIn(0, last.limits.maxDwellMs)
    }

    /** Enough time has been spent on the most recent page of [site] (the caller finished waiting): actions after this page no longer wait. */
    @Synchronized
    fun served(site: String) {
        val key = key(site) ?: return
        loads.lastOrNull()?.takeIf { it.site == key }?.dwellMs = 0
    }

    private fun limitsFor(pace: PlacePace) = if (pace == PlacePace.CAREFUL) careful else limits

    /** The dwell of page [n] (n >= 2) by [l]. */
    private fun dwellFor(n: Int, l: Limits): Long {
        val r = random ?: return 0
        val extra = (n - 2).toLong()
        val lo = (l.firstDwellMs.first + extra * l.perPageMs.first).coerceAtMost(l.maxDwellMs)
        val hi = (l.firstDwellMs.last + extra * l.perPageMs.second).coerceAtMost(l.maxDwellMs)
        return if (lo >= hi) hi else r.nextLong(lo, hi + 1)
    }

    private fun prune(nowMs: Long) {
        while (loads.isNotEmpty() && nowMs - loads.first().atMs > limits.windowMs) loads.removeFirst()
    }

    private fun key(site: String): String? {
        val host = UrlHost.of(if ("://" in site) site else "https://$site") ?: return null
        return UrlHost.registrable(host) ?: host
    }

    companion object {
        /** Never waits. */
        val Off = PagePacing(null)

        /** Pacing of looking at web pages like a person; [random] can be replaced with a fixed seed (tests). */
        fun human(random: Random = Random.Default, limits: Limits = Limits(), careful: Limits = Limits.CAREFUL) =
            PagePacing(random, limits, careful)
    }
}

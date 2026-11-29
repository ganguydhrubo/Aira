package com.ganguydhrubo.aira.core.cap.web

import com.ganguydhrubo.aira.core.net.UrlHost
import com.ganguydhrubo.aira.core.run.waitOrSteer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import com.ganguydhrubo.aira.core.screen.uistate.DwellInterrupted
import com.ganguydhrubo.aira.core.screen.uistate.IdleScroll
import com.ganguydhrubo.aira.core.screen.uistate.PageLimitReached
import com.ganguydhrubo.aira.core.screen.uistate.PlacePace

/**
 * Dwell within one task by [PagePacing]: the address of the page being looked at ([seen]) is recognised as a new page, and when the page pulls in another batch while scrolling down ([loadedMore])
 * that also counts as a page; before actions that change pages, [before] makes up the time this page has not been stayed on long enough, and how long it stayed is handed to [onWait] (recorded as the wait of this call).
 * [pace] gives, by host name, what site knowledge says about this site's browsing speed.
 * When [idle] is given and the action is not done by screen coordinates (the port was handed in), the page is gently scrolled a few times during the dwell as [idle] arranges ([WebPort.idleScroll]), and how many scrolls are handed to [onIdleScroll].
 * When the pages brought by the same site in this task reach the cap, [before] no longer waits and throws [PageLimitReached]: the caller does not do this action;
 * the cap governs browsing only: an outward action in progress (send, submit, between [outwardStart] and [outwardEnd]) is not blocked,
 * and after this task has done an outward action on this site no cap is set any more.
 * When the user interjects during a dwell ([waitOrSteer]), [before] no longer waits and throws [DwellInterrupted]: the caller likewise does not do this action;
 * the part of this page's dwell not completed does not count as stayed, and is made up as usual before the next page change.
 */
internal class PageDwell(
    private val pacing: PagePacing,
    private val pace: (String) -> PlacePace = { PlacePace.NORMAL },
    private val idle: IdleScroll? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    /** Called after stopping (the argument is how many milliseconds it stopped). */
    var onWait: (Long) -> Unit = {}

    /** Called after gently scrolling the page during the dwell (the argument is how many scrolls). */
    var onIdleScroll: (Int) -> Unit = {}

    /** Called after the page was gently scrolled during the dwell and before the action is to be done (look at the pre-action picture again, so scrolling is not counted as the action's effect). */
    var afterIdle: suspend () -> Unit = {}

    private var lastUrl: String? = null

    private val paces = HashMap<String, PlacePace>()

    val paced: Boolean get() = pacing.paced

    /** Saw the page's current address (the screen read, the result of opening a web page): different from last time (ignoring what is after #) means a new page arrived. */
    @Synchronized
    fun seen(url: String?) {
        val u = url?.substringBefore('#')?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return
        if (u == lastUrl) return
        lastUrl = u
        pacing.noteLoad(u, clock(), paceOf(u))
    }

    /** The address did not change, but the page pulled in another batch of content itself (scrolling down loads more). */
    @Synchronized
    fun loadedMore() {
        lastUrl?.let { pacing.noteLoad(it, clock(), paceOf(it)) }
    }

    /** The user answered: each site's page count starts again. */
    fun userAnswered() = pacing.userAnswered()

    /** The site (registrable domain) of the outward action in progress; null if none. */
    @Volatile private var outwardNow: String? = null

    /** An outward action is to be done on [site] (site host name): this one is not blocked by the page cap. */
    fun outwardStart(site: String) { outwardNow = siteKey(site) }

    /** The outward action finished; when [done] (it succeeded) this site no longer gets a page cap. */
    fun outwardEnd(site: String, done: Boolean) {
        outwardNow = null
        if (done) pacing.outwardDone(site)
    }

    /**
     * Before changing pages: makes up the time this page was not stayed on long enough; [target] is the URL to open (when opening a web page), if not given the site of the current page is used. Returns how long it stayed.
     * When [port] is given (the action is not done by screen coordinates) the page can be gently scrolled a few times during the dwell. With [gate] the page cap is checked first, and when reached [PageLimitReached] is thrown.
     */
    suspend fun before(target: String? = null, port: WebPort? = null, gate: Boolean = true): Long {
        val site = target ?: synchronized(this) { lastUrl } ?: return 0
        val p = paceOf(site)
        if (gate && siteKey(site) != outwardNow && pacing.capReached(site, p)) {
            throw PageLimitReached(hostOf(site), pacing.pagesOn(site), pacing.capFor(p) ?: 0, PageLimitReached.Scope.WEB_PAGES)
        }
        val wait = pacing.waitBefore(site, clock())
        if (wait <= 0) return 0
        if (port != null && idle != null) idleWait(port, idle, wait) else pause(wait)
        pacing.served(site)
        onWait(wait)
        return wait
    }

    /** Stays [ms] milliseconds; if the user interjects it stops staying and throws [DwellInterrupted]. */
    private suspend fun pause(ms: Long) {
        waitOrSteer { sleep(ms) } ?: throw DwellInterrupted()
    }

    /**
     * Stays [wait] milliseconds, gently scrolling a few times in between as [plan] arranges; when the port says this is not a good time to scroll (a dialog, an input field holding focus and so on) it stops scrolling and still stays the full time.
     * When a user interjection cuts the dwell short, the scrolls already made are still reported and the screen the model holds is still marked stale.
     */
    private suspend fun idleWait(port: WebPort, plan: IdleScroll, wait: Long) {
        val start = clock()
        var done = 0
        suspend fun scrolled() { if (done > 0) { onIdleScroll(done); afterIdle() } }
        try {
            for (step in plan.plan(wait)) {
                val left = step.atMs - (clock() - start)
                if (left > 0) pause(left)
                val ok = try { port.idleScroll(step.fraction) } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
                if (!ok) break
                done++
            }
            val rest = wait - (clock() - start)
            if (rest > 0) pause(rest)
        } catch (e: DwellInterrupted) {
            scrolled()
            throw e
        }
        scrolled()
    }

    private fun paceOf(site: String): PlacePace {
        val host = hostOf(site)
        return synchronized(paces) { paces.getOrPut(host) { pace(host) } }
    }

    private fun siteKey(site: String): String { val h = hostOf(site); return UrlHost.registrable(h) ?: h }

    private fun hostOf(site: String): String = UrlHost.of(if ("://" in site) site else "https://$site") ?: site

    /** Before scrolling down, records the responses the page has already received; after scrolling compare with [afterScroll], and new batch data means more was loaded. */
    suspend fun scrollMark(port: WebPort): Set<String>? = if (!paced) null else try {
        port.captures(null, null, false).mapTo(HashSet()) { it.id }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    suspend fun afterScroll(port: WebPort, mark: Set<String>?) {
        mark ?: return
        val fresh = try { port.captures(null, null, false) } catch (e: CancellationException) { throw e } catch (e: Exception) { return }
        if (fresh.any { it.id !in mark && batch(it) }) loadedMore()
    }

    /** A response that looks like a batch of list data: fully received successfully, JSON or text, not too small (small responses such as statistics and heartbeats do not count). */
    private fun batch(c: CapturedResponse): Boolean {
        if (c.state != CapturedResponse.State.DONE || c.status !in 200..299) return false
        val mime = c.mime?.lowercase().orEmpty()
        if ("json" !in mime && !mime.startsWith("text/")) return false
        return (c.size ?: 0) >= MORE_MIN_BYTES
    }

    private companion object {
        /** A response counts as "another batch of content arrived" only if at least this large. */
        const val MORE_MIN_BYTES = 2_048L
    }
}

package com.ganguydhrubo.aira.cap.web

import com.ganguydhrubo.aira.core.cap.web.KEEP_OPEN_HOURS
import com.ganguydhrubo.aira.core.cap.web.KeptPageClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * How the page kept running in the background after the task ends looks from outside: which turn of which conversation it came from ([conversationId], [runId]), that turn's original words [goal],
 * the page's site, address and title, the moment it was kept and the moment it closes automatically when due (wall clock, milliseconds).
 */
data class KeptPage(
    val id: Long,
    val conversationId: String,
    val runId: String?,
    val goal: String,
    val host: String,
    val url: String?,
    val title: String?,
    val keptAt: Long,
    val closesAt: Long,
)

/** Who the task that kept the page is: conversation, run record id, original words. */
data class KeptOrigin(val conversationId: String, val runId: String?, val goal: String)

/**
 * The pure logic of keeping a page (touches no WebView): at most one page globally, keeping a new one first closes the old ([KeptPageClose.Replaced]); at [closesAt][KeptPage.closesAt] [expireIfDue] closes it;
 * on close it releases what it holds ([release]) and reports to [onClosed] (written into that turn of the source conversation). [H] is what really holds the page up (the tab and its display).
 * It remembers the page closed most recently and the reason, so that even when the task's turn has not yet been written into the conversation ([recordFor]) it can be filled in. Time is given by the caller, with a fake clock in tests. Thread safe.
 */
class KeptPageSlot<H>(
    private val clock: () -> Long,
    private val release: (H) -> Unit,
    private val onClosed: (KeptPage, KeptPageClose) -> Unit = { _, _ -> },
    private val ttlMs: Long = KEEP_OPEN_HOURS * HOUR_MS,
) {
    private val _page = MutableStateFlow<KeptPage?>(null)
    /** The page kept now; null if none. */
    val page: StateFlow<KeptPage?> = _page.asStateFlow()

    private var held: H? = null
    private var counter = 0L
    private var lastClosed: Pair<KeptPage, KeptPageClose>? = null

    /** Keeps the page held up by [handle]; when a page is already kept it is closed first. Returns the page newly kept. */
    fun keep(handle: H, origin: KeptOrigin, host: String, url: String?, title: String?): KeptPage {
        close(KeptPageClose.Replaced)
        val now = clock()
        val p = synchronized(this) {
            held = handle
            KeptPage(++counter, origin.conversationId, origin.runId, origin.goal, host, url, title, now, now + ttlMs).also { _page.value = it }
        }
        return p
    }

    /** Closes the kept page; returns false if none is kept. */
    fun close(reason: KeptPageClose): Boolean {
        val (p, h) = synchronized(this) {
            val p = _page.value ?: return false
            val h = held
            held = null
            _page.value = null
            lastClosed = p to reason
            p to h
        }
        h?.let { runCatching { release(it) } }
        onClosed(p, reason)
        return true
    }

    /** Closes it only if the page [id] is still kept (crash and reclaim callbacks may arrive late, so the page kept later must not be closed by mistake). */
    fun closeIf(id: Long, reason: KeptPageClose): Boolean = if (_page.value?.id == id) close(reason) else false

    /** Closes it when time is up ([KeptPageClose.Expired]); returns true if closed. */
    fun expireIfDue(): Boolean {
        val p = _page.value ?: return false
        return if (clock() >= p.closesAt) closeIf(p.id, KeptPageClose.Expired) else false
    }

    /** How long until it closes automatically (milliseconds, not below 0); null if none is kept. */
    fun remainingMs(): Long? = _page.value?.let { (it.closesAt - clock()).coerceAtLeast(0) }

    @Synchronized
    fun handle(): H? = held

    /**
     * The kept page to record for the turn of run [runId]: (site, reason for closing); when still kept the reason is null, and null when this turn kept no page.
     * The turn is written into the conversation only at task wrap-up, and in the meantime the page may already be closed (crashed, pushed out by a newly kept one), which can still be given here.
     */
    @Synchronized
    fun recordFor(runId: String?): Pair<String, String?>? {
        if (runId == null) return null
        _page.value?.takeIf { it.runId == runId }?.let { return it.host to null }
        return lastClosed?.takeIf { it.first.runId == runId }?.let { (p, r) -> p.host to r.wire }
    }

    companion object {
        const val HOUR_MS = 3_600_000L
    }
}

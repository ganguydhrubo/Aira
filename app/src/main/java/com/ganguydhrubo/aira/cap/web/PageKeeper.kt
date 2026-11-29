package com.ganguydhrubo.aira.cap.web

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.ganguydhrubo.aira.core.cap.web.KeptPageClose
import com.ganguydhrubo.aira.core.cap.web.WebUrlPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * The one per process of "the web page kept after the task ends": when a task ends ([WebStack.close]) the page the model marked with web_keep_open is taken out of the task's tab pool
 * and handed here together with the background web display it hangs on: the page stays on the display it had during the task, visible and running as during the task, with no other tricks.
 * At most one page globally ([KeptPageSlot]), closed automatically after [KEEP_OPEN_HOURS][com.ganguydhrubo.aira.core.cap.web.KEEP_OPEN_HOURS] hours;
 * also closed when the system asks to release memory under pressure, when the render process crashes or is reclaimed by the system, when the user closes it, or when another page is kept. On close the tab is destroyed, the display released and cookies flushed to disk,
 * and the reason is handed to [onClosed] (recorded in the turn of the source conversation).
 * The kept page is not in any task's tab pool: later tasks cannot list or close it; it counts toward the total number of tabs shared by tasks (see [TabBudget]), but is not closed to make room.
 * The process is kept up by the task service's foreground notification (see TaskService). Anything that touches WebView is on the main thread; [close] is callable from any thread.
 */
class PageKeeper(
    private val context: Context,
    private val budget: TabBudget,
    clock: () -> Long = System::currentTimeMillis,
) : TabBudget.Member {
    /** The tab holding up the page and the display it is attached to. */
    class Held(val tab: WebTab, val host: WebHost)

    private val main = Handler(Looper.getMainLooper())

    /** After a page is closed (may be called off the main thread): the turn of the source conversation records the reason. Connected by the app. */
    @Volatile var onClosed: (KeptPage, KeptPageClose) -> Unit = { _, _ -> }

    private val slot: KeptPageSlot<Held> = KeptPageSlot(clock, release = ::release, onClosed = { p, r ->
        Log.i(TAG, "kept page ${p.id} closed: ${r.wire}")
        main.removeCallbacks(expiry)
        onClosed(p, r)
    })

    /** The page kept now; null if none. */
    val page: StateFlow<KeptPage?> get() = slot.page

    private val expiry: Runnable = object : Runnable {
        override fun run() {
            if (slot.expireIfDue()) return
            // This timer stops when the system is in deep sleep: every so often check against the wall clock, and close it if it is past due on waking
            slot.remainingMs()?.let { main.postDelayed(this, it.coerceIn(1_000L, CHECK_MS)) }
        }
    }

    private val memory = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            @Suppress("DEPRECATION")
            if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) close(KeptPageClose.Memory)
        }
        override fun onConfigurationChanged(newConfig: Configuration) {}
        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    /** What happens on the kept page: only crashes are handled; popups, downloads and app jumps are never taken (no task is watching it). */
    private inner class Listener(val id: Long) : WebTab.Listener {
        override fun onCrashed(tab: WebTab) {
            // Close outside WebView's own callback
            main.post { slot.closeIf(id, if (tab.reclaimed) KeptPageClose.Memory else KeptPageClose.Crashed) }
        }
    }

    init {
        context.applicationContext.registerComponentCallbacks(memory)
        budget.join(this)
    }

    /**
     * Takes [tab] (already taken out of the task's tab pool) and its display [host], keeping it running in the background; the page kept now, if any, is closed first.
     * Cannot take it when the tab is closed, crashed or the display is closed, and returns null, and the caller destroys it itself. Main thread.
     */
    fun keep(tab: WebTab, host: WebHost, origin: KeptOrigin): KeptPage? {
        check(Looper.myLooper() == Looper.getMainLooper()) { "PageKeeper.keep must run on the main thread" }
        if (tab.destroyed || tab.crashed || host.closed) return null
        val url = tab.view.url
        val site = url?.let(WebUrlPolicy::host) ?: url.orEmpty()
        // Hang it back on its display (at task end it may not be the attached one); the page still thinks it is visible
        host.attach(tab)
        runCatching { WebTab.cookieManager().flush() }
        val p = slot.keep(Held(tab, host), origin, site, url, tab.view.title)
        tab.listener = Listener(p.id)
        main.removeCallbacks(expiry)
        main.postDelayed(expiry, (p.closesAt - p.keptAt).coerceIn(1_000L, CHECK_MS))
        Log.i(TAG, "kept page ${p.id} on $site from conversation ${p.conversationId}")
        return p
    }

    /** Closes the kept page (the user tapped close, a button on the notification, memory pressure and so on); returns false if none is kept. Any thread. */
    fun close(reason: KeptPageClose): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            if (slot.page.value == null) return false
            main.post { slot.close(reason) }
            return true
        }
        return slot.close(reason)
    }

    /** How long until it closes automatically (milliseconds); null if none is kept. */
    fun remainingMs(): Long? = slot.remainingMs()

    /** The kept tab (tests and real-device acceptance look at whether the page is still running); null if none. */
    fun keptTab(): WebTab? = slot.handle()?.tab

    /** The page to be recorded for the turn of run [runId]: (site, reason for closing), see [KeptPageSlot.recordFor]. */
    fun recordFor(runId: String?): Pair<String, String?>? = slot.recordFor(runId)

    /** The live picture of the kept page, one frame every [FRAME_MS] (the same source as picture-in-picture during the task: the latest frame of its display); emits null when there is no picture. */
    fun frames(): Flow<Bitmap?> = flow {
        while (true) {
            emit(slot.handle()?.host?.takeIf { !it.closed }?.latestFrame())
            delay(FRAME_MS)
        }
    }.flowOn(Dispatchers.IO)

    // ---------- Global limit ----------

    override fun tabCount(): Int = if (slot.page.value != null) 1 else 0

    /** The kept page is not closed to make room: the user wants it to stay open. */
    override fun oldestSpare(except: String?): Pair<String, Long>? = null

    override fun evictForBudget(tabId: String) = Unit

    private fun release(h: Held) {
        val run = Runnable {
            runCatching { WebTab.cookieManager().flush() }
            runCatching { h.tab.destroy() }
            runCatching { h.host.close() }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run.run() else main.post(run)
    }

    private companion object {
        const val TAG = "AiraPageKeeper"
        /** How often to check against the wall clock whether it is due. */
        const val CHECK_MS = 60_000L
        const val FRAME_MS = 500L
    }
}

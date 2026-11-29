package com.ganguydhrubo.aira.cap.web

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Log
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewDatabase
import androidx.webkit.WebViewAssetLoader
import com.ganguydhrubo.aira.core.cap.web.TabInfo
import com.ganguydhrubo.aira.core.cap.web.WebUrlPolicy
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.Closeable
import com.ganguydhrubo.aira.core.cap.web.ExternalLink as Link
import com.ganguydhrubo.aira.cap.web.cdp.WebDevtools

/** Things that happen in the tab pool: newly opened, closed (with reason), crashed, blocked app-jump link, reloaded when switched back after memory reclaim. */
sealed interface PoolEvent {
    data class NewTab(val tabId: String, val taskId: String, val fromPopup: Boolean) : PoolEvent
    /**
     * [reason]: closed (closed on purpose), limit (closed the longest-unused when over the limit), task_end (task ended), popup_other_site (a popup wants to go to another site);
     * when a borrowed tab ([WebTabPool.attachExternal]) is given back it is returned, and when it stays in the background at task end ([WebTabPool.release]) it is kept (these two kinds of tab are not closed themselves).
     */
    data class Closed(val tabId: String, val reason: String) : PoolEvent
    data class Crashed(val tabId: String) : PoolEvent
    data class ExternalLink(val tabId: String, val link: Link) : PoolEvent
    data class Reloaded(val tabId: String) : PoolEvent
}

/**
 * Web tab pool: at most [perTask] tabs per task; at most [budget] across all tasks together (one shared limit across tasks);
 * when exceeded it closes this task's longest-unused one, and only when this task has none to close does it close the longest-unused one from other tasks.
 * At any time only the most recently opened or switched-to tab is attached to [host] and drawn, the others keep running in the background (what the page sees is a background tab).
 * A new window popped up by a page opens a new tab in the pool only when the user tapped (a gesture), and only for the same site; links that jump to apps do not jump, and [PoolEvent.ExternalLink] is emitted.
 * Render process crash: destroy that tab, emit [PoolEvent.Crashed], and the next URL open creates a new tab.
 * When system memory is tight, background tabs are closed with only the address kept, and reloaded when switched back; cookies are flushed to disk when the page finishes loading, at task end and when the app goes to the background, so logins are not lost.
 * A borrowed tab ([attachExternal], the one the user is viewing on the browser page): used as the task's current tab but not managed by the pool: not attached to [host] (it is in the user's UI),
 * not counted against the limit, not closed by making room or memory reclaim, and the pool does not take events on it (downloads, popups, login probes are managed by its original owner); closing it or task end only gives it back ([detachExternal]), it is not destroyed.
 *
 * Methods that touch WebView ([open], [switchTo], [close], [closeAll], [list], [onTrimMemory]) are all called on the main thread;
 * [current], [isLive], [crashedTab] may be called from any thread.
 */
class WebTabPool(
    private val context: Context,
    private val host: WebHost,
    private val perTask: Int = 4,
    /** Upper limit of the total number of tabs shared by all tasks; by default the one per process. */
    private val budget: TabBudget = WebOwner.of(context).tabBudget,
    private val assetLoaders: List<WebViewAssetLoader> = emptyList(),
    private val registry: SiteRegistry? = null,
    /** The DevTools session entry of the tabs in the pool; by default the one per process. */
    private val devtools: WebDevtools = WebDevtools.of(context),
) : WebTab.Listener, Closeable, TabBudget.Member {
    /**
     * [background]: a temporary background tab for reading a page, not the current tab, not in the tab list, not counted against the limit, closed once the read is done (see [openBackground]).
     * [external]: a borrowed tab (see [attachExternal]), not counted against the limit, only given back when closed.
     */
    private class Entry(
        val id: String, val taskId: String, var tab: WebTab?, var url: String?, var title: String, var lastUsed: Long,
        val background: Boolean = false, val external: Boolean = false,
    ) {
        /** Ordinary tabs that count toward the per-task and global limits and can be closed to make room. */
        val counted: Boolean get() = !background && !external
    }

    private val entries = LinkedHashMap<String, Entry>()
    private val currentByTask = HashMap<String, String>()
    private val crashedByTask = HashMap<String, String>()
    /** Tabs being handed to the user (handover): the task cannot operate them, and the pool neither closes nor reclaims them. */
    private val locked = HashSet<String>()
    private var counter = 0
    private val main = Handler(Looper.getMainLooper())
    /** Login probes waiting to run for each tab (touched on the main thread). */
    private val loginProbes = HashMap<String, Runnable>()

    private val _events = MutableSharedFlow<PoolEvent>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<PoolEvent> = _events.asSharedFlow()

    private val memory = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) = this@WebTabPool.onTrimMemory(level)
        override fun onConfigurationChanged(newConfig: Configuration) {}
        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = this@WebTabPool.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
    }

    init {
        context.applicationContext.registerComponentCallbacks(memory)
        budget.join(this)
    }

    /** Opens a new tab in the task and switches to it; when [url] is not empty it starts loading (without waiting for the load to finish). */
    fun open(taskId: String, url: String?): WebTab {
        checkMain()
        makeRoom(taskId, keep = null)
        val tab = create(taskId)
        url?.let { u ->
            val refused = WebUrlPolicy.checkNavigable(u)
            if (refused == null) tab.view.loadUrl(u) else Log.w(TAG, "refused to open a non-web address: $refused")
        }
        emit(PoolEvent.NewTab(tab.id, taskId, fromPopup = false))
        return tab
    }

    /**
     * Opens a temporary background tab for reading a page: not switched to, not attached to the host (nobody lays it out, so it is measured once by [width]x[height] so the page has a viewport),
     * not shown in [list], not counted against the per-task and global tab limits (how many at once is limited by the caller), and not closed by making room or memory reclaim. Call [close] when done.
     */
    fun openBackground(taskId: String, width: Int, height: Int): WebTab {
        checkMain()
        val id = synchronized(this) { "t${++counter}" }
        val tab = newTab(id, taskId)
        synchronized(this) { entries[id] = Entry(id, taskId, tab, null, "", budget.tick(), background = true) }
        val w = View.MeasureSpec.makeMeasureSpec(width.coerceAtLeast(1), View.MeasureSpec.EXACTLY)
        val h = View.MeasureSpec.makeMeasureSpec(height.coerceAtLeast(1), View.MeasureSpec.EXACTLY)
        tab.view.measure(w, h)
        tab.view.layout(0, 0, width, height)
        return tab
    }

    @Synchronized
    fun current(taskId: String): WebTab? = currentByTask[taskId]?.let { entries[it]?.tab }

    /**
     * Lends a tab not managed by the pool (the one the user is viewing on the browser page) to task [taskId] as its current tab: afterwards the web tools read it and act on it,
     * like tabs in the pool. Not attached to [host], not counted against the limit, its listeners are not taken over; if the same tab is already borrowed it only switches to it.
     * A closed or crashed tab, or one whose id clashes with a tab in the pool, cannot be borrowed and returns false. Main thread.
     */
    fun attachExternal(taskId: String, tab: WebTab): Boolean {
        checkMain()
        if (tab.destroyed || tab.crashed) return false
        val entry = synchronized(this) {
            val existing = entries[tab.id]
            if (existing != null && (!existing.external || existing.tab !== tab || existing.taskId != taskId)) return false
            existing ?: Entry(tab.id, taskId, tab, tab.view.url, tab.view.title.orEmpty(), 0, external = true).also {
                entries[tab.id] = it
                crashedByTask.remove(taskId)
            }
        }
        makeCurrent(entry)
        emit(PoolEvent.NewTab(tab.id, taskId, fromPopup = false))
        return true
    }

    /**
     * Gives back the borrowed tab [tabId]: removed from the pool, not destroyed, its view untouched; if it is the current tab it switches to another one this task used most recently (if none, there is no current tab).
     * Returns false if it is not borrowed. Main thread.
     */
    fun detachExternal(tabId: String): Boolean {
        checkMain()
        if (synchronized(this) { entries[tabId]?.external != true }) return false
        remove(tabId, PoolEvent.Closed(tabId, "returned"), force = true)
        return true
    }

    /**
     * Takes over a tab [tab] that was not managed by the pool as an ordinary tab of task [taskId] (the browser page that lent the page was closed, and the page is handed to the task to continue):
     * takes events on it, counts against the limit, can be closed to make room, and closes with the others at task end. If it is [current] or the task has no current tab yet, switches to it and attaches it to the host, otherwise it stays in the background.
     * Closed, crashed or ones whose id is already in the pool cannot be taken, returns false. Main thread.
     */
    fun adopt(taskId: String, tab: WebTab, current: Boolean): Boolean {
        checkMain()
        if (tab.destroyed || tab.crashed || synchronized(this) { entries.containsKey(tab.id) }) return false
        makeRoom(taskId, keep = null)
        (tab.view.parent as? android.view.ViewGroup)?.removeView(tab.view)
        tab.ownerTaskId = taskId
        tab.listener = this
        val entry = Entry(tab.id, taskId, tab, tab.view.url, tab.view.title.orEmpty(), budget.tick())
        val makeIt = synchronized(this) {
            entries[tab.id] = entry
            current || currentByTask[taskId] == null
        }
        if (makeIt) makeCurrent(entry)
        emit(PoolEvent.NewTab(tab.id, taskId, fromPopup = false))
        return true
    }

    /**
     * At task end hands over the tab [tabId] to keep (see [PageKeeper]): removed from the pool, not destroyed, not detached from the host, and no other tab is attached in its place
     * (if it was the current tab the task then has no current tab); afterwards events on it are no longer taken, it is not counted against the limit and does not close with the task. Emits Closed(kept).
     * Borrowed, temporary background, memory-reclaimed, crashed or nonexistent tabs cannot be handed over and return null. Main thread.
     */
    fun release(tabId: String): WebTab? {
        checkMain()
        val tab = synchronized(this) {
            val e = entries[tabId]?.takeIf { it.counted } ?: return null
            val t = e.tab?.takeIf { !it.destroyed && !it.crashed } ?: return null
            entries.remove(tabId)
            locked -= tabId
            if (currentByTask[e.taskId] == tabId) currentByTask.remove(e.taskId)
            t
        }
        loginProbes.remove(tabId)?.let(main::removeCallbacks)
        tab.listener = null
        emit(PoolEvent.Closed(tabId, "kept"))
        return tab
    }

    /** [tabId] is a borrowed tab (see [attachExternal]). */
    @Synchronized
    fun isExternal(tabId: String): Boolean = entries[tabId]?.external == true

    @Synchronized
    fun isLive(tabId: String): Boolean = entries[tabId]?.tab != null

    /** Handover starts: locks the tab until [unlock]. */
    @Synchronized
    fun lock(tabId: String) {
        locked += tabId
    }

    @Synchronized
    fun unlock(tabId: String) {
        locked -= tabId
    }

    @Synchronized
    fun isLocked(tabId: String): Boolean = tabId in locked

    /** The tab of this task that crashed most recently and for which no new tab has been opened since; null if none. */
    @Synchronized
    fun crashedTab(taskId: String): String? = crashedByTask[taskId]

    /** Switches to one of this task's tabs; null if it is not this task's or does not exist. A memory-reclaimed tab is reloaded and [PoolEvent.Reloaded] is emitted. */
    fun switchTo(taskId: String, tabId: String): WebTab? {
        checkMain()
        val entry = synchronized(this) { entries[tabId]?.takeIf { it.taskId == taskId } } ?: return null
        var reloaded = false
        val tab = entry.tab ?: newTab(entry.id, taskId).also { t ->
            synchronized(this) { entry.tab = t }
            entry.url?.let { t.view.loadUrl(it) }
            reloaded = true
        }
        makeCurrent(entry)
        if (reloaded) emit(PoolEvent.Reloaded(tabId))
        return tab
    }

    /** Closes a tab (of any task). A task closes its own tabs with close(taskId, tabId). */
    fun close(tabId: String) = remove(tabId, PoolEvent.Closed(tabId, "closed"))

    /** A task closes its own tab; returns false and does not close if it is not this task's, does not exist, or is being handed to the user. */
    fun close(taskId: String, tabId: String): Boolean {
        checkMain()
        if (synchronized(this) { entries[tabId]?.taskId != taskId || tabId in locked }) return false
        close(tabId)
        return true
    }

    /** Signs out of a site: expires its cookies, clears its web storage, removes it from the site registry (best effort, see [WebLogin]). Returns the number of cookies expired. */
    fun clearSiteData(host: String): Int {
        checkMain()
        return WebLogin(WebTab.cookieManager(), WebTab.webStorage(), registry).logout(host)
    }

    /** Signs out of everything and clears web data. Open tabs are not closed, but they no longer have a login state. */
    fun clearAll() {
        checkMain()
        val views = synchronized(this) { entries.values.mapNotNull { it.tab?.view } }
        WebLogin(WebTab.cookieManager(), WebTab.webStorage(), registry).logoutAll(views, WebViewDatabase.getInstance(context))
    }

    /** Task ended: closes all tabs it opened (borrowed ones are given back), flushes cookies to disk (login state is not lost when tabs close). */
    fun closeAll(taskId: String) {
        checkMain()
        val ids = synchronized(this) { entries.values.filter { it.taskId == taskId }.map { it.id } }
        ids.forEach { remove(it, PoolEvent.Closed(it, if (isExternal(it)) "returned" else "task_end"), force = isExternal(it)) }
        synchronized(this) { crashedByTask.remove(taskId) }
        flushCookies()
    }

    /**
     * Task [taskId] ended and page [keep] is to be kept: first hands it over ([release]), then closes the task's other tabs ([closeAll]).
     * The handed-over tab is managed by the caller afterwards; null when [keep] is null or cannot be handed over (then everything is closed as usual). Main thread.
     */
    fun closeKeeping(taskId: String, keep: String?): WebTab? {
        checkMain()
        val tab = keep?.takeIf { synchronized(this) { entries[it]?.taskId == taskId } }?.let(::release)
        closeAll(taskId)
        return tab
    }

    /** This task's tabs, in the order opened. */
    fun list(taskId: String): List<TabInfo> {
        checkMain()
        val (rows, cur) = synchronized(this) { entries.values.filter { it.taskId == taskId && !it.background } to currentByTask[taskId] }
        return rows.map { e ->
            val live = e.tab
            TabInfo(e.id, live?.view?.url ?: e.url.orEmpty(), live?.view?.title ?: e.title, e.id == cur)
        }
    }

    /**
     * When memory is tight (RUNNING_LOW or above, or asked to release while in the background) closes every task's non-current tabs, keeping only the address;
     * when the app goes to the background (UI_HIDDEN) flushes cookies to disk.
     */
    fun onTrimMemory(level: Int) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { onTrimMemory(level) }
            return
        }
        @Suppress("DEPRECATION")
        val pressure = level in ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW until ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) flushCookies()
        if (!pressure) return
        val victims = synchronized(this) {
            entries.values.filter { it.tab != null && it.counted && currentByTask[it.taskId] != it.id && it.id !in locked }
        }
        for (e in victims) {
            val tab = e.tab ?: continue
            e.url = tab.view.url ?: e.url
            e.title = tab.view.title ?: e.title
            synchronized(this) { e.tab = null }
            tab.destroy()
            Log.i(TAG, "tab ${e.id} released under memory pressure (level $level)")
        }
    }

    /** Closes every task's tabs and stops receiving system memory callbacks. */
    override fun close() {
        checkMain()
        val tasks = synchronized(this) { entries.values.map { it.taskId }.toSet() }
        tasks.forEach(::closeAll)
        budget.leave(this)
        context.applicationContext.unregisterComponentCallbacks(memory)
    }

    // ---------- Global limit ----------

    @Synchronized
    override fun tabCount(): Int = entries.values.count { it.counted }

    @Synchronized
    override fun oldestSpare(except: String?): Pair<String, Long>? =
        entries.values.filter { it.id != except && it.counted && it.id !in locked }.minByOrNull { it.lastUsed }?.let { it.id to it.lastUsed }

    override fun evictForBudget(tabId: String) = remove(tabId, PoolEvent.Closed(tabId, "limit"))

    // ---------- Events on tabs ----------

    override fun onPageFinished(tab: WebTab) {
        val url = tab.view.url
        synchronized(this) {
            entries[tab.id]?.let {
                it.url = url
                it.title = tab.view.title.orEmpty()
            }
        }
        url?.let { u -> WebUrlPolicy.host(u)?.takeIf { u.startsWith("http") }?.let { registry?.visited(it) } }
        flushCookies()
        scheduleLoginProbe(tab, 0)
    }

    /**
     * Page scripts often draw the account area only after loading finishes: wait for the page to settle before looking at the login state, so the registry follows the page's real state.
     * Loading again (a redirect) restarts the timer; only looks at the tab the task is using that is attached to the host; if the address is still changing or still loading, wait more, a few times at most. Main thread.
     */
    private fun scheduleLoginProbe(tab: WebTab, attempt: Int) {
        val r = registry ?: return
        loginProbes.remove(tab.id)?.let(main::removeCallbacks)
        val urlThen = tab.view.url
        val run = Runnable {
            loginProbes.remove(tab.id)
            if (tab.destroyed) return@Runnable
            val current = synchronized(this) { currentByTask[tab.ownerTaskId] == tab.id }
            if (!current || !tab.view.isAttachedToWindow) return@Runnable
            if (tab.loading || tab.view.url != urlThen) {
                if (attempt < LOGIN_PROBE_RETRIES) scheduleLoginProbe(tab, attempt + 1)
                return@Runnable
            }
            LoginProbe.probe(tab) { host, state -> r.loginObserved(host, state) }
        }
        loginProbes[tab.id] = run
        main.postDelayed(run, LOGIN_PROBE_DELAY_MS)
    }

    override fun onCrashed(tab: WebTab) {
        // Destroy outside the callback; do not call destroy inside WebView's own callback stack
        main.post {
            // A crashed temporary background tab does not count as a task tab crash: the page-reading side reports it itself
            synchronized(this) { if (entries[tab.id]?.background != true) crashedByTask[tab.ownerTaskId] = tab.id }
            remove(tab.id, PoolEvent.Crashed(tab.id), force = true)
        }
    }

    /** Downloads triggered by pages are handed to it (the task takes it into the workspace); ignored when null. Main-thread callback: (tab, URL, UA, Content-Disposition, type). */
    var downloadHandler: ((WebTab, String, String, String?, String?) -> Unit)? = null

    override fun onDownload(tab: WebTab, url: String, userAgent: String, contentDisposition: String?, mime: String?) {
        val h = downloadHandler
        if (h == null) Log.i(TAG, "download ignored on tab ${tab.id}") else h(tab, url, userAgent, contentDisposition, mime)
    }

    override fun onExternalLink(tab: WebTab, link: Link) {
        emit(PoolEvent.ExternalLink(tab.id, link))
    }

    override fun onCreateWindow(tab: WebTab, isUserGesture: Boolean, resultMsg: Message): Boolean {
        // Popups without a user action are never opened
        if (!isUserGesture) return false
        val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
        makeRoom(tab.ownerTaskId, keep = tab.id)
        val popup = create(tab.ownerTaskId)
        popup.popupOpener = tab.view.url ?: ""
        transport.webView = popup.view
        resultMsg.sendToTarget()
        emit(PoolEvent.NewTab(popup.id, tab.ownerTaskId, fromPopup = true))
        return true
    }

    override fun onPopupRefused(tab: WebTab, url: String) {
        Log.i(TAG, "popup ${tab.id} refused: other site ${url.take(80)}")
        main.post { remove(tab.id, PoolEvent.Closed(tab.id, "popup_other_site")) }
    }

    // ---------- Internal ----------

    private fun create(taskId: String): WebTab {
        val id = synchronized(this) { "t${++counter}" }
        val tab = newTab(id, taskId)
        val entry = Entry(id, taskId, tab, null, "", 0)
        synchronized(this) {
            entries[id] = entry
            crashedByTask.remove(taskId)
        }
        makeCurrent(entry)
        return tab
    }

    private fun newTab(id: String, taskId: String) = WebTab(context, id, taskId, assetLoaders, devtools).also { it.listener = this }

    private fun makeCurrent(entry: Entry) {
        synchronized(this) {
            currentByTask[entry.taskId] = entry.id
            entry.lastUsed = budget.tick()
        }
        // The borrowed tab stays in the user's UI; the one previously attached to the host stays too (keeps running in the background)
        if (!entry.external) entry.tab?.let { host.attach(it) }
    }

    /**
     * Makes room for this task: if this task is full, close its longest-unused one; if all tasks together are full, first close this task's, and only if it has none close the longest-unused one elsewhere.
     * [keep] and locked (handover) ones are not closed but still counted. If there is really nothing to close, close nothing (better to go slightly over than touch a page in the user's hands).
     */
    private fun makeRoom(taskId: String, keep: String?) {
        while (true) {
            val (own, perTaskFull) = synchronized(this) {
                val all = entries.values.filter { it.taskId == taskId && it.counted }
                all.filter { it.id != keep && it.id !in locked }.minByOrNull { it.lastUsed } to (all.size >= perTask)
            }
            when {
                perTaskFull && own != null -> remove(own.id, PoolEvent.Closed(own.id, "limit"))
                budget.full() && own != null -> remove(own.id, PoolEvent.Closed(own.id, "limit"))
                budget.full() -> if (!budget.evictOldest(except = keep)) return
                else -> return
            }
        }
    }

    /** Closes a tab; one being handed over (locked) is not closed unless [force] (the render process is gone, or giving back a borrowed tab). A borrowed one is only removed, not destroyed. */
    private fun remove(tabId: String, event: PoolEvent, force: Boolean = false) {
        checkMain()
        val (entry, next) = synchronized(this) {
            if (tabId in locked && !force) {
                Log.i(TAG, "tab $tabId is with the user, not closed")
                return
            }
            locked -= tabId
            val e = entries.remove(tabId) ?: return
            var nextEntry: Entry? = null
            if (currentByTask[e.taskId] == tabId) {
                nextEntry = entries.values.filter { it.taskId == e.taskId && !it.background }.maxByOrNull { it.lastUsed }
                if (nextEntry == null) currentByTask.remove(e.taskId) else currentByTask[e.taskId] = nextEntry.id
            }
            e to nextEntry
        }
        if (!entry.external) entry.tab?.let {
            host.detach(it.view)
            it.destroy()
        }
        next?.let { n ->
            // If the next current tab was memory-reclaimed, reload it when the task switches to it; borrowed ones stay with the user
            if (!n.external) n.tab?.let { host.attach(it) }
        }
        emit(event)
    }

    private fun flushCookies() {
        runCatching { WebTab.cookieManager().flush() }
    }

    private fun emit(e: PoolEvent) {
        _events.tryEmit(e)
    }

    private fun checkMain() = check(Looper.myLooper() == Looper.getMainLooper()) { "WebTabPool must be used on the main thread" }

    private companion object {
        const val TAG = "AiraWebTabPool"
        const val LOGIN_PROBE_DELAY_MS = 1_500L
        const val LOGIN_PROBE_RETRIES = 3
    }
}

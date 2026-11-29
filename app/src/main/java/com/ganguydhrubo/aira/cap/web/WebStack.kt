package com.ganguydhrubo.aira.cap.web

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import android.content.Context
import com.ganguydhrubo.aira.core.cap.web.WebUrlPolicy
import android.os.SystemClock
import android.util.Log
import androidx.webkit.WebViewAssetLoader
import com.ganguydhrubo.aira.core.run.ResourceScope
import com.ganguydhrubo.aira.takeover.HandoverActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import com.ganguydhrubo.aira.core.workspace.WorkspaceFileGate
import com.ganguydhrubo.aira.core.net.NetProxy
import java.io.File
import com.ganguydhrubo.aira.core.workspace.SandboxTree

/**
 * One task's built-in browser: its own background web display, a pool of tabs, the web port and the isolated script engine.
 * One set per task (with parallel tasks each one's current tab is attached to its own display and renders as usual). Created and closed on the main thread.
 */
class WebStack private constructor(
    private val context: Context,
    val taskId: String,
    val host: WebHost,
    val pool: WebTabPool,
    workspace: Workspace?,
    /** Handed the page to keep when the task ends; when null a page cannot be kept (web_keep_open reports unavailable). */
    private val keeper: PageKeeper?,
) {
    /**
     * This conversation's workspace: [dir] is the host directory (work/<conversation>, created if absent, the sandbox need not be installed);
     * downloads are written into it and uploads are read from it, both through [gate] (opened once, verified by handle).
     */
    class Workspace(val dir: File, val gate: WorkspaceFileGate, val tree: SandboxTree)

    // Downloads run in the background; at task end they are cancelled together, ones not finished are marked cancelled and the partial file is deleted
    private val transfers = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Download and upload; null when there is no workspace (both report unavailable). */
    val files: WebFiles? = workspace?.let { w ->
        val downloads = WebDownloads(w.dir, w.gate, w.tree, NetProxy.shared.client(), cookies = { url -> WebTab.cookieManager().getCookie(url) }, scope = transfers)
        WebFiles(context, w.dir, downloads, w.gate, transfers)
    }

    val screen: WebScreen = WebScreen(pool, taskId, host, SystemClock::uptimeMillis, files, keptNow = keeper?.let { k -> { k.page.value } })

    /** Whose name the kept page is recorded under (conversation, run record, original words); taken at task end. When not given no page is kept. */
    @Volatile var keepOrigin: (() -> KeptOrigin)? = null

    init {
        files?.let { f -> pool.downloadHandler = { tab, url, ua, cd, mime -> onDownload(f, tab, url, ua, cd, mime) } }
    }

    // Downloads triggered by a page: http(s) is fetched directly, blob: is read out by the page script, data: is decoded directly; others (such as intent:) are ignored. Files are only saved, not opened.
    // All three first ask for the name the page gave on the link (<a download>): the download listener carries only the name in the response header, and blob:/data: have no response header at all
    private fun onDownload(f: WebFiles, tab: WebTab, url: String, ua: String, cd: String?, mime: String?) {
        val d = f.downloads
        val pageName: suspend () -> String? = { screen.downloadName(tab, url) }
        when {
            url.startsWith("http://", true) || url.startsWith("https://", true) -> {
                val referer = tab.view.url
                // When it cannot connect because of TLS, the page fetches it with the browser's network stack instead: only for addresses same-origin with the current page
                val viaPage: (suspend (Long) -> Pair<ByteArray, String?>?)? = if (!sameOrigin(url, referer)) null else { max ->
                    (screen.readBlob(tab, url, max) as? PageScript.Blob.Ok)?.let { it.bytes to it.mime }
                }
                d.withPageName(pageName) { name -> d.start(url, ua, cd, mime, referer, name, viaPage) }
            }
            url.startsWith("blob:", true) -> d.withPageName(pageName) { name ->
                d.startFrom(url, cd, mime, name) { max ->
                    when (val b = screen.readBlob(tab, url, max)) {
                        is PageScript.Blob.Ok -> b.bytes to b.mime
                        is PageScript.Blob.Failed -> throw WebDownloads.BlobRefused(b.error)
                    }
                }
            }
            url.startsWith("data:", true) -> d.withPageName(pageName) { name -> d.dataUrl(url, cd, name) }
            else -> Log.i(TAG, "download with an unsupported address ignored")
        }
    }

    /** Two URLs are same-origin (protocol, host and port all equal); false if either is missing. */
    private fun sameOrigin(a: String, b: String?): Boolean {
        fun origin(u: String?) = u?.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}" }
        val x = origin(a) ?: return false
        return x == origin(b)
    }

    /** The tab handed to the user (handover); null if none. */
    @Volatile private var handedTab: WebTab? = null

    /** The page is in the user's hands now (handover). */
    val handedOver: Boolean get() = handedTab != null

    /** Whether this task has a current tab (the current tab is attached to the web display and visible); none when web pages were only read in temporary background tabs. */
    val hasVisibleTab: Boolean get() = pool.current(taskId) != null

    /** The current tab is a borrowed one that the user is viewing (see [borrow]): it is not on the web display, and picture-in-picture shows no picture. */
    val onBorrowedTab: Boolean get() = pool.current(taskId)?.let { pool.isExternal(it.id) } == true

    // ---------- Borrowed tab ----------

    /**
     * Borrows the tab [tab] the user is viewing on the browser page as this task's current tab (see [WebTabPool.attachExternal]); its life still belongs to its original owner.
     * Returns false if it cannot be borrowed (closed, crashed). Main thread.
     */
    fun borrow(tab: WebTab): Boolean = pool.attachExternal(taskId, tab).also { if (it) Log.i(TAG, "task $taskId borrowed tab ${tab.id}") }

    /** Gives back the borrowed tab [tab] (task ended, or the user side no longer provides it); one that is not borrowed is left alone. Main thread. */
    fun giveBack(tab: WebTab) {
        if (pool.detachExternal(tab.id)) Log.i(TAG, "task $taskId returned tab ${tab.id}")
    }

    /**
     * The borrowed tab was replaced by [next] (the user's page opened or closed a popup, and the visible one became another): the original one is given back and the new one borrowed;
     * when the original was the current tab the new one is too. Main thread.
     */
    fun swapBorrowed(prev: WebTab, next: WebTab) {
        val wasCurrent = pool.current(taskId) === prev
        giveBack(prev)
        if (wasCurrent || pool.current(taskId) == null) borrow(next)
    }

    /**
     * The user closed the browser page holding the lent page, and the tab is handed to this task ([adopt]): the borrowed copy is given back, the same WebView is taken into the pool as an ordinary tab,
     * attached to the web display and runs as usual, with the page state (scroll, forms, single-page app state) kept; it closes with the other tabs at task end. Returns false if it cannot be taken (closed, crashed),
     * and the caller destroys it itself. Main thread.
     */
    fun adopt(tab: WebTab): Boolean {
        val wasCurrent = pool.current(taskId) === tab
        giveBack(tab)
        return pool.adopt(taskId, tab, current = wasCurrent).also { if (it) Log.i(TAG, "task $taskId adopted tab ${tab.id}") }
    }

    /**
     * Handover: locks the current tab and puts it into the handover UI on the main screen. Returns false if there is no current tab or the UI cannot be opened.
     * [actions] hands the UI's buttons to the task (done, I did it myself, cancel, leave it for now); [currentKey] is the task's wait id right now.
     */
    fun showForTakeover(reason: String, message: String?, waitKey: Int, actions: (WebHandover.Action) -> Unit, currentKey: () -> Int?): Boolean {
        val tab = pool.current(taskId) ?: return false
        pool.lock(tab.id)
        // A borrowed tab is already in front of the user (the browser page): it is not moved, only locked and waits for the user to finish there and hand it back
        val shown = if (pool.isExternal(tab.id)) !tab.destroyed
            else WebHandover.show(context, tab, host, reason, message, waitKey, taskId, actions, currentKey)
        if (shown) handedTab = tab else pool.unlock(tab.id)
        // A human check or access block really stopped the task (to be handed to the user): record the site the task is on as having hit a block
        if (shown && reason in SiteRegistry.CHALLENGE_KINDS) {
            tab.view.url?.takeIf { it.startsWith("http") }?.let(WebUrlPolicy::host)?.let { WebSites.registry(context).challenged(it, reason) }
        }
        return shown
    }

    /** Hand back: ends the handover UI, puts the tab back in the background and unlocks it; with [loggedIn], if the page looks logged in the site is recorded as logged in. Null if not in a handover. */
    fun returnFromTakeover(loggedIn: Boolean): HandoverActivity? {
        val tab = handedTab ?: return null
        handedTab = null
        if (pool.isExternal(tab.id)) {
            pool.unlock(tab.id)
            if (loggedIn && !tab.destroyed) LoginProbe.probe(tab) { host, state -> if (state == LoginState.SignedIn) WebSites.registry(context).markLoggedIn(host) }
            return HandoverActivity(borrowedTouches?.invoke(tab) ?: 0, tab.view.title?.takeIf { it.isNotBlank() })
        }
        val r = WebHandover.end(loggedIn, WebSites.registry(context), tab)
        pool.unlock(tab.id)
        return r
    }

    /** How many touches the user made on the borrowed tab (recorded in the result when the handover is handed back); given by the lending side. */
    @Volatile var borrowedTouches: ((WebTab) -> Int)? = null

    /**
     * Task end: if a handover is still on it is first taken back, then this task's tabs and display are closed. When the model marked a page with web_keep_open, that page together with this display is handed to [keeper]
     * and keeps running in the background (the display is then not closed); when it cannot be handed over (that page is closed or crashed) everything is closed as usual.
     */
    fun close() {
        runCatching { returnFromTakeover(loggedIn = false) }.onFailure { Log.w(TAG, "takeover not returned cleanly", it) }
        // First take the page to keep out of the pool, so that when other tabs close no other page is attached to the display and pushes it out
        val kept = runCatching { pool.closeKeeping(taskId, screen.keepMark?.tabId) }.onFailure { Log.w(TAG, "kept page not released", it) }.getOrNull()
        runCatching { pool.close() }
        val handed = kept != null && runCatching { handOff(kept) }.onFailure { Log.w(TAG, "kept page not handed off", it) }.getOrDefault(false)
        if (kept != null && !handed) runCatching { kept.destroy() }
        if (!handed) runCatching { host.close() }
        runCatching { files?.close() }
        transfers.cancel()
    }

    /** Hands the kept page to [keeper]; returns true if taken. */
    private fun handOff(tab: WebTab): Boolean {
        val k = keeper ?: return false
        val origin = keepOrigin?.invoke() ?: return false
        return k.keep(tab, host, origin) != null
    }

    companion object {
        private const val TAG = "AiraWebStack"

        /** Each parallel subtask uses its own set of background browser; built only on the first navigation or URL read, closed when the subtask ends. */
        internal fun childPort(
            context: Context, childId: String, widthPx: Int, heightPx: Int, densityDpi: Int,
            resources: ResourceScope, assetLoaders: List<WebViewAssetLoader> = emptyList(),
        ): LazyWebPort = LazyWebPort {
            resources.acquire(Dispatchers.Main, WebStack::close) {
                create(context, childId, widthPx, heightPx, densityDpi, assetLoaders, keeper = null)
            }.screen
        }

        /** Builds one; throws when it cannot be built (system WebView unavailable and so on), and the caller then gives only the phone UI. Main thread. */
        fun create(
            context: Context, taskId: String, widthPx: Int, heightPx: Int, densityDpi: Int,
            assetLoaders: List<WebViewAssetLoader> = emptyList(),
            workspace: Workspace? = null,
            keeper: PageKeeper? = WebOwner.of(context).pageKeeper,
        ): WebStack {
            val host = WebHost(context, widthPx, heightPx, densityDpi)
            return try {
                val pool = WebTabPool(context, host, assetLoaders = assetLoaders, registry = WebSites.registry(context))
                WebStack(context.applicationContext, taskId, host, pool, workspace, keeper)
            } catch (e: Exception) {
                host.close()
                throw e
            }
        }
    }
}

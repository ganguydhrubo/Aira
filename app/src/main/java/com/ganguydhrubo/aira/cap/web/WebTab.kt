package com.ganguydhrubo.aira.cap.web

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Message
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.net.Uri
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.ValueCallback
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.ganguydhrubo.aira.core.cap.web.DialogReply
import com.ganguydhrubo.aira.core.cap.web.ExternalLink
import com.ganguydhrubo.aira.core.cap.web.PageDialogs
import com.ganguydhrubo.aira.core.screen.uistate.PageDialog
import com.ganguydhrubo.aira.core.cap.web.WebUrlPolicy
import com.ganguydhrubo.aira.cap.web.cdp.WebDevtools
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A web tab: one WebView plus its loading state. Opens the desktop version of web pages by default, can switch back to mobile per site (see [WebDevtools]).
 * Must be created on the main thread; [assetLoaders] is only for pages the app ships such as local fixtures (one per domain).
 * When the system supports multiple profiles it uses a separate web profile named aira (cookies and storage kept apart from other WebViews on the system).
 * Permission requests from the page (location, camera, microphone, MIDI, protected media) are silently refused by default; for a tab the user views, the UI asks the user.
 * Links that jump to apps do not jump; downloads are not received for now.
 * Page dialogs (alert/confirm/prompt, leave-page confirmation) do not show a system dialog, they are recorded in [dialogs] to wait for the agent (or the browser page the user is using) to answer.
 */
@SuppressLint("SetJavaScriptEnabled")
class WebTab(
    context: Context,
    val id: String,
    ownerTaskId: String,
    private val assetLoaders: List<WebViewAssetLoader> = emptyList(),
    /** The DevTools session entry of this tab; by default the one per process. */
    val devtools: WebDevtools = WebDevtools.of(context),
) {
    /** The tab pool receives what happens on the tab. All callbacks are on the main thread. */
    interface Listener {
        fun onPageFinished(tab: WebTab) {}
        fun onCrashed(tab: WebTab) {}
        fun onExternalLink(tab: WebTab, link: ExternalLink) {}
        /** The page wants to open a new window; returns true if taken (hand the new tab's WebView to [resultMsg]). */
        fun onCreateWindow(tab: WebTab, isUserGesture: Boolean, resultMsg: Message): Boolean = false
        /** A popup tab goes to another site for the first time: the tab pool closes it. */
        fun onPopupRefused(tab: WebTab, url: String) {}
        /** The page wants to close its own window (window.close()). */
        fun onCloseWindow(tab: WebTab) {}
        /** The page triggered a download (only saved, not opened or installed). */
        fun onDownload(tab: WebTab, url: String, userAgent: String, contentDisposition: String?, mime: String?) {}
        /** The page address, title or load progress changed (to refresh the address bar and progress bar of a visible tab). */
        fun onPageChanged(tab: WebTab) {}
        /** The page showed a dialog, recorded in [dialogs] to wait for an answer. */
        fun onDialog(tab: WebTab) {}
        /** Received the site icon of the current page. */
        fun onIcon(tab: WebTab, icon: Bitmap) {}
        /** A tab the user views wants to pick files: the UI shows the system picker, [callback] receives the chosen files (null if cancelled). Returns true if taken. */
        fun onFileChooser(tab: WebTab, callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean = false
        /** A tab the user views wants the camera, microphone and so on: the UI asks the user, [request] is approved or denied by the UI. Returns true if taken. */
        fun onPermissionRequest(tab: WebTab, request: PermissionRequest): Boolean = false
        fun onPermissionRequestCanceled(tab: WebTab, request: PermissionRequest) {}
        /** A tab the user views wants location: the UI asks the user, [callback] is answered by the UI. Returns true if taken. */
        fun onGeolocationRequest(tab: WebTab, origin: String?, callback: GeolocationPermissions.Callback): Boolean = false
        fun onGeolocationPermissionsHidePrompt(tab: WebTab) {}
        /** The web wants to play video full screen: the UI covers the whole screen with [view] and keeps the callback, handing it to the caller on exit. Returns true if taken. */
        fun onFullscreen(tab: WebTab, view: View, callback: WebChromeClient.CustomViewCallback): Boolean = false
        /** The web wants to exit full screen. */
        fun onExitFullscreen(tab: WebTab) {}
    }

    /**
     * Files that web_upload put here to hand to the page's file chooser (content:// addresses of workspace files);
     * taken once when the chooser opens. With no file waiting the chooser is simply cancelled. Read and written only on the main thread.
     */
    var pendingUpload: List<Uri>? = null

    /** Number of times the page opened a chooser with no file waiting (cancelled). */
    var choosersRefused: Int = 0
        private set

    /** Which task this tab belongs to (the user's own browser page uses its own id); changed to that task when the user closes the page lent to a task and the task takes it over. */
    var ownerTaskId: String = ownerTaskId
        internal set

    val view: WebView = WebView(context)

    /** Page dialogs on this tab waiting for an answer. */
    val dialogs = PageDialogs()

    var listener: Listener? = null

    /** For a popup, the address of the page that opened it. A popup tab can only navigate within this site for its whole life. */
    var popupOpener: String? = null

    // The popup tab has already started loading on a same-site page: if it later wants another site only that navigation is blocked, the tab is no longer closed
    private var popupCommitted = false
    /** Retry quota for proxy authentication of the current main document (touched only on the main thread). */
    private val proxyAuth = WebProxyAuth()

    /** Whether the main document is loading. Read and written only on the main thread. */
    var loading: Boolean = false
        private set

    /** Load progress of the main document (0-100). Read and written only on the main thread. */
    var progress: Int = 0
        private set

    /** Whether the latest [load] waited until loading finished (error pages included); false on timeout. */
    var lastLoadFinished: Boolean = false
        private set

    /** HTTP error status (4xx/5xx) of the latest main document; null if unavailable or no error. */
    var httpErrorStatus: Int? = null
        private set

    /** Error code the browser gave when the latest main document failed to open (such as net::ERR_NAME_NOT_RESOLVED); null if it opened or there was no error. */
    var mainFrameError: String? = null
        private set

    /** During the latest [load] the page turned into a download (the main document is a file). */
    var loadBecameDownload: Boolean = false
        private set

    /** The latest blocked app-jump link; cleared when [load] starts. */
    var lastExternalLink: ExternalLink? = null
        private set

    /** True after [destroy]. */
    @Volatile var destroyed: Boolean = false
        private set

    /** True after the render process crashed or was reclaimed by the system; the tab can no longer be used and the upper layer reopens it. */
    @Volatile var crashed: Boolean = false
        private set

    /** The render process did not crash by itself but was reclaimed by the system to free memory ([crashed] is true too). */
    @Volatile var reclaimed: Boolean = false
        private set

    private var pending: CompletableDeferred<Boolean>? = null
    // After starting a new load, onPageFinished is only accepted after its own onPageStarted; a late finish callback of the previous navigation does not count
    private var armed = false
    private var mainFrameFailed = false
    private var mainUrl: String? = null

    init {
        // The configuration must be set before WebView does anything else
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            ProfileStore.getInstance().getOrCreateProfile(PROFILE)
            WebViewCompat.setProfile(view, PROFILE)
        }
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
            @Suppress("DEPRECATION")
            saveFormData = false
            setGeolocationEnabled(false)
            // New windows are handed to the tab pool through onCreateWindow; scripts cannot open windows on their own without a user action
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
        }
        devtools.prepare(this, context)
        // Third-party cookies off (decided); if a site really needs them, decide separately later
        cookieManager().setAcceptThirdPartyCookies(view, false)
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, request: WebResourceRequest): WebResourceResponse? =
                assetLoaders.firstNotNullOfOrNull { it.shouldInterceptRequest(request.url) }

            override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (request.isForMainFrame && refusePopup(url)) return true
                // Links that jump to apps (intent:, custom schemes, app stores) do not jump; only the main document's are reported to the tab pool (those in sub-frames are blocked silently)
                WebUrlPolicy.external(url)?.let { link ->
                    if (request.isForMainFrame) {
                        lastExternalLink = link
                        listener?.onExternalLink(this@WebTab, link)
                    }
                    return true
                }
                return false
            }

            override fun onPageStarted(v: WebView, url: String?, favicon: Bitmap?) {
                // The first navigation of a popup does not always go through shouldOverrideUrlLoading: check once more here
                if (url != null && refusePopup(url)) {
                    v.stopLoading()
                    return
                }
                proxyAuth.onPageStarted()
                loading = true
                armed = true
                mainFrameFailed = false
                mainFrameError = null
                httpErrorStatus = null
                mainUrl = url
                devtools.onPageStarted(this@WebTab, url)
                listener?.onPageChanged(this@WebTab)
            }

            override fun doUpdateVisitedHistory(v: WebView, url: String?, isReload: Boolean) {
                listener?.onPageChanged(this@WebTab)
            }

            // Check the popup's site once more when the page starts to show (the last line of defence if the first two can both be bypassed)
            override fun onPageCommitVisible(v: WebView, url: String?) {
                if (url != null && refusePopup(url)) v.stopLoading()
            }

            override fun onPageFinished(v: WebView, url: String?) {
                if (!armed) return
                loading = false
                finish(!mainFrameFailed)
                listener?.onPageFinished(this@WebTab)
            }

            override fun onReceivedError(v: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    mainFrameFailed = true
                    mainFrameError = error.description?.toString()?.takeIf { it.isNotBlank() } ?: "net::error ${error.errorCode}"
                }
            }

            override fun onReceivedHttpError(v: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame) {
                    httpErrorStatus = response.statusCode
                    mainFrameFailed = true
                }
            }

            // Network proxy wants a username and password: only answer for the HTTP proxy in Settings > Network proxy, and stop answering after a few times if it keeps asking (wrong credentials);
            // the site's own login box is not filled here
            override fun onReceivedHttpAuthRequest(v: WebView, handler: HttpAuthHandler, host: String?, realm: String?) {
                val credentials = proxyAuth.credentialsFor(host)
                if (credentials == null) {
                    handler.cancel()
                    return
                }
                handler.proceed(credentials.first, credentials.second)
            }

            // Never continue on certificate problems
            override fun onReceivedSslError(v: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                if (error.url == mainUrl) {
                    mainFrameFailed = true
                    mainFrameError = "certificate_error ${error.primaryError}"
                }
            }

            // Return true so the whole app is not killed with it; the tab is voided and destroyed by the tab pool
            override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.w(TAG, "renderer gone for tab $id crashed=${detail.didCrash()}")
                crashed = true
                reclaimed = !detail.didCrash()
                loading = false
                (view.parent as? ViewGroup)?.removeView(view)
                finish(false)
                listener?.onCrashed(this@WebTab)
                return true
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(v: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                if (resultMsg == null) return false
                return listener?.onCreateWindow(this@WebTab, isUserGesture, resultMsg) ?: false
            }

            override fun onCloseWindow(window: WebView) {
                listener?.onCloseWindow(this@WebTab)
            }

            override fun onProgressChanged(v: WebView, newProgress: Int) {
                progress = newProgress
                listener?.onPageChanged(this@WebTab)
            }

            override fun onReceivedTitle(v: WebView, title: String?) {
                listener?.onPageChanged(this@WebTab)
            }

            override fun onReceivedIcon(v: WebView, icon: Bitmap?) {
                if (icon != null) listener?.onIcon(this@WebTab, icon)
            }

            // Page dialog: record it and return (returning true means we handle it ourselves, the system shows no dialog), does not hold the UI thread; the page script stays stopped until it is answered
            override fun onJsAlert(v: WebView, url: String?, message: String?, result: JsResult): Boolean =
                held(PageDialog.ALERT, message, null, result)

            override fun onJsConfirm(v: WebView, url: String?, message: String?, result: JsResult): Boolean =
                held(PageDialog.CONFIRM, message, null, result)

            override fun onJsPrompt(v: WebView, url: String?, message: String?, defaultValue: String?, result: JsPromptResult): Boolean =
                held(PageDialog.PROMPT, message, defaultValue, result)

            override fun onJsBeforeUnload(v: WebView, url: String?, message: String?, result: JsResult): Boolean =
                held(PageDialog.BEFORE_UNLOAD, message, null, result)

            // The user may not see this tab, so do not approve on the user's behalf; for a tab the user views the UI asks
            override fun onPermissionRequest(request: PermissionRequest) {
                if (listener?.onPermissionRequest(this@WebTab, request) == true) return
                request.deny()
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                listener?.onPermissionRequestCanceled(this@WebTab, request)
            }

            override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
                if (callback != null && listener?.onGeolocationRequest(this@WebTab, origin, callback) == true) return
                callback?.invoke(origin, false, false)
            }

            override fun onGeolocationPermissionsHidePrompt() {
                listener?.onGeolocationPermissionsHidePrompt(this@WebTab)
            }

            // File chooser: the agent first uses workspace files put in place by web_upload (cleared once taken); for a tab the user views the UI shows the system picker
            // Full-screen video: the side of the visible tab covers the whole screen with it; if nobody takes it, exit at once
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (listener?.onFullscreen(this@WebTab, view, callback) == true) return
                callback.onCustomViewHidden()
            }

            override fun onHideCustomView() {
                listener?.onExitFullscreen(this@WebTab)
            }

            // File chooser: only hand over workspace files put in place beforehand by web_upload, cleared once taken; if none, cancel, no system picker
            override fun onShowFileChooser(v: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                val files = pendingUpload
                pendingUpload = null
                if (!files.isNullOrEmpty()) {
                    val picked = if (params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) files else files.take(1)
                    callback.onReceiveValue(picked.toTypedArray())
                    return true
                }
                if (listener?.onFileChooser(this@WebTab, callback, params) == true) return true
                choosersRefused++
                callback.onReceiveValue(null)
                return true
            }
        }
        // Downloads are not received for now, the download module takes over
        // Downloads go to the tab pool (landing in the workspace); files are not opened or installed
        view.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            val l = listener
            if (l == null) Log.i(TAG, "download ignored on tab $id: ${url.take(80)}")
            else l.onDownload(this, url, userAgent.orEmpty(), contentDisposition, mimetype)
            // The navigation being waited for became a download: the page will not load any more, no need to wait for the timeout
            if (pending != null) {
                loadBecameDownload = true
                loading = false
                finish(false)
            }
        }
    }

    /** Records the page dialog; the answer is handed to the browser on the main thread (a JsResult can only be answered once). */
    private fun held(kind: String, message: String?, defaultText: String?, result: JsResult): Boolean {
        val text = message.orEmpty().take(PageDialog.MAX_MESSAGE)
        dialogs.open(PageDialog(kind, text, defaultText?.take(PageDialog.MAX_MESSAGE)), object : DialogReply {
            override fun accept(text: String?) {
                view.post { if (result is JsPromptResult && text != null) result.confirm(text) else result.confirm() }
            }
            override fun dismiss() {
                view.post { result.cancel() }
            }
        })
        Log.i(TAG, "page dialog $kind held on tab $id")
        listener?.onDialog(this)
        // Dialog during loading: the page stops here, the load wait no longer waits for the timeout
        if (pending != null) finish(true)
        return true
    }

    /**
     * A popup tab navigating to a different site from the page that opened it (except about:blank): blocked. If it has not yet loaded on a same-site page the tab pool closes it,
     * afterwards only this navigation is blocked.
     */
    private fun refusePopup(url: String): Boolean {
        val opener = popupOpener ?: return false
        if (url == "about:blank" || WebUrlPolicy.sameSite(opener, url)) {
            if (url != "about:blank") popupCommitted = true
            return false
        }
        if (!popupCommitted) listener?.onPopupRefused(this, url)
        else Log.i(TAG, "popup tab $id kept on its site, refused ${url.take(80)}")
        return true
    }

    private fun finish(ok: Boolean) {
        pending?.complete(ok)
        pending = null
        armed = false
    }

    /** Opens a URL and waits for the main document to load; returns false on timeout, main document error or HTTP 4xx/5xx. Only accepts http/https URLs. */
    suspend fun load(url: String, timeoutMs: Long = 20_000): Boolean = withContext(Dispatchers.Main) {
        if (crashed) return@withContext false
        WebUrlPolicy.checkNavigable(url)?.let {
            Log.w(TAG, "refused to load a non-web address on tab $id: $it")
            lastLoadFinished = false
            return@withContext false
        }
        // Set up desktop emulation before the first navigation (if it cannot connect, wait a short while at most and open as usual)
        devtools.beforeLoad(this@WebTab, url)
        if (crashed || destroyed) return@withContext false
        finish(false)
        lastExternalLink = null
        lastLoadFinished = false
        mainFrameError = null
        loadBecameDownload = false
        val done = CompletableDeferred<Boolean>()
        pending = done
        loading = true
        view.loadUrl(url)
        val ok = withTimeoutOrNull(timeoutMs) { done.await() }
        lastLoadFinished = ok != null
        if (ok == null) {
            if (pending === done) finish(false)
            view.stopLoading()
            loading = false
        }
        ok ?: false
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        dialogs.close()
        devtools.release(this)
        listener = null
        finish(false)
        (view.parent as? ViewGroup)?.removeView(view)
        view.stopLoading()
        view.destroy()
    }

    companion object {
        private const val TAG = "AiraWebTab"
        private const val PROFILE = "aira"

        /**
         * The cookie store holding web login data: with multiple profiles it is the aira profile's, otherwise the default one. Call on the main thread.
         * Without multiple profiles it is shared with every other WebView in this app process: the app must not have another WebView handling site logins, otherwise login states get mixed.
         */
        fun cookieManager(): CookieManager =
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                ProfileStore.getInstance().getOrCreateProfile(PROFILE).cookieManager
            } else {
                CookieManager.getInstance()
            }

        /** Web storage (localStorage, IndexedDB and so on) of the same profile as [cookieManager]. Call on the main thread. */
        fun webStorage(): WebStorage =
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                ProfileStore.getInstance().getOrCreateProfile(PROFILE).webStorage
            } else {
                WebStorage.getInstance()
            }
    }
}

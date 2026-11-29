package com.ganguydhrubo.aira.cap.web

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.ganguydhrubo.aira.core.net.LocalHosts
import com.ganguydhrubo.aira.core.net.NetProxy
import com.ganguydhrubo.aira.core.net.ProxyAddress

/**
 * The network proxy of the built-in browser (all WebViews in this process), using the same address as Settings > Network proxy.
 * Android's WebView can be given an app-level proxy separately only when it supports "proxy override" ([ProxyController] of androidx.webkit);
 * when it is not supported, or the proxy is a SOCKS proxy with a username and password (the browser engine does not support SOCKS authentication), the browser connects directly, and the settings page says so.
 * Local and LAN addresses still connect directly; when an HTTP proxy wants a username and password [credentialsFor] answers (see `WebTab`).
 */
object WebProxy {
    /** The situation on the browser side now. */
    enum class Mode {
        /** No proxy set (or the proxy is only for the container): direct connection. */
        Off,
        /** The browser goes through the proxy. */
        Applied,
        /** This phone's WebView does not support a separate proxy: direct connection. */
        Unsupported,
        /** A SOCKS proxy with a username and password cannot be used by the browser: direct connection. */
        SocksWithCredentials,
    }

    private const val TAG = "AiraWebProxy"
    @Volatile private var overridden = false

    /** Decides how the browser connects by the current settings (a pure function, easy to test). */
    fun mode(address: ProxyAddress?, supported: Boolean): Mode = when {
        address == null -> Mode.Off
        !supported -> Mode.Unsupported
        address.socks && address.hasCredentials -> Mode.SocksWithCredentials
        else -> Mode.Applied
    }

    /** The proxy rule notation the browser engine recognises. Some engines recognise SOCKS only as `socks://`, so `socks5://` is tried first. */
    fun rules(address: ProxyAddress): List<String> {
        val host = if (address.host.contains(':')) "[${address.host}]" else address.host
        return if (address.socks) listOf("socks5://$host:${address.port}", "socks://$host:${address.port}")
        else listOf("http://$host:${address.port}")
    }

    /** Whether WebView supports a separate proxy; the query itself loads WebView, so call it on a background thread. */
    fun supported(): Boolean = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) }.getOrDefault(false)

    /** The situation on the browser side now (loads WebView, call it on a background thread). */
    fun mode(): Mode = NetProxy.shared.current().let { mode(it, it != null && supported()) }

    /**
     * Sets (or removes) the proxy on this process's WebViews by the current settings. With no proxy set and none ever set nothing is done (WebView is not loaded for this).
     * Done on the main thread; may be called from any thread.
     */
    fun apply(context: Context) {
        val address = NetProxy.shared.current()
        if (address == null && !overridden) return
        Handler(Looper.getMainLooper()).post {
            runCatching { applyNow(address) }.onFailure { Log.w(TAG, "proxy override failed: ${it.javaClass.simpleName}") }
        }
    }

    private fun applyNow(address: ProxyAddress?) {
        if (!supported()) return
        val controller = ProxyController.getInstance()
        if (mode(address, true) != Mode.Applied || address == null) {
            if (overridden) controller.clearProxyOverride({ it.run() }, {})
            overridden = false
            return
        }
        for (rule in rules(address)) {
            val config = ProxyConfig.Builder().addProxyRule(rule).bypassSimpleHostnames().apply {
                LocalHosts.BYPASS_RULES.forEach { addBypassRule(it) }
            }.build()
            val ok = runCatching { controller.setProxyOverride(config, { it.run() }, {}) }.isSuccess
            if (ok) {
                overridden = true
                return
            }
        }
    }

    /** When the browser asks for a username and password: it answers only when it is the current HTTP proxy asking, and does not answer for other hosts (the site's own login box). */
    fun credentialsFor(host: String?): Pair<String, String>? {
        val p = NetProxy.shared.current() ?: return null
        if (p.socks || !p.hasCredentials || host == null) return null
        if (!host.removeSurrounding("[", "]").equals(p.host, ignoreCase = true)) return null
        return p.user to p.password
    }
}

/** Each tab's main document answers for the proxy at most three times; the next navigation counts again, and after correcting the settings there is no need to close the tab. Used on the main thread only. */
internal class WebProxyAuth {
    private var answers = 0

    fun onPageStarted() { answers = 0 }

    fun credentialsFor(host: String?): Pair<String, String>? {
        val credentials = WebProxy.credentialsFor(host) ?: return null
        if (answers >= 3) return null
        answers++
        return credentials
    }
}

package com.ganguydhrubo.aira.cap.web

import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewDatabase
import com.ganguydhrubo.aira.core.cap.web.WebUrlPolicy

/**
 * Signing out of a site: best effort. The system interface can read only the cookie names by URL, and cannot read path, domain or HttpOnly details,
 * so for every cookie read for this host name and each of its parent domains (up to the registrable domain), one expiry record is written for "host only" and one for "the whole domain",
 * and then the web storage of those origins is cleared. Login on some sites may still remain, and for a complete clear use [logoutAll].
 * [cookies] and [storage] are those of the aira web profile (see [WebTab.cookieManager]); call on the main thread.
 */
class WebLogin(private val cookies: CookieManager, private val storage: WebStorage, private val registry: SiteRegistry?) {

    /** Returns the number of cookies expired (counted by name). */
    fun logout(host: String): Int {
        val h = WebUrlPolicy.host("https://${host.trim()}") ?: return 0
        var expired = 0
        for (d in domainsFor(h)) {
            for (scheme in listOf("https", "http")) {
                val url = "$scheme://$d/"
                val names = cookieNames(cookies.getCookie(url))
                for (name in names) expiryLines(name, d).forEach { cookies.setCookie(url, it) }
                if (scheme == "https") expired += names.size
                storage.deleteOrigin("$scheme://$d")
            }
            storage.deleteOrigin("https://www.$d")
        }
        cookies.flush()
        registry?.remove(h)
        return expired
    }

    /**
     * Signs out of everything and clears web data: all cookies (session cookies included), all web storage, the cache of [views] (the cache is shared by the whole web profile,
     * so giving one view clears all), the HTTP authentication accounts remembered in [database], and the site registry is emptied. Still best effort.
     */
    fun logoutAll(views: List<WebView> = emptyList(), database: WebViewDatabase? = null) {
        cookies.removeSessionCookies(null)
        cookies.removeAllCookies(null)
        cookies.flush()
        storage.deleteAllData()
        views.forEach { runCatching { it.clearCache(true) } }
        database?.let { runCatching { it.clearHttpAuthUsernamePassword() } }
        registry?.clear()
    }

    companion object {
        /** The host name and its parent domains up to the registrable domain; just itself when the registrable domain cannot be recognised. */
        fun domainsFor(host: String): List<String> {
            val top = WebUrlPolicy.registrable(host) ?: return listOf(host)
            val out = mutableListOf<String>()
            var d = host
            while (true) {
                out += d
                if (d == top || !d.contains('.')) break
                d = d.substringAfter('.')
            }
            return out
        }

        /** The names in the Cookie header, de-duplicated, keeping order. */
        fun cookieNames(header: String?): List<String> =
            header.orEmpty().split(';').map { it.substringBefore('=').trim() }.filter { it.isNotEmpty() }.distinct()

        /** Two ways to write one cookie's expiry: one for host only, and one for the whole domain. */
        fun expiryLines(name: String, domain: String) = listOf(
            "$name=; Max-Age=0; Path=/",
            "$name=; Max-Age=0; Path=/; Domain=.$domain",
        )
    }
}

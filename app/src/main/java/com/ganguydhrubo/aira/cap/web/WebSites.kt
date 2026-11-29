package com.ganguydhrubo.aira.cap.web

import android.content.Context
import android.webkit.WebViewDatabase

/** Settings-page operations on the site registry; the registry is the one per process (given by the app, shared by the settings page and the tab pool). */
object WebSites {
    fun registry(context: Context): SiteRegistry = WebOwner.of(context).webSites

    /** The sign-out operation for the settings page: the aira web profile's cookies and web storage. Called on the main thread. */
    fun login(context: Context): WebLogin = WebLogin(WebTab.cookieManager(), WebTab.webStorage(), registry(context))

    /**
     * "Sign out of all and clear web data" on the settings page: even with no open tab the cache must be cleared, so an invisible tab of the same profile is opened temporarily to clear it, and closed after use. Called on the main thread.
     */
    fun logoutAll(context: Context) {
        val tmp = WebTab(context.applicationContext, "clear", "settings")
        try {
            login(context).logoutAll(listOf(tmp.view), WebViewDatabase.getInstance(context))
        } finally {
            tmp.destroy()
        }
    }
}

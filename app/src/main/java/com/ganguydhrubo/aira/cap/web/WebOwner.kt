package com.ganguydhrubo.aira.cap.web

import android.content.Context
import com.ganguydhrubo.aira.cap.web.cdp.WebDevtools

/** The one per process of the web's DevTools session entry, site registry, total tab limit and the page kept in the background: given by the app, shared by the settings page and all tasks. */
interface WebOwner {
    val webDevtools: WebDevtools
    val webSites: SiteRegistry
    /** The total tab limit shared by the tab pools of all tasks. */
    val tabBudget: TabBudget
    /** The page kept running in the background after the task ends (at most one page globally). */
    val pageKeeper: PageKeeper

    companion object {
        fun of(context: Context): WebOwner = context.applicationContext as? WebOwner
            ?: error("the Application (${context.applicationContext.javaClass.name}) must implement WebOwner to give the browser's shared state")
    }
}

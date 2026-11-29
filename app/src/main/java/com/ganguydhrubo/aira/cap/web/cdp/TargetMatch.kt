package com.ganguydhrubo.aira.cap.web.cdp

import com.ganguydhrubo.aira.core.cap.web.cdp.CdpTargetInfo

/** Mapping a tab to a DevTools target: first write a marker in the tab, then evaluate candidate target by target to find it. */
object TargetMatch {
    /** The name of the global variable holding the marker in the page; deleted after it is found. */
    const val KEY = "__airaDevtoolsMark"

    fun markScript(marker: String): String = "window['$KEY']='$marker';1"
    const val READ_SCRIPT = "window['$KEY']||''"
    const val CLEAR_SCRIPT = "delete window['$KEY'];1"

    /**
     * The targets to try one by one: only pages, not connected by another client (has a webSocketDebuggerUrl), and not already claimed by another tab;
     * ones whose URL equals the tab's current URL come first (most likely it).
     */
    fun candidates(targets: List<CdpTargetInfo>, claimed: Set<String>, tabUrl: String?): List<CdpTargetInfo> =
        targets.filter { it.type == "page" && it.webSocketDebuggerUrl != null && it.id !in claimed }
            .sortedBy { if (!tabUrl.isNullOrEmpty() && it.url == tabUrl) 0 else 1 }

    fun isMarker(value: String?, marker: String): Boolean = marker.isNotEmpty() && value == marker
}

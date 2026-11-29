package com.ganguydhrubo.aira.takeover

import android.view.Display
import android.view.accessibility.AccessibilityEvent

/** What the user did on the main screen at the moment of handing back: the number of operations and which page it stopped at (null if unavailable). [url] is the final address when a web takeover is handed back, and null for an app takeover. */
data class HandoverActivity(val inputCount: Int, val stoppedAt: String?, val url: String? = null)

/**
 * During the takeover, counts the user's taps, typing and scrolls on [packageName] on the main screen; one swipe sends many scroll events in a row,
 * and those less than [MERGE_MS] apart count as the same one; text changes in the same input field in a row likewise. A continuous burst counts at most [BURST_CAP_MS],
 * and the part beyond is counted as another one, so that a long swipe or typing is not recorded as only 1. It also records the short name of the last Activity that package switched to, used when the page title cannot be obtained.
 * Events come from the coroutine where the accessibility callback runs, and the reading comes from the coroutine that hands back, so there is a lock.
 */
class HandoverActivityCounter(val packageName: String) {
    private var count = 0
    private var scrollBurst: Burst? = null
    private var typingBurst: Burst? = null
    private var typingSource: Any? = null
    private var activity: String? = null

    val inputCount: Int @Synchronized get() = count
    val lastActivity: String? @Synchronized get() = activity

    @Synchronized
    fun onEvent(displayId: Int, eventPackage: CharSequence?, eventType: Int, className: CharSequence?, timeMs: Long, source: Any? = null) {
        if (displayId != Display.DEFAULT_DISPLAY || eventPackage?.toString() != packageName) return
        when (eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> count++
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                // Changing the input field is a new one
                if (typingSource != source) typingBurst = null
                typingSource = source
                typingBurst = advance(typingBurst, timeMs)
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> scrollBurst = advance(scrollBurst, timeMs)
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ->
                className?.toString()?.substringAfterLast('.')?.takeIf { it.isNotEmpty() }?.let { activity = it }
        }
    }

    private class Burst(val startAt: Long, var lastAt: Long)

    private fun advance(burst: Burst?, timeMs: Long): Burst {
        if (burst != null && timeMs - burst.lastAt < MERGE_MS && timeMs - burst.startAt < BURST_CAP_MS) {
            burst.lastAt = timeMs
            return burst
        }
        count++
        return Burst(timeMs, timeMs)
    }

    companion object {
        const val MERGE_MS = 1_000L
        const val BURST_CAP_MS = 5_000L
    }
}

/**
 * "Where it stopped": the window title is often just the app name, so the page (Activity) short name is used then, and the two are joined only when both exist and differ;
 * when the title cannot be obtained, the page short name is used.
 */
fun stoppedAt(title: String?, appLabel: String?, activity: String?): String? {
    val t = title?.takeIf { it.isNotBlank() }
    if (t == null || t == appLabel) return activity ?: t
    return t
}

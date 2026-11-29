package com.ganguydhrubo.aira.core.tool

/**
 * What must be waited for after one step of a batch finishes and before the next step is done; if several are given, all must hold together. The code only compares literally and does not understand meaning:
 * [appears] the name of some element on the screen contains this text; [gone] no element on the screen contains this text; [place] the foreground App package name (phone) or page address or site (web) contains this text;
 * [stable] the UI has stopped and no longer changes. Waits at most [timeoutMs].
 */
data class Until(
    val appears: String? = null,
    val gone: String? = null,
    val place: String? = null,
    val stable: Boolean = false,
    val timeoutMs: Long = DEFAULT_MS,
) {
    companion object {
        const val DEFAULT_MS = 8_000L
        const val MAX_MS = 20_000L
    }
}

/**
 * The outcome of the wait: [met] the condition holds; when it does not hold, [stopped] says why waiting stopped: [TIMEOUT] the time limit was reached, or an unexpected event seen early:
 * [POPUP] the same App gained a window (a dialog) or the page showed a dialog, [SYSTEM_DIALOG] a window of another package covered it (a permission or system dialog),
 * [APP_SWITCHED] the foreground became another App, [NEW_MESSAGE] the user interjected. [waitedMs] is how long it waited.
 */
data class UntilOutcome(val met: Boolean, val stopped: String?, val waitedMs: Long) {
    companion object {
        const val TIMEOUT = "timeout"
        const val POPUP = "popup"
        const val SYSTEM_DIALOG = "system_dialog"
        const val APP_SWITCHED = "app_switched"
        const val NEW_MESSAGE = "new_message"
    }
}

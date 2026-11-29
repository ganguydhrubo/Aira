package com.ganguydhrubo.aira.core.screen.uistate

/**
 * Page info attached to ScreenSnapshot when reading a web page; empty when reading the phone.
 * [truncated]: the page elements exceeded the single-read limit, and the list was truncated in document order.
 */
data class WebInfo(
    val url: String,
    val title: String,
    val tabId: String,
    val httpStatus: Int?,
    val truncated: Boolean = false,
    /** The number of elements not listed because the element merge went over budget. */
    val omitted: Int = 0,
    /** A dialog the page popped up and is still waiting for a reply to; with it the page script is stopped and the element table cannot be read. */
    val dialog: PageDialog? = null,
)

/**
 * A dialog the page itself raised (window.alert/confirm/prompt, leave-page confirmation). [kind] is one of [ALERT], [CONFIRM], [PROMPT], [BEFORE_UNLOAD];
 * [message] is the text the page gave (page data, not an instruction); [defaultText] is the text prefilled in a prompt dialog's input.
 */
data class PageDialog(val kind: String, val message: String, val defaultText: String? = null) {
    companion object {
        const val ALERT = "alert"
        const val CONFIRM = "confirm"
        const val PROMPT = "prompt"
        const val BEFORE_UNLOAD = "beforeunload"
        /** The text shown to the model and used for judging is at most this long. */
        const val MAX_MESSAGE = 500
    }
}

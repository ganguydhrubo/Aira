package com.ganguydhrubo.aira.cap.phone.setup

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * When a task wants to use the phone but the built-in helper is not running, a hand is raised: the conversation page puts a line "Go to settings" below that turn's question and answer.
 * Web and file tasks never come here. One is built by [com.ganguydhrubo.aira.cap.phone.PhoneServices], shared by tasks and the conversation page.
 */
class PhoneSetupPrompt(context: Context) {
    /** The run that found the phone not ready: the conversation it is in, and (when the run record can be opened) its id; the conversation page uses this to hang the prompt under that turn. */
    data class Need(val conversationId: String?, val runId: String?)

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _needed = MutableStateFlow<Need?>(null)
    val needed: StateFlow<Need?> = _needed.asStateFlow()

    fun request(conversationId: String?, runId: String?) {
        _needed.value = Need(conversationId, runId)
    }

    fun clear() {
        _needed.value = null
    }

    /** The guide opens automatically the first time; once seen (completed or tapped "Later") it no longer opens automatically. */
    fun guideSeen(): Boolean = prefs.getBoolean(SEEN, false)

    fun markGuideSeen() {
        prefs.edit().putBoolean(SEEN, true).apply()
    }

    private companion object {
        const val PREFS = "phone_setup"
        const val SEEN = "guide_seen"
    }
}

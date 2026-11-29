package com.ganguydhrubo.aira.core.frontdesk

/**
 * Checking the user's original words (words) in front desk tools, supplied by the entry point (chat page, call). The stretch the front desk gives is used only for checking: whichever sentence the user actually said that it falls in,
 * that whole sentence is what is handed to the background; picking a fragment cannot change the user's meaning ("do not delete those photos" picked as "delete those photos" still hands over the whole sentence).
 * One sentence can start several jobs: each carries the whole sentence, and the front desk's titles and notes say which part each does.
 */
interface DeskWords {
    /** Which sentence the user said (this turn or earlier) that [fragment] falls in; returns that whole sentence, null if it does not match. Used for dispatch, adding words and answering. */
    fun said(fragment: String): String?

    /** Recognises only what the user said this turn: when [fragment] falls in this turn's words returns that whole sentence, otherwise null. Used for cancel: stopping a task must be what the user wants right now. */
    fun saidNow(fragment: String): String?

    companion object {
        /** This turn was not started by the user (the front desk is giving a report): recognises no words at all, so the user's old words cannot be used to dispatch, add words, answer or cancel. */
        val None: DeskWords = object : DeskWords {
            override fun said(fragment: String): String? = null
            override fun saidNow(fragment: String): String? = null
        }
    }
}

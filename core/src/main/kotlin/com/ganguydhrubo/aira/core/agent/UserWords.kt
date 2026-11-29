package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.screen.user.UserScreenMessage
import com.ganguydhrubo.aira.core.tool.ToolDispatcher

/**
 * The user's own words in one sentence (the opening, an interjection, an answer to a follow-up, and the words the front desk checks for dispatch share one convention). Language hints and the answer's language check look only at the words he typed this time ([typed]);
 * quotes for memory and skills and the original words checked when the front desk dispatches also accept what he quoted of what he said himself ([said]); a quoted answer of Aira does not count.
 */
object UserWords {
    /**
     * [text] is the sentence with the screen note removed (see [UserScreenTurns]); then the browser page's page note ([ToolDispatcher.userWords]),
     * the quoted part at the very front ([QuoteMessage]) and the attachment lines at the end ([AttachmentLines]) are removed in turn. When none exist it is the original words; empty when only a part was quoted, only text was selected, or only an attachment was carried.
     */
    fun typed(text: String, tools: ToolDispatcher): String = typed(tools.userWords(text))

    /** Besides [typed], when what is quoted is something the user said himself, the quoted part counts too (the chat page quotes what he typed at the time), placed in front; when an answer of Aira is quoted there is only [typed]. */
    fun said(text: String, tools: ToolDispatcher): String = said(tools.userWords(text))

    /**
     * The convention the front desk uses: the front desk has no tool dispatcher, so the screen note ([UserScreenMessage]) and the browser page's page note ([AttachedPage]) are both removed first, then the same as [said].
     * A quoted answer of Aira and attachment lines are not counted as what the user said, and fail the check when the front desk dispatches.
     */
    fun saidToDesk(text: String): String = said(AttachedPage.words(UserScreenMessage.parse(text).words))

    /** [text] has had each capability's descriptions removed. */
    private fun typed(text: String): String = AttachmentLines.words(QuoteMessage.words(text))

    private fun said(text: String): String {
        val own = QuoteMessage.parse(text).quote?.takeIf { it.from == QuoteMessage.From.You }?.text
        return listOfNotNull(own, typed(text)).filter { it.isNotBlank() }.joinToString("\n")
    }
}

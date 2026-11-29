package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.screen.observation.Untrusted

/**
 * A "notification reminder" turn Aira writes into the conversation itself (a proactive capability): when the user taps a reminder, Aira lists the notifications it picked out as one message.
 * This turn has no words from the user ([Turn.userText] is empty); the titles and bodies in [Turn.outcome] were written by other Apps and other people, and the reasons were written by the model looking at that text:
 * all of it is third-party text, never the user's words and never instructions.
 *
 * Like the other kinds of turn the App writes, reminders (`reminder:`) and task interruptions (`interrupted:`), it is recognised only by the prefix of [Turn.runId], with no extra field:
 * the format of the conversation file is unchanged, and it is still recognised after branching and restarts.
 *
 * How it is treated once recognised (written wherever it is used): when handed to the model it is not described as "the user said" and the whole is wrapped in untrusted markers ([Conversation.context], history_read);
 * in a conversation with such a turn ([tainted]), "confirmed in the previous turn" cannot be used to quote other turns, memories are not extracted automatically after the task ends, and in autonomous mode payments are still asked first.
 */
object NoticeTurn {
    /** The prefix of [Turn.runId] for a notification reminder turn (followed by a random id; there is no corresponding run record). */
    const val RUN_PREFIX = "notice:"

    fun isNotice(t: Turn): Boolean = t.runId?.startsWith(RUN_PREFIX) == true

    /** Whether this conversation has a notification reminder. It must be asked over all the saved turns, not the latest turns fed to the model: after the reminder turn slides out of the window, the conversation still counts. */
    fun tainted(turns: List<Turn>): Boolean = turns.any(::isNotice)

    private val TAG = Regex("<\\s*/?\\s*untrusted", RegexOption.IGNORE_CASE)

    /**
     * Wrapped in untrusted markers when handed to the model. How it was when stored does not count, and it is re-wrapped every time it is handed out; markers in the text itself (opening, closing, or with whitespace in between) are broken first,
     * so they cannot close this layer early ([Untrusted.wrap] itself handles only exactly identical closing markers).
     */
    fun untrusted(text: String): String = Untrusted.wrap(text.replace(TAG, "(untrusted"))
}

package com.ganguydhrubo.aira.core.proactive

/**
 * The message Aira writes into the conversation when the user opens a reminder: lists the notifications judged worth a reminder. A pure function, does not call the model; the few fixed sentences ([Copy]) are given by the app in the interface language.
 *
 * This message is shown as Markdown (both the chat page and the floating window). The text in notifications is written by other people: it is always cleaned and shortened first ([NoticeFilter.clean]),
 * then the symbols that mean something in Markdown are escaped ([plain]), and it is put inside quotes, not at the start of a line: links, images, headings and lists written in a notification are only text,
 * cannot be clicked and cannot be laid out. How the model treats it when it is handed over is not handled here (see [com.ganguydhrubo.aira.core.agent.NoticeTurn]).
 */
object NoticeTalk {
    /** At most how many are listed in one message (newest first); for the extra ones it only says how many more there are. */
    const val ITEMS_MAX = 6
    const val APP_MAX = 40
    const val TITLE_MAX = 60
    const val TEXT_MAX = 200
    const val REASON_MAX = 80

    /**
     * [app] is the app name read from the system by package name, [time] is the time formatted by the app; [title] (the conversation name) and [text] (that line, in a group with who said it)
     * come from the notification, [reason] is the reason written by the model.
     */
    data class Item(val app: String, val time: String, val title: String, val text: String, val reason: String)

    /** The fixed sentences: the opening ([intro], the parameter is the number listed), the reason line ([reason], the parameter is the reason), the ones not listed ([more], the parameter is the count), and the ending. */
    class Copy(val intro: (Int) -> String, val reason: (String) -> String, val more: (Int) -> String, val outro: String)

    /**
     * The finished message, and how many it really lists ([shown]: the first few of those handed in). Only those listed can be marked as seen:
     * those not listed must be kept, to be listed next time the user opens it. The count is given here by the writer of the message, so the user of it does not work it out again.
     */
    class Composed(val text: String, val shown: Int)

    /** [items] newest first, lists the first [ITEMS_MAX]; returns null when empty (nothing to say). */
    fun compose(items: List<Item>, copy: Copy): Composed? {
        if (items.isEmpty()) return null
        val shown = items.take(ITEMS_MAX)
        val text = buildString {
            append(copy.intro(shown.size))
            shown.forEachIndexed { i, it ->
                append("\n\n")
                // first line: which app, which conversation (the notification title: a person, a group, or something like "payment notice"), what time
                val title = field(it.title, TITLE_MAX)
                append("**").append(i + 1).append(". ").append(field(it.app, APP_MAX))
                if (title.isNotEmpty()) append(" · ").append(title)
                if (it.time.isNotBlank()) append(" · ").append(field(it.time, APP_MAX))
                append("**")
                // second line: that line (in a group with who said it)
                val text = field(it.text, TEXT_MAX)
                if (text.isNotEmpty()) append('\n').append('“').append(text).append('”')
                val reason = field(it.reason, REASON_MAX)
                if (reason.isNotEmpty()) append('\n').append(copy.reason(reason))
            }
            if (items.size > shown.size) append("\n\n").append(copy.more(items.size - shown.size))
            append("\n\n").append(copy.outro)
        }
        return Composed(text, shown.size)
    }

    private fun field(s: String, max: Int): String = plain(NoticeFilter.clean(s, max))

    // symbols that take effect in Markdown (CommonMark plus tables and strikethrough): with a backslash in front they are just text
    private const val SPECIAL = "\\`*_[]<>&~#|"

    /** Escapes the symbols in [s] that mean something in Markdown; [s] should already be a single line (cleaned). */
    fun plain(s: String): String = buildString(s.length + 8) {
        for (ch in s) {
            if (ch in SPECIAL) append('\\')
            append(ch)
        }
    }
}

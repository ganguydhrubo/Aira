package com.ganguydhrubo.aira.core.agent

/**
 * How a sentence is written when the user's words quote an earlier message: the first line says whose words are quoted (fixed English the model understands at a glance; the chat page recognises this line),
 * then each line starting with "> " is the quoted content, and after a blank line come the words the user said this time. For example
 * ```
 * > [Quoting your earlier reply]
 * > Light rain tomorrow morning...
 *
 * Should I take an umbrella
 * ```
 * This sentence is stored into the conversation as it is and handed to the task (the same for a new task and an interjection), and what the model sees is exactly this; from it the chat page draws the quoted content as a small pale block above the bubble.
 * The quoted part: the language hint and the answer's language check do not count it; quotes for memory and skills count only when what is quoted is the user's own words (see [UserWords]). Words in old conversations have no such line and are shown as they were.
 */
object QuoteMessage {
    /** Whose words are quoted: Aira's answer, or something the user said before. */
    enum class From(val header: String) {
        Aira("> [Quoting your earlier reply]"),
        You("> [Quoting my earlier message]"),
    }

    /** At most this many characters of the quoted content are given to the model; the rest is cut off with "..." at the end. */
    const val MAX_CHARS = 1000

    data class Quote(val from: From, val text: String)

    /** A sentence taken apart: [quote] is the quoted one (null if nothing quoted), [words] is what the user said this time (the original words if nothing quoted). */
    data class Parsed(val quote: Quote?, val words: String)

    /** The quoted content: leading and trailing whitespace removed, truncated beyond [MAX_CHARS] with "..." added. */
    fun clip(text: String): String {
        val t = text.trim()
        return if (t.length <= MAX_CHARS) t else t.take(MAX_CHARS).trimEnd() + "…"
    }

    /** The quote first and the words after; when there is no quote or the quoted content is empty it is the original words. */
    fun compose(quote: Quote?, words: String): String {
        val body = quote?.let { clip(it.text) }?.takeIf { it.isNotEmpty() } ?: return words
        val block = (listOf(quote.from.header) + body.lines().map { if (it.isBlank()) ">" else "> $it" }).joinToString("\n")
        return if (words.isEmpty()) block else "$block\n\n$words"
    }

    fun parse(text: String): Parsed {
        val lines = text.lines()
        val from = From.entries.firstOrNull { it.header == lines.firstOrNull()?.trim() } ?: return Parsed(null, text)
        var i = 1
        val quoted = mutableListOf<String>()
        while (i < lines.size && lines[i].startsWith(">")) {
            quoted += lines[i].removePrefix(">").removePrefix(" ")
            i++
        }
        return Parsed(Quote(from, quoted.joinToString("\n").trim()), lines.drop(i).joinToString("\n").trim())
    }

    /** The words after removing the quote; returned as they are if nothing was quoted. */
    fun words(text: String): String = parse(text).words
}

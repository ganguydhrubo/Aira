package com.ganguydhrubo.aira.core.agent

/**
 * How a sentence is written when the user asks Aira about the page they are looking at in Aira's browser: the first part says which page (fixed English the model understands at a glance;
 * the chat page and cards recognise this part), followed by a blank line and then what the user said this time (as it is). For example
 * ```
 * [Web page I'm viewing in Aira's browser. It is attached to this task as your current web tab.]
 * Title: Noise-cancelling headphones - Search results
 * URL: https://shop.example.com/s?k=noise-cancelling+headphones
 * Selected text:
 * | In-ear noise-cancelling headphones B2 Pro
 * [End of page]
 *
 * Pick one under 700 from this page
 * ```
 * This sentence is stored into the conversation as it is and handed to the task, and what the model sees is exactly this; a task started from a browser page carries it, and so does an interjection carrying newly selected text.
 * Language hints, the answer's language check and memory quotes recognise only the text the user typed after the note ([words]).
 * Each line of selected text starts with "| ", which keeps it apart from the other lines of the note; the page title and the selected text are both shortened.
 */
object AttachedPage {
    const val HEADER = "[Web page I'm viewing in Aira's browser. It is attached to this task as your current web tab.]"
    const val END = "[End of page]"
    private const val TITLE = "Title: "
    private const val URL = "URL: "
    private const val SELECTED = "Selected text:"
    private const val SELECTED_LINE = "| "

    /** The page title is at most this many characters. */
    const val MAX_TITLE = 200

    /** At most this many characters of selected text are given to the model; the rest is cut off with "..." at the end. */
    const val MAX_SELECTION = 2000

    /** The URL is at most this long (extremely long tracking parameters are not carried in full). */
    const val MAX_URL = 1000

    /** The page being viewed: [selection] is the text the user selected, null if none. */
    data class Page(val url: String, val title: String, val selection: String? = null)

    /** A sentence taken apart: [page] is that page (null if not carried), [words] is what the user said this time (the original words if not carried). */
    data class Parsed(val page: Page?, val words: String)

    /** The note comes first and the words after; when the words are empty there is only the note. */
    fun compose(page: Page, words: String): String {
        val lines = mutableListOf(HEADER)
        oneLine(page.title).take(MAX_TITLE).takeIf(String::isNotEmpty)?.let { lines += TITLE + it }
        lines += URL + oneLine(page.url).take(MAX_URL)
        clip(page.selection)?.let { sel ->
            lines += SELECTED
            sel.lines().forEach { lines += SELECTED_LINE + it }
        }
        lines += END
        val block = lines.joinToString("\n")
        val w = words.trim()
        return if (w.isEmpty()) block else "$block\n\n$w"
    }

    fun parse(text: String): Parsed {
        val lines = text.lines()
        if (lines.firstOrNull()?.trim() != HEADER) return Parsed(null, text)
        val end = lines.indexOfFirst { it.trim() == END }
        if (end < 0) return Parsed(null, text)
        var title = ""
        var url = ""
        val selected = mutableListOf<String>()
        var inSelection = false
        for (l in lines.subList(1, end)) {
            when {
                inSelection && l.startsWith(SELECTED_LINE.trimEnd()) -> selected += l.removePrefix(SELECTED_LINE.trimEnd()).removePrefix(" ")
                l.startsWith(TITLE) -> title = l.removePrefix(TITLE)
                l.startsWith(URL) -> url = l.removePrefix(URL)
                l.trim() == SELECTED -> inSelection = true
            }
        }
        val selection = selected.joinToString("\n").trim().ifEmpty { null }
        return Parsed(Page(url.trim(), title.trim(), selection), lines.drop(end + 1).joinToString("\n").trim())
    }

    /** The words after removing the page note; returned as they are if none was carried. */
    fun words(text: String): String = parse(text).words

    /** This sentence carries a page note. */
    fun has(text: String): Boolean = text.lineSequence().firstOrNull()?.trim() == HEADER

    /** Selected text: trailing and leading whitespace removed, trailing whitespace removed per line, truncated beyond [MAX_SELECTION] with "..." added; null if empty. The note's end line does not appear in it. */
    fun clip(selection: String?): String? {
        val t = selection?.lines()?.joinToString("\n") { it.trimEnd() }?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val cut = if (t.length <= MAX_SELECTION) t else t.take(MAX_SELECTION).trimEnd() + "…"
        return cut.replace(END, "[End]")
    }

    private fun oneLine(s: String) = s.replace(Regex("\\s+"), " ").trim()
}

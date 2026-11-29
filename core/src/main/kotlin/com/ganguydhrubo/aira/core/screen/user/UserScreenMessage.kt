package com.ganguydhrubo.aira.core.screen.user

/**
 * How a user's message carrying his current screen is written: a line on its own `[[screen:<number>]]`, and the other lines are the note (may be absent).
 * The message is stored in the conversation, handed to the task, used as an interjection or an answer as usual; the conversation page and cards draw it as a screenshot bubble accordingly, and when given to the model it is replaced by a description (see [UserScreenPrompt]).
 */
object UserScreenMessage {
    private val LINE = Regex("^\\[\\[screen:([A-Za-z0-9_-]{1,64})]]$")

    /** Split a message: [screens] are the screen numbers it carries (in order of appearance), [words] is the note (trimmed at both ends, empty string if none). */
    data class Parsed(val screens: List<String>, val words: String) {
        val hasScreen: Boolean get() = screens.isNotEmpty()
    }

    fun line(id: String): String {
        require(LINE.matches("[[screen:$id]]")) { "bad screen id" }
        return "[[screen:$id]]"
    }

    /** The screen line first, the note after; when the note is empty only that line. */
    fun compose(id: String, words: String): String = listOf(line(id), words.trim()).filter(String::isNotEmpty).joinToString("\n")

    fun parse(text: String): Parsed {
        val screens = mutableListOf<String>()
        val rest = mutableListOf<String>()
        for (l in text.lines()) {
            val m = LINE.matchEntire(l.trim())
            if (m != null) screens += m.groupValues[1] else rest += l
        }
        return Parsed(screens, if (screens.isEmpty()) text.trim() else rest.joinToString("\n").trim())
    }

    fun has(text: String): Boolean = text.lineSequence().any { LINE.matches(it.trim()) }
}

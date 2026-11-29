package com.ganguydhrubo.aira.core.agent

/**
 * How attachments are written in the user's words: at the end of the message, one line per attachment "Attachment: /workspace/inbox/<name>(<size>)", and these lines are stored in the conversation and handed to the task as they are.
 * The chat page draws attachments as photo tiles and file cards from them (the app's AttachmentMessage); language hints, the answer's language check, and memory and skill quotes do not count these lines (see [UserWords]).
 * Messages in old conversations are written the same way.
 */
object AttachmentLines {
    private const val PREFIX = "Attachment: "

    /** The name may contain parentheses ("report (1).csv"): the size is taken only from the last pair of parentheses as "number + B/KB/MB"; the path is under /workspace in the sandbox. Also reads the prefix that chats saved by version 0.1.53 and older used; that prefix is never written. */
    private val LINE = Regex("^(?:Attachment: |\u9644\u4ef6:)(/workspace/.+)\\((\\d+(?:\\.\\d+)? (?:B|KB|MB))\\)$")

    /** A sentence taken apart: [files] is each attachment's path and the size written in the message ("2 KB"), in order of appearance; [words] is the words other than the attachment lines (leading and trailing whitespace removed). */
    data class Parsed(val files: List<Pair<String, String>>, val words: String)

    fun sizeLabel(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${(bytes + 512) / 1024} KB"
        else -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    fun composeBytes(text: String, files: List<Pair<String, Long>>): String =
        compose(text, files.map { (path, bytes) -> path to sizeLabel(bytes) })

    fun line(path: String, size: String): String = "$PREFIX$path($size)"

    /** The words first, then one line per attachment; when the words are empty there are only attachment lines. */
    fun compose(text: String, files: List<Pair<String, String>>): String =
        (listOf(text).filter { it.isNotEmpty() } + files.map { (p, s) -> line(p, s) }).joinToString("\n")

    fun parse(text: String): Parsed {
        val files = mutableListOf<Pair<String, String>>()
        val rest = mutableListOf<String>()
        for (l in text.lines()) {
            val m = LINE.matchEntire(l.trim())
            if (m != null) files += m.groupValues[1] to m.groupValues[2] else rest += l
        }
        if (files.isEmpty()) return Parsed(emptyList(), text.trim())
        return Parsed(files, rest.joinToString("\n").trim())
    }

    /** The words after removing the attachment lines; returned as they are if there are no attachment lines. */
    fun words(text: String): String = parse(text).let { if (it.files.isEmpty()) text else it.words }
}

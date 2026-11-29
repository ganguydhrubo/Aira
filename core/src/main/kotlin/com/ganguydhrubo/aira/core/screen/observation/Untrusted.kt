package com.ganguydhrubo.aira.core.screen.observation

/**
 * The fixed marker put around untrusted content (web page body and script results, network responses, answers from another AI, words from channels) when handing it to the model.
 * It is applied once, only where the capability builds this observation and writes the tool result; later trimming and compaction do not wrap it again; what the marker means is explained once in the system prompt.
 * The end marker inside the body is escaped, so the body cannot close this layer early. What the ledger records is the original text without the marker.
 */
object Untrusted {
    const val OPEN = "<untrusted>"
    const val CLOSE = "</untrusted>"
    const val OVERHEAD = 2 + OPEN.length + CLOSE.length

    /** Apply the marker; an empty one is returned as is. */
    fun wrap(text: String): String = if (text.isEmpty()) text else "$OPEN\n" + text.replace(CLOSE, "<\\/untrusted>") + "\n$CLOSE"

    /** The whole wrapped field must still meet the length limit declared by the tool. */
    fun wrapWithin(text: String, maxChars: Int): String {
        require(maxChars >= OVERHEAD)
        val escaped = text.replace(CLOSE, "<\\/untrusted>")
        return if (escaped.isEmpty()) escaped else "$OPEN\n${escaped.take(maxChars - OVERHEAD)}\n$CLOSE"
    }
}

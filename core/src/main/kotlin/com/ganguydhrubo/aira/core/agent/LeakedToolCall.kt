package com.ganguydhrubo.aira.core.agent

/**
 * A tool call that leaked into the reply body: some inference services occasionally fail to parse the model's tool call, and the call comes back as text as it was.
 * Such a reply is not an answer and cannot be handed to the user.
 *
 * It recognises only common tool-call markers, and a name of one of Aira's tools (as a whole word) must appear after the marker: an answer that talks about these formats themselves does not count.
 * It only judges, and neither parses nor executes the call in the text.
 */
internal object LeakedToolCall {
    /** Markers commonly used when a model writes a tool call. */
    private val MARKERS = listOf(
        "<tool_call>", "<function=",
        "<|python_tag|>",
        "[TOOL_CALLS]",
        "<\uFF5Ctool\u2581calls\u2581begin\uFF5C>", "<\uFF5Ctool\u2581call\u2581begin\uFF5C>",
        "<|tool_calls_section_begin|>", "<|tool_call_begin|>",
    )

    /**
     * Returns the name of a tool in [toolNames] when a call to it leaked into [text]; null if none.
     * Only tool names appearing after the first call marker are looked at, taking the earliest: words before the marker that share a name with a tool, such as wait or find, do not count.
     */
    fun find(text: String, toolNames: Collection<String>): String? {
        val start = MARKERS.mapNotNull { m -> text.indexOf(m).takeIf { it >= 0 } }.minOrNull() ?: return null
        return toolNames.filter { it.isNotEmpty() }
            .mapNotNull { name -> wholeWord(name).find(text, start)?.let { name to it.range.first } }
            .minByOrNull { it.second }?.first
    }

    private fun wholeWord(name: String) = Regex("(?<![A-Za-z0-9_])" + Regex.escape(name) + "(?![A-Za-z0-9_])")
}

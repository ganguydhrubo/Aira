package com.ganguydhrubo.aira.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Reads the JSON a model returns on request (check conclusions, route matches, memory changes...). Different models return different shapes: wrapped in a code block, a few sentences before and after,
 * thinking a while before giving it, an object followed by an explanation with curly braces, keys in different case or spelling. All of these are tolerated here;
 * when it really cannot be read, ask once more, stating plainly that only JSON is wanted ([completeParsed]).
 */
object ModelJson {
    private val lenient = Json { isLenient = true; ignoreUnknownKeys = true }

    /** The first brace-balanced fragment of the reply that can be read as a JSON object (brackets inside strings do not count); null if none. */
    fun firstObject(text: String): JsonObject? {
        var from = text.indexOf('{')
        while (from >= 0) {
            val end = balancedEnd(text, from)
            if (end > from) {
                val obj = try { lenient.parseToJsonElement(text.substring(from, end + 1)) as? JsonObject } catch (e: Exception) { null }
                if (obj != null) return obj
            }
            from = text.indexOf('{', from + 1)
        }
        return null
    }

    /** The position of the balanced } starting from the { at [start]; -1 when it cannot be balanced. */
    private fun balancedEnd(s: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until s.length) {
            val c = s[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> if (--depth == 0) return i
            }
        }
        return -1
    }

    /** Key names are compared after removing case, underscores, hyphens and spaces (the spelling differences among verdict, Verdict, final_verdict). */
    private fun key(k: String) = k.lowercase().filter { it.isLetterOrDigit() }

    /** Looks in order through [names] (different spellings are also recognised); null if none. */
    fun JsonObject.field(vararg names: String): JsonElement? {
        for (n in names) {
            this[n]?.let { return it }
            val want = key(n)
            entries.firstOrNull { key(it.key) == want }?.let { return it.value }
        }
        return null
    }

    /** The extra sentence added when the first attempt cannot be read. */
    const val JSON_ONLY = "The previous reply could not be read as JSON. Output only one JSON object, with no code block markers and no other text, in the format given by the system prompt."

    /**
     * Calls the model once and reads the reply with [parse]; if it cannot be read, that reply and [JSON_ONLY] are appended and asked once more. null if both fail.
     * A model error (an exception) is thrown to the caller as usual.
     */
    suspend fun <T : Any> completeParsed(model: ChatModel, system: String, messages: List<Message>, parse: (String) -> T?): T? {
        val first = model.complete(system, messages, emptyList())
        val firstText = first.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        parse(firstText)?.let { return it }
        val retry = messages + Message(Role.Assistant, listOf(Part.Text(firstText.ifBlank { "(empty)" })), Author.Aira) +
            Message(Role.User, listOf(Part.Text(JSON_ONLY)), Author.Aira)
        val second = model.complete(system, retry, emptyList())
        return parse(second.parts.filterIsInstance<Part.Text>().joinToString("") { it.text })
    }
}

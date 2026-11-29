package com.ganguydhrubo.aira.core.proactive

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Reads the model's reply for the proactive ability (judging, summarising): only the last JSON value at the end of the reply is accepted, that is the model's conclusion.
 * Even if the earlier parts (the thinking, repeated notifications) have an object that looks like an answer, it does not count: notifications are written by third parties, and a repeated "answer" may be an injection.
 * A pure function; only standard JSON is accepted: an unquoted value can only be a number, true, false, null (kotlinx does not check this when reading the tree, so it is checked separately here),
 * and prose ending with `[n1, n2]` is not an array.
 */
internal object ReplyJson {
    /** A reply longer than this is not read (the whole batch fails). */
    const val MAX_CHARS = 32_000
    /** When looking for the ending value, at most this many starting points are tried; more than that counts as unreadable. */
    const val MAX_STARTS = 200

    private val strict = Json

    sealed interface Ending {
        /** The reply ends with this JSON object or array (the outermost one). */
        data class Value(val element: JsonElement) : Ending
        /** The reply does not end with a JSON value (the last character is not `}` / `]`, or the ending part cannot be read as one value). */
        data object None : Ending
        /** Too many starting points, not all were tried: counts as unreadable. */
        data object GaveUp : Ending
    }

    /** Strips whitespace at both ends, an opening code-block marker line (``` or ```json) and a closing ```, then strips whitespace once more. Each end is looked at separately (when the model thinks first and then gives a code block, there is no marker at the start). */
    fun normalise(raw: String): String {
        var s = raw.trim()
        if (s.startsWith(FENCE)) {
            val nl = s.indexOf('\n')
            val tag = (if (nl < 0) s else s.substring(0, nl)).substring(FENCE.length).trim()
            if (tag.isEmpty() || tag.equals("json", ignoreCase = true)) s = if (nl < 0) "" else s.substring(nl + 1)
        }
        s = s.trimEnd()
        if (s.endsWith(FENCE)) s = s.substring(0, s.length - FENCE.length)
        return s.trim()
    }

    /**
     * The JSON value at the end of [text] (already [normalise]d): when it ends with `}` it looks for the outermost object that ends exactly at the end, when it ends with `]` the outermost array.
     * It tries each `{` / `[` from left to right, and the first one where "from it to the end is exactly one such value" is the one; at most [MAX_STARTS] are tried.
     */
    fun ending(text: String): Ending {
        val open = when (text.lastOrNull()) {
            '}' -> '{'
            ']' -> '['
            else -> return Ending.None
        }
        var tried = 0
        var from = text.indexOf(open)
        while (from >= 0) {
            if (++tried > MAX_STARTS) return Ending.GaveUp
            val e = try { strict.parseToJsonElement(text.substring(from)) } catch (e: Exception) { null }
            if (e != null && (if (open == '{') e is JsonObject else e is JsonArray) && standard(e)) return Ending.Value(e)
            from = text.indexOf(open, from + 1)
        }
        return Ending.None
    }

    private const val FENCE = "```"

    private val NUMBER = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")

    /** Unquoted values are all numbers, true, false, null. Not recursive (even very deep nesting will not overflow the stack). */
    private fun standard(root: JsonElement): Boolean {
        val stack = ArrayDeque<JsonElement>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            when (val e = stack.removeLast()) {
                is JsonObject -> e.values.forEach(stack::addLast)
                is JsonArray -> e.forEach(stack::addLast)
                is JsonPrimitive -> if (!e.isString && e.content != "true" && e.content != "false" && e.content != "null" &&
                    !NUMBER.matches(e.content)) return false
            }
        }
        return true
    }
}

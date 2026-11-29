package com.ganguydhrubo.aira.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Some models spit tool-call markup that should have gone through the `tool_calls` channel straight into the body:
 * the DSML of DeepSeek V3.2 / V4 (`<|DSML|invoke name="...">...`, with full-width bars), and `<tool_call>{...}</tool_call>` of the Qwen kind.
 * Handed to the UI as it is, it shows as a heap of `<||DSML|| calls>` garbage, and is recorded in the history as body text.
 *
 * This does two things, in the order restore first, then strip:
 * 1. What can be restored into a tool call is restored (parameters are turned into strings or JSON values by the `string` flag) and handed to the tool engine to run as usual;
 * 2. For DSML that cannot be restored only the markup is stripped, keeping the body outside the markup; a `<tool_call>` block that cannot be restored is left as it is,
 *    and the missed-call check of AgentLoop (LeakedToolCall) sends it back once, so it is not handed out as an answer.
 *
 * It acts only when markup really appears in the body; a normal answer is not changed by a single character (see the changed check of [repair]).
 * A `<tool_call>` block written in pairs in an answer whose content is valid call JSON is treated as a call; this is a deliberate trade-off:
 * showing garbage to the user costs more; when a tool that does not exist is called, the tool engine reports the error as usual.
 */
object LeakedToolMarkup {
    data class Invocation(val name: String, val argsJson: String)

    /** [text] is the body left after stripping the markup; [calls] are the tool calls restored from the markup (may be empty). */
    data class Scan(val text: String, val calls: List<Invocation>)

    /** The vertical bar is written two ways: full-width (U+FF5C) and half-width `|`, and a leak may write one or two of them. */
    private const val B = "[\uFF5C|]"

    private fun bars(prefix: String) = prefix + B + "{1,2}\\s*DSML\\s*" + B + "{1,2}"

    private val INVOKE = Regex(
        bars("<") + "\\s*invoke\\s+name\\s*=\\s*\"([^\"]*)\"\\s*>(.*?)</" + B + "{1,2}\\s*DSML\\s*" + B + "{1,2}\\s*invoke\\s*>",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val PARAM = Regex(
        bars("<") + "\\s*parameter\\s+name\\s*=\\s*\"([^\"]*)\"(?:\\s+string\\s*=\\s*\"(true|false)\")?\\s*>(.*?)</" +
            B + "{1,2}\\s*DSML\\s*" + B + "{1,2}\\s*parameter\\s*>",
        RegexOption.DOT_MATCHES_ALL,
    )

    /** Remaining paired or lone markup (the outer `calls`, `function_calls` and so on) is all removed. */
    private val TAG = Regex("</?" + B + "{1,2}\\s*DSML\\s*" + B + "{1,2}[^>]*>")

    /** The Qwen kind: `<tool_call>{"name":...,"arguments":...}</tool_call>`. */
    private val TOOL_CALL_BLOCK = Regex(
        "<tool_call>\\s*(.*?)\\s*</tool_call>",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val PIPE_TOOL_CALL_BLOCK = Regex(
        "<" + B + "{1,2}tool_call" + B + "{1,2}\\s*>(.*?)</" + B + "{1,2}tool_call" + B + "{1,2}\\s*>",
        RegexOption.DOT_MATCHES_ALL,
    )

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Common in streaming: the markup has just begun (`<|`, `<||DSML`, `<||DSML|| invoke name="pho`, all with full-width bars).
     * Only a half-markup that starts with a vertical bar and is followed by the first few letters of DSML is recognised; it does not match normal text (`a<b this talks about DSML` does not count).
     */
    private val PARTIAL_TAIL = Regex("^/?" + B + "{1,2}\\s*(?:D(?:S(?:M(?:L.*)?)?)?)?$", RegexOption.DOT_MATCHES_ALL)

    /** For streaming preview: on every frame, strip the part of the markup already received, so the user does not watch garbage flash by. */
    fun stripMarkup(text: String): String = scan(text).text

    /** Scans a body: strips markup and restores calls. When there is no markup it is returned as it is and the calls are empty. */
    fun scan(text: String): Scan {
        if (text.isEmpty()) return Scan(text, emptyList())
        var rest = text
        val calls = mutableListOf<Invocation>()

        // 1. DSML: first extract whole invoke blocks, then extract parameters by parameter
        if (rest.contains("DSML", ignoreCase = true)) {
            for (m in INVOKE.findAll(rest)) {
                val name = m.groupValues[1].trim()
                if (name.isEmpty()) continue
                calls += Invocation(name, paramsJson(m.groupValues[2]))
            }
            if (calls.isNotEmpty()) rest = rest.replace(INVOKE, " ")
            rest = TAG.replace(rest, " ")
        }

        // 2. <tool_call>{...}</tool_call> (the content is JSON, maybe one object or a list)
        rest = extractJsonBlocks(rest, TOOL_CALL_BLOCK, calls)
        rest = extractJsonBlocks(rest, PIPE_TOOL_CALL_BLOCK, calls)

        // Streaming preview: a half-markup at the end that has not been received in full (<|DSML|, <|...) must not be shown either
        val lt = rest.lastIndexOf('<')
        if (lt >= 0) {
            val tail = rest.substring(lt + 1)
            if (!tail.contains('>') && PARTIAL_TAIL.matches(tail)) {
                rest = rest.substring(0, lt)
            }
        }
        if (calls.isEmpty() && rest == text) return Scan(text, emptyList())
        // Tidy up the empty lines left after the markup is stripped; line breaks inside the body are not touched
        rest = rest.lines().joinToString("\n") { it.trimEnd() }.replace(Regex("\n{3,}"), "\n\n").trim()
        return Scan(rest, calls)
    }

    /** Cleans up the body of a reply; when calls are restored, [Part.ToolCall] is added, and at the end it is marked ToolUse. */
    fun repair(reply: ModelReply): ModelReply {
        if (reply.parts.none { it is Part.Text || it is Part.Thinking }) return reply
        val out = mutableListOf<Part>()
        val calls = mutableListOf<Part.ToolCall>()
        var changed = false
        for (p in reply.parts) {
            if (p is Part.Thinking) {
                // Markup leaking out of thinking content is only stripped and not treated as a call: calls can only be recognised from the body
                val cleaned = stripMarkup(p.text)
                if (cleaned != p.text) changed = true
                if (cleaned.isNotEmpty()) out += Part.Thinking(cleaned)
                continue
            }
            if (p !is Part.Text) {
                out += p
                continue
            }
            val scan = scan(p.text)
            if (scan.text != p.text || scan.calls.isNotEmpty()) changed = true
            if (scan.text.isNotEmpty()) out += Part.Text(scan.text)
            scan.calls.forEach { c -> calls += Part.ToolCall(callId(c, calls.size), c.name, c.argsJson) }
        }
        if (!changed) return reply
        out += calls
        return ModelReply(out, if (calls.isEmpty()) reply.stopReason else StopReason.ToolUse, reply.usage)
    }

    /** Parameter block -> tool parameter JSON. Those with `string="false"` are taken as JSON values, the rest as strings. */
    private fun paramsJson(block: String): String {
        if (PARAM.find(block) == null) return "{}"
        return buildJsonObject {
            for (m in PARAM.findAll(block)) {
                val name = m.groupValues[1].trim()
                if (name.isEmpty()) continue
                val raw = m.groupValues[3]
                val isString = m.groupValues[2] != "false"
                put(name, if (isString) JsonPrimitive(raw) else jsonValue(raw))
            }
        }.toString()
    }

    private fun jsonValue(raw: String) = try {
        json.parseToJsonElement(raw)
    } catch (e: Exception) {
        JsonPrimitive(raw)
    }

    /** A stable call id from the name plus the parameters (distinguished by index within the same message), using no random numbers, to make unit tests easy. */
    private fun callId(c: Invocation, index: Int): String =
        "leaked_" + Integer.toHexString((c.name + "\u0000" + c.argsJson).hashCode()) + "_" + index

    private fun extractJsonBlocks(text: String, block: Regex, calls: MutableList<Invocation>): String {
        // Only blocks that can be restored into a call are stripped; those that cannot be restored are left as they are, and handed to the missed-call check of AgentLoop (LeakedToolCall) to send back and redo,
        // so that after stripping, only an earlier sentence like "let me check" is not left to be handed out as the final answer
        return block.replace(text) { m ->
            val found = invocationsOf(m.groupValues[1])
            if (found.isEmpty()) m.value else " ".also { calls += found }
        }
    }

    private fun invocationsOf(body: String): List<Invocation> {
        val element = try {
            json.parseToJsonElement(body)
        } catch (e: Exception) {
            return emptyList()
        }
        val items = when (element) {
            is JsonArray -> element.toList()
            is JsonObject -> listOf(element)
            else -> return emptyList()
        }
        return items.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (name.isEmpty()) return@mapNotNull null
            val args = obj["arguments"] ?: obj["parameters"]
            Invocation(name, when (args) {
                null -> "{}"
                is JsonPrimitive -> (args as JsonPrimitive).contentOrNull ?: "{}"
                else -> args.toString()
            })
        }
    }
}

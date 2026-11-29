package com.ganguydhrubo.aira.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap

/**
 * Anthropic Messages API.
 * - System messages in the history are merged into the system text (Anthropic has no system-role messages).
 * - When a thinking effort is chosen, adaptive thinking is turned on (`thinking.type = adaptive`) and the level goes into `output_config.effort`; choosing `none` turns it off.
 *   When the list states which thinking modes the model accepts ([thinkingTypes]), a mode it does not accept is not sent (nothing is sent, and the server default applies).
 *   The `signature` of a thinking block is stored together with the address it was received from in [Part.Thinking.opaque] ([SignedThinking]),
 *   and a turn with tool calls sends it back unchanged to the same address (the server refuses otherwise), with the block order kept as received.
 *   The signature is also bound to the system prompt, tools and earlier messages at the time it was produced; after these change (expanding a set of tools, compressing history and so on), models from Claude 5.1 on may
 *   refuse the thinking blocks sent back ([STALE_THINKING]); then, following the documented recovery, the thinking blocks are removed and the request is sent once more (thinking that Aira turns on for these models is only adaptive thinking, and the documentation says
 *   adaptive thinking does not require an assistant turn to start with a thinking block; everything carried this time is removed here, see [dropStaleThinking]), and later requests no longer carry them either
 *   ([staleThinking]).
 * - Adjacent messages of the same role are merged (Anthropic requires user/assistant to alternate).
 */
class AnthropicModel(
    baseUrl: String = "https://api.anthropic.com",
    private val apiKey: String,
    private val model: String,
    override val capabilities: Capabilities,
    private val http: OkHttpClient,
    /** The reply cap (`max_tokens`, required); null uses the default: [THINKING_MAX_TOKENS] when thinking is on, otherwise [DEFAULT_MAX_TOKENS]. */
    maxTokens: Int? = null,
    /** The headers every request carries (see [ClientHeaders]); the key's header is added by the adapter itself. */
    private val headers: Map<String, String> = emptyMap(),
    /** The thinking effort the user chose; null is not sent, `none` turns thinking off, and the rest are sent as `output_config.effort`. */
    private val reasoningEffort: String? = null,
    /**
     * The thinking modes the list says this model accepts (see [ListedModel.thinkingTypes]); without `adaptive` no level is sent, and without `disabled` no `none` is sent.
     * null means the list did not say (the levels came from another way of writing the list), so send by the level.
     */
    private val thinkingTypes: List<String>? = null,
) : StreamingChatModel {
    override val name: String get() = model
    private val endpoint = baseUrl.trimEnd('/') + "/v1/messages"
    /** The `thinking.type` actually sent: `adaptive`, `disabled`, or null (not sent). */
    private val thinkingType: String? = when (reasoningEffort) {
        null -> null
        "none" -> "disabled"
        else -> "adaptive"
    }?.takeIf { thinkingTypes == null || it in thinkingTypes }
    private val maxTokens = maxTokens ?: if (thinkingType == "adaptive") THINKING_MAX_TOKENS else DEFAULT_MAX_TOKENS
    private val json = Json { ignoreUnknownKeys = true }
    private val ephemeral = buildJsonObject { put("type", "ephemeral") }
    /**
     * The thinking blocks ([Part.Thinking.opaque]) carried by the rejected request; they are still in the history, and later requests do not carry them.
     * One model is created per task and sub-tasks share it, so several coroutines may use it at once.
     */
    private val staleThinking: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        val (status, retryAfter, text) = dropStaleThinking(messages) {
            HttpSupport.execute(http, request(system, messages, tools, stream = false))
        }
        if (status !in 200..299) throw mapError(status, retryAfter, text)
        return parse(text)
    }

    override suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply {
        val stream = AnthropicStream(endpoint, onText, ::parseUsage)
        // The rejected attempt has no events (when the status is not 2xx, HttpSupport.stream does not call accept), so the resend continues to use this stream
        val (status, retryAfter, text) = dropStaleThinking(messages) {
            HttpSupport.stream(http, request(system, messages, tools, stream = true), stream::accept)
        }
        if (status !in 200..299) throw mapError(status, retryAfter, text)
        if (text.isNotEmpty()) return parse(text).also { reply ->
            reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.takeIf(String::isNotEmpty)?.let(onText)
        }
        return stream.finish()
    }

    /**
     * Sends once; when the server says the prefix of the thinking blocks sent back does not match ([STALE_THINKING]), all thinking blocks carried this time are recorded in [staleThinking] and sent once more (only once).
     * The documented approach is to remove the block named by the error and those after it; here all are removed, so there is no need to find the position by `messages.N`, at the price that earlier valid thinking is no longer carried either.
     * When this attempt carried no thinking blocks it is not resent and the error is reported as usual.
     */
    private suspend fun dropStaleThinking(messages: List<Message>, send: suspend () -> RawResponse): RawResponse {
        val sent = messages.filter { it.role == Role.Assistant }.flatMap { it.parts }.filterIsInstance<Part.Thinking>()
            .filter(::replays).mapNotNull { it.opaque }
        val first = send()
        if (first.status != 400 || STALE_THINKING !in first.body || !staleThinking.addAll(sent)) return first
        return send()
    }

    /** Whether this block is sent back: not carried when thinking is off; not carried when received from another address (only the service that issued a signature recognises it); not carried when the rejected request carried it ([staleThinking]). */
    private fun replays(p: Part.Thinking): Boolean {
        val opaque = p.opaque ?: return false
        return thinkingType != "disabled" && opaque !in staleThinking && SignedThinking.block(p, endpoint) != null
    }

    private suspend fun request(system: String, messages: List<Message>, tools: List<ToolSpec>, stream: Boolean): Request {
        val systemText = (listOf(system) + messages.filter { it.role == Role.System }
            .map { m -> m.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text } })
            .filter { it.isNotEmpty() }.joinToString("\n\n")
        val payload = buildJsonObject {
            put("model", model)
            put("max_tokens", maxTokens)
            if (stream) put("stream", true)
            // Anthropic rejects empty text blocks, so when system is empty the whole field is omitted
            if (systemText.isNotBlank()) put("system", buildJsonArray {
                add(buildJsonObject {
                    put("type", "text"); put("text", systemText); put("cache_control", ephemeral)
                })
            })
            if (tools.isNotEmpty()) put("tools", buildJsonArray {
                tools.forEachIndexed { i, t -> add(toolJson(t, last = i == tools.lastIndex)) }
            })
            put("messages", buildMessages(messages))
            when (thinkingType) {
                "disabled" -> putJsonObject("thinking") { put("type", "disabled") }
                "adaptive" -> {
                    putJsonObject("thinking") {
                        put("type", "adaptive")
                        put("display", "summarized")
                    }
                    putJsonObject("output_config") { put("effort", reasoningEffort) }
                }
            }
        }
        return Request.Builder().url(endpoint)
            .withHeaders(headers)
            .headerOrReject("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
            .postInference(InferenceProtocol.Anthropic, payload)
            .build()
    }

    private fun mapError(status: Int, retryAfter: String?, body: String): ModelError = ModelAccessErrors.of(status, body, model) ?: when {
        status == 401 || status == 403 -> ModelError.Auth()
        status == 402 || body.contains("credit balance is too low") -> ModelError.QuotaExceeded()
        status == 429 -> ModelError.RateLimited(HttpSupport.retryAfterMs(retryAfter))
        status == 413 || body.contains("prompt is too long") || ModelHttp.contextTooLong(status, body) -> ModelError.ContextTooLong()
        status == 404 -> ModelError.ModelNotFound(model, ModelAccessErrors.jsonDetail(body))
        status == 529 || body.contains("overloaded_error") -> ModelError.Server(529)
        status in 500..599 -> ModelError.Server(status)
        else -> if (status >= 400) ModelError.Server(status, ModelAccessErrors.detail(body)) else ModelError.BadResponse("HTTP $status ${body.take(200)}")
    }

    private fun toolJson(t: ToolSpec, last: Boolean): JsonObject = buildJsonObject {
        put("name", t.name)
        put("description", t.description)
        put("input_schema", try { json.parseToJsonElement(t.parametersJsonSchema) } catch (e: Exception) {
            throw IllegalArgumentException("The parameter schema of tool ${t.name} is not valid JSON", e)
        })
        if (last) put("cache_control", ephemeral)
    }

    private fun buildMessages(messages: List<Message>): JsonArray {
        // (role, blocks) are first merged by adjacent same role, then output
        val merged = mutableListOf<Pair<String, MutableList<JsonObject>>>()
        // The conversation cache goes up to the last block of the last user message, and when the beginning of the next step is the same it is taken from the cache; an assistant message may end with a thinking block, so it is not marked.
        // The uncached messages at the end, which change every time, do not count: the marker goes before them, and their blocks merge in as usual after the marker.
        val stable = messages.size - messages.takeLastWhile { it.uncached }.size
        var mark: Pair<Int, Int>? = null
        messages.forEachIndexed { index, m ->
            if (m.role == Role.System) return@forEachIndexed
            val role = if (m.role == Role.Assistant) "assistant" else "user"
            val blocks = if (role == "assistant") assistantBlocks(m) else userBlocks(m)
            if (blocks.isEmpty()) return@forEachIndexed
            if (merged.lastOrNull()?.first == role) merged.last().second += blocks else merged += role to blocks.toMutableList()
            if (role == "user" && index < stable) mark = merged.lastIndex to merged.last().second.lastIndex
        }
        return buildJsonArray {
            merged.forEachIndexed { i, (role, blocks) ->
                val content = mark?.takeIf { it.first == i }?.let { (_, at) ->
                    blocks.mapIndexed { j, b -> if (j == at) JsonObject(b + ("cache_control" to ephemeral)) else b }
                } ?: blocks
                add(buildJsonObject { put("role", role); put("content", JsonArray(content)) })
            }
        }
    }

    // tool_result must come before the other blocks of the same user message
    private fun userBlocks(m: Message): List<JsonObject> {
        val results = m.parts.filterIsInstance<Part.ToolResult>().map { r ->
            buildJsonObject {
                put("type", "tool_result"); put("tool_use_id", r.callId)
                put("content", r.content); put("is_error", r.isError)
            }
        }
        val rest = m.parts.mapNotNull { p ->
            when {
                p is Part.Text -> buildJsonObject { put("type", "text"); put("text", p.text) }
                p is Part.Image && capabilities.vision -> buildJsonObject {
                    put("type", "image")
                    putJsonObject("source") {
                        put("type", "base64"); put("media_type", p.mime); put("data", p.pngBase64)
                    }
                }
                p is Part.Image -> buildJsonObject {
                    put("type", "text"); put("text", "[screenshot omitted: the current model cannot see images]")
                }
                else -> null
            }
        }
        return results + rest
    }

    // With thinking on, a turn with tool calls must carry the previous assistant message's thinking blocks together with their signatures unchanged, with the block order as received:
    // the progress note a newer model writes before a tool call is a separate thinking block placed after the text; moving it to the front makes the server think the earlier content was changed.
    // Not carried when thinking is explicitly off, to avoid conflicting with the current request's thinking config; blocks received from another address or carried by the rejected request are not carried either ([replays]).
    private fun assistantBlocks(m: Message): List<JsonObject> = m.parts.mapNotNull { p ->
        when (p) {
            is Part.Thinking -> if (replays(p)) SignedThinking.block(p, endpoint) else null
            is Part.Text -> if (p.text.isEmpty()) null else buildJsonObject { put("type", "text"); put("text", p.text) }
            is Part.ToolCall -> buildJsonObject {
                put("type", "tool_use"); put("id", p.id); put("name", p.name)
                put("input", try { json.parseToJsonElement(p.argsJson).jsonObject } catch (e: Exception) { JsonObject(emptyMap()) })
            }
            else -> null
        }
    }

    private fun parse(text: String): ModelReply {
        try {
            val root = json.parseToJsonElement(text).jsonObject
            val content = root["content"]?.jsonArray ?: throw ModelError.BadResponse("Missing content")
            val parts = mutableListOf<Part>()
            content.forEach { el ->
                val b = el.jsonObject
                when (b["type"]?.jsonPrimitive?.contentOrNull) {
                    "text" -> b["text"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { parts += Part.Text(it) }
                    "thinking" -> {
                        val text = (b["thinking"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        val signature = (b["signature"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
                        if (text.isNotEmpty() || signature != null) parts += Part.Thinking(text, signature?.let { SignedThinking.signed(endpoint, it) })
                    }
                    "redacted_thinking" -> (b["data"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
                        ?.let { parts += Part.Thinking("", SignedThinking.redacted(endpoint, it)) }
                    "tool_use" -> parts += Part.ToolCall(
                        b["id"]!!.jsonPrimitive.content,
                        b["name"]!!.jsonPrimitive.content,
                        (b["input"] ?: JsonObject(emptyMap())).toString(),
                    )
                }
            }
            val stop = when ((root["stop_reason"] as? JsonPrimitive)?.contentOrNull) {
                "end_turn", "stop_sequence" -> StopReason.EndTurn
                "tool_use" -> StopReason.ToolUse
                "max_tokens" -> StopReason.MaxTokens
                else -> StopReason.Other
            }
            return ModelReply(parts, stop, parseUsage(root["usage"]))
        } catch (e: ModelError) {
            throw e
        } catch (e: Exception) {
            throw ModelError.BadResponse(e.message.orEmpty().take(200), e)
        }
    }

    private fun parseUsage(el: JsonElement?): Usage? {
        val u = el as? JsonObject ?: return null
        fun n(k: String) = (u[k] as? JsonPrimitive)?.intOrNull
        val inT = n("input_tokens") ?: return null
        val cached = n("cache_read_input_tokens")
        // Anthropic's input_tokens excludes the cached part; unified to the total-input convention. output_tokens includes thinking but does not report it separately, so reasoningTokens is recorded as 0
        return Usage(inT + (cached ?: 0) + (n("cache_creation_input_tokens") ?: 0), n("output_tokens") ?: 0, cached ?: 0, cacheReported = cached != null)
    }
}

private class AnthropicStream(
    private val endpoint: String,
    private val onText: (String) -> Unit,
    private val usageOf: (JsonElement?) -> Usage?,
) {
    private data class Block(
        val type: String, val id: String = "", val name: String = "",
        val text: StringBuilder = StringBuilder(), val input: StringBuilder = StringBuilder(), val initialInput: String = "{}",
        val signature: StringBuilder = StringBuilder(), val data: String = "",
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val blocks = sortedMapOf<Int, Block>()
    private val visible = StringBuilder()
    private var usage: JsonObject? = null
    private var reason: String? = null
    private var stopped = false

    fun accept(data: String): Boolean {
        val root = try { json.parseToJsonElement(data).jsonObject }
        catch (e: Exception) { throw ModelError.BadResponse("The streamed response is not valid JSON", e) }
        when ((root["type"] as? JsonPrimitive)?.contentOrNull) {
            "message_start" -> usage = (root["message"] as? JsonObject)?.get("usage") as? JsonObject
            "content_block_start" -> {
                val index = (root["index"] as? JsonPrimitive)?.intOrNull ?: return false
                val b = root["content_block"] as? JsonObject ?: return false
                val type = (b["type"] as? JsonPrimitive)?.contentOrNull ?: return false
                blocks[index] = Block(type,
                    id = (b["id"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    name = (b["name"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    initialInput = b["input"]?.toString() ?: "{}",
                    data = (b["data"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                ).also { block ->
                    (b["signature"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty)?.let(block.signature::append)
                    (b["text"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty)?.let {
                        block.text.append(it); visible.append(it); onText(visible.toString())
                    }
                }
            }
            "content_block_delta" -> {
                val index = (root["index"] as? JsonPrimitive)?.intOrNull ?: return false
                val block = blocks[index] ?: return false
                val delta = root["delta"] as? JsonObject ?: return false
                when ((delta["type"] as? JsonPrimitive)?.contentOrNull) {
                    "text_delta" -> (delta["text"] as? JsonPrimitive)?.contentOrNull?.let {
                        block.text.append(it); visible.append(it); onText(visible.toString())
                    }
                    "thinking_delta" -> (delta["thinking"] as? JsonPrimitive)?.contentOrNull?.let { block.text.append(it) }
                    "signature_delta" -> (delta["signature"] as? JsonPrimitive)?.contentOrNull?.let { block.signature.append(it) }
                    "input_json_delta" -> (delta["partial_json"] as? JsonPrimitive)?.contentOrNull?.let { block.input.append(it) }
                }
            }
            "message_delta" -> {
                reason = ((root["delta"] as? JsonObject)?.get("stop_reason") as? JsonPrimitive)?.contentOrNull ?: reason
                // Usage is cumulative: fields that carry an integer (output, and maybe input and cache) override those of message_start, those not carried or null keep the earlier value; parsed again at the end
                (root["usage"] as? JsonObject)?.let { delta ->
                    usage = JsonObject(usage.orEmpty() + delta.filterValues { (it as? JsonPrimitive)?.intOrNull != null })
                }
            }
            "message_stop" -> stopped = true
            "error" -> throw ModelHttp.streamError(root) ?: ModelError.BadResponse(root["error"].toString().take(200))
        }
        return stopped
    }

    fun finish(): ModelReply {
        // When message_delta brings stop_reason all content blocks have been received, and only message_stop missing still counts as complete; having neither means the connection was cut midway
        if (!stopped && reason == null) throw ModelError.StreamCut()
        val parts = blocks.values.mapNotNull { block ->
            when (block.type) {
                "text" -> block.text.toString().takeIf(String::isNotEmpty)?.let(Part::Text)
                "thinking" -> {
                    val text = block.text.toString()
                    val signature = block.signature.toString().takeIf(String::isNotEmpty)
                    if (text.isNotEmpty() || signature != null) Part.Thinking(text, signature?.let { SignedThinking.signed(endpoint, it) }) else null
                }
                "redacted_thinking" -> block.data.takeIf(String::isNotEmpty)?.let { Part.Thinking("", SignedThinking.redacted(endpoint, it)) }
                "tool_use" -> {
                    if (block.id.isEmpty() || block.name.isEmpty()) throw ModelError.BadResponse("The tool-call stream is missing a name or id")
                    Part.ToolCall(block.id, block.name, block.input.toString().ifEmpty { block.initialInput })
                }
                else -> null
            }
        }
        val stop = when (reason) {
            "end_turn", "stop_sequence" -> StopReason.EndTurn
            "tool_use" -> StopReason.ToolUse
            "max_tokens" -> StopReason.MaxTokens
            else -> StopReason.Other
        }
        return ModelReply(parts, stop, usageOf(usage))
    }
}

/** The default reply cap; when thinking is on, thinking also uses this allowance and 4K is often used up before the answer, so [THINKING_MAX_TOKENS] is given. */
private const val DEFAULT_MAX_TOKENS = 4096
private const val THINKING_MAX_TOKENS = 16_000

/**
 * The sentence in the error when the prefix of the thinking blocks sent back does not match (the original text of the Preserved thinking section of the Anthropic documentation).
 * An error with only the first half "Invalid `signature` in `thinking` block" and not this sentence means the signature itself is bad; it is not resent and the error is reported as usual.
 */
private const val STALE_THINKING = "bound to a different conversation"

/**
 * The Anthropic thinking blocks recorded in [Part.Thinking.opaque]: a signed thinking is `{"endpoint":...,"signature":...}`,
 * and redacted_thinking is `{"endpoint":...,"redacted":...}`. Only the service that issued a signature recognises it, and on replay only what was received from the same address is recognised;
 * what came from another address (another Anthropic-compatible service) or was stored by another provider's adapter is not sent back.
 */
internal object SignedThinking {
    fun signed(endpoint: String, signature: String): String =
        buildJsonObject { put("endpoint", endpoint); put("signature", signature) }.toString()

    fun redacted(endpoint: String, data: String): String =
        buildJsonObject { put("endpoint", endpoint); put("redacted", data) }.toString()

    /** When [p] is a thinking block received from [endpoint], the block used for replay; null when it came from elsewhere or cannot be recognised. */
    fun block(p: Part.Thinking, endpoint: String): JsonObject? {
        val o = p.opaque?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return null
        if ((o["endpoint"] as? JsonPrimitive)?.contentOrNull != endpoint) return null
        (o["redacted"] as? JsonPrimitive)?.contentOrNull?.let { data ->
            return buildJsonObject { put("type", "redacted_thinking"); put("data", data) }
        }
        val signature = (o["signature"] as? JsonPrimitive)?.contentOrNull ?: return null
        return buildJsonObject { put("type", "thinking"); put("thinking", p.text); put("signature", signature) }
    }
}

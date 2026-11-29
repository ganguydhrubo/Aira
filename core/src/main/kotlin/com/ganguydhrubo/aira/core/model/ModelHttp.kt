package com.ganguydhrubo.aira.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * For places other than the chat adapters that must report errors in the same way (for example speech to text): send a request and convert the HTTP status and the error content into [ModelError].
 * The mapping itself is moved over as it was from each adapter, and the adapters now call here, to avoid two copies each changed separately.
 */
object ModelHttp {
    class Reply(val status: Int, val retryAfter: String?, val body: String) {
        val ok: Boolean get() = status in 200..299
    }

    /** Sends the request and reads the whole reply; a network failure throws [ModelError.Network], and cancelling the coroutine cancels the request. */
    suspend fun send(http: OkHttpClient, request: Request): Reply =
        HttpSupport.execute(http, request).let { Reply(it.status, it.retryAfter, it.body) }

    /**
     * Error mapping of OpenAI-compatible interfaces (chat and transcription share one set). [model] is the requested model name.
     * An HTTP error (>= 400) with no more specific wording always goes to [ModelError.Server] (MK-1 batch 2: classification follows the status code and not whether the body can be parsed,
     * so the fallback chain can catch it); only HTTP 200 whose content cannot be parsed is [ModelError.BadResponse].
     */
    fun openAiError(status: Int, retryAfter: String?, body: String, model: String): ModelError =
        ModelAccessErrors.of(status, body, model) ?: reasoningEffortRejected(status, body) ?: when {
            status == 401 -> ModelError.Auth()
            status == 402 || body.contains("insufficient_quota") -> ModelError.QuotaExceeded()
            status == 429 -> ModelError.RateLimited(HttpSupport.retryAfterMs(retryAfter, body))
            contextTooLong(status, body) -> ModelError.ContextTooLong()
            status == 404 -> ModelError.ModelNotFound(model, ModelAccessErrors.jsonDetail(body))
            status in 500..599 -> ModelError.Server(status)
            status == 403 -> ModelError.Auth()
            else -> if (status >= 400) ModelError.Server(status, ModelAccessErrors.detail(body)) else ModelError.BadResponse("HTTP $status ${body.take(200)}")
        }

    /** An error frame inside HTTP 200 SSE is also handed to retry and fallback by the HTTP error classification. */
    fun streamError(root: JsonObject): ModelError? {
        val error = root["error"] ?: return null
        val errorObject = error as? JsonObject
        val type = (errorObject?.get("type") as? JsonPrimitive)?.contentOrNull
            ?: (root["type"] as? JsonPrimitive)?.contentOrNull
        val detail = (errorObject?.get("message") as? JsonPrimitive)?.contentOrNull
        return when (type) {
            "rate_limit_error" -> ModelError.RateLimited(null)
            "overloaded_error" -> ModelError.Server(529, detail)
            else -> if (saysContextTooLong(error.toString())) ModelError.ContextTooLong()
            else ModelError.BadResponse(error.toString().take(200))
        }
    }

    /** An HTTP 400 whose error says the request exceeds the model's context (see [saysContextTooLong]). Shared by the OpenAI-compatible, Responses and Anthropic interfaces; a locally run service may open any of the three. */
    fun contextTooLong(status: Int, body: String): Boolean = status == 400 && saysContextTooLong(body)

    /** An HTTP 400 that explicitly says the thinking-effort parameter is invalid. Only the parameter name or the full protocol field is recognised, with no guessing from arbitrary "unsupported" text. */
    fun reasoningEffortRejected(status: Int, body: String): ModelError.ReasoningEffortRejected? {
        if (status != 400) return null
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        val error = root?.get("error") as? JsonObject
        val param = (error?.get("param") as? JsonPrimitive)?.contentOrNull ?: (root?.get("param") as? JsonPrimitive)?.contentOrNull
        val lower = body.lowercase()
        val namesParameter = param in setOf("reasoning.effort", "reasoning_effort") ||
            (param == null && ("reasoning.effort" in lower || "reasoning_effort" in lower))
        val rejected = listOf("invalid", "unsupported", "not supported", "unknown").any { it in lower }
        return if (namesParameter && rejected) ModelError.ReasoningEffortRejected(ModelAccessErrors.detail(body)) else null
    }

    /**
     * The error content says the request exceeds the model's context. Providers' wordings differ (`context_length_exceeded`, "maximum context length",
     * "exceeds the available context size", "is longer than the model's context length", "exceeds the context window",
     * "is greater than the context length", "is longer than the maximum model length" with images...):
     * recognised when "exceeds / longer than / greater than / max" is followed not far after (in the same sentence) by the length, size, limit, window or model length of the context, case-insensitive;
     * the previously recognised `context_length` and "maximum context" stay as before; one more is recognised, the old local-service "loaded with context length of only".
     * Mentioning only words like "context window" does not count: the error may have echoed words from the request.
     */
    internal fun saysContextTooLong(text: String): Boolean = CONTEXT_TOO_LONG.containsMatchIn(text)

    private val CONTEXT_TOO_LONG = Regex(
        """(?:exceed|longer than|larger than|greater than|max)[^.\n]{0,40}?(?:context[ _](?:length|size|limit|window)|model[ _]length)|context_length|maximum context|context length of only""",
        RegexOption.IGNORE_CASE,
    )

    private val json = Json { ignoreUnknownKeys = true }

    /** Error mapping of the Gemini native interface. */
    fun geminiError(status: Int, retryAfter: String?, body: String, model: String): ModelError {
        val err = try { json.parseToJsonElement(body).jsonObject["error"] as? JsonObject } catch (e: Exception) { null }
        val st = (err?.get("status") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val msg = (err?.get("message") as? JsonPrimitive)?.contentOrNull ?: body
        val lower = msg.lowercase()
        ModelAccessErrors.of(status, body, model)?.let { return it }
        return when {
            status == 401 || status == 403 -> ModelError.Auth()
            // The 429 where this model's quota is zero has already been recognised above as unusable; other 429s are handled as retryable rate limits (their rate-limit and quota wording is mixed and cannot be reliably told apart)
            status == 429 || st == "RESOURCE_EXHAUSTED" -> ModelError.RateLimited(HttpSupport.retryAfterMs(retryAfter, msg))
            status == 404 -> ModelError.ModelNotFound(model, ModelAccessErrors.jsonDetail(body))
            status == 413 || (status == 400 && lower.contains("token") &&
                (lower.contains("exceed") || lower.contains("too long") || lower.contains("maximum"))) -> ModelError.ContextTooLong()
            status in 500..599 -> ModelError.Server(status)
            else -> if (status >= 400) ModelError.Server(status, ModelAccessErrors.detail(body)) else ModelError.BadResponse("HTTP $status ${body.take(200)}")
        }
    }
}

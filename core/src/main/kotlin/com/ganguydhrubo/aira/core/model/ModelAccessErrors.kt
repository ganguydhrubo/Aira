package com.ganguydhrubo.aira.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Shared by the adapters: when the content of an HTTP 400 / 403 / 404 error says "this model is not OK" rather than that the key or the request itself is wrong, recognise which kind it is.
 * Providers differ in error format and wording, so this only looks for these kinds of phrasing in the content (case-insensitive):
 * - tool calls not supported ("does not support tools", "function calling is not supported"...) -> [ModelError.ToolsUnsupported];
 * - this model cannot use the current interface (the provider requires another interface shape, such as "Model ... must be called via /messages",
 *   "unsupported_model"..., see [ENDPOINT_MISMATCH]) -> [ModelError.ModelNotAvailable], with the server's own words:
 *   only switching model or interface type helps, treated like "this account cannot use it", and the next one is tried;
 * - this account cannot use this model ("not activated", "not authorized to access this model", "does not have access to the model",
 *   "Model.AccessDenied"...), or the model has been taken offline ("no longer available", "has been retired",
 *   "model ... is deprecated"...) -> [ModelError.ModelNotAvailable], with the server's own words;
 * - the model does not exist ("model_not_found", "model not found", "model does not exist", "not found for API version"...)
 *   -> [ModelError.ModelNotFound], with the words from the JSON ([jsonDetail]).
 * When a 404 says neither of the first two kinds, the caller treats it as model not found as before (also with [jsonDetail]); null when it cannot be recognised, and the caller goes by status code. 401 is always a key problem and is not looked at.
 *
 * HTTP 429 is usually rate limiting or quota used up and is handled by the caller; only when the content says this account's quota on this model is zero ("limit: 0",
 * "doesn't have a free quota tier"..., see [QUOTA_ZERO]) does it count as this model being unusable and give [ModelError.ModelNotAvailable]: no amount of waiting helps, only another model does.
 */
object ModelAccessErrors {
    private val json = Json { ignoreUnknownKeys = true }

    private val TOOLS_UNSUPPORTED = listOf(
        "does not support tools", "does not support tool", "doesn't support tools", "tools is not supported", "tools are not supported",
        "tool use is not supported", "tool calling is not supported", "function calling is not supported",
        "does not support function calling",
    )

    private val NOT_AVAILABLE = listOf(
        "not activated", "not been activated", "model.accessdenied", "model access denied", "accessdenied.unpurchased",
        "not authorized to access this model", "not authorized to use this model", "not authorized to access the model",
        "do not have access to the model", "does not have access to the model", "does not have access to model",
        "do not have access to model", "no access to model", "no permission to access the model", "no permission to use the model",
        "model_not_available", "model is not available", "model not available", "not available for your account",
        "is not available on", "not available on", "not allowed to access", "require_workers_paid",
        "has been deprecated", "was deprecated",
        // The model has been taken offline
        "no longer available", "has been retired", "has been discontinued", "has been shut down",
    )

    /**
     * Says "this model cannot use this interface": a provider offers models split by interface shape (for example one family of models is only on `/messages`,
     * and calling it on the OpenAI-compatible route is always a 400 "must be called via /provider/v1/messages"); only another interface type
     * or the next model works. This is not a key, address or network problem; treat the model as unusable and try the next one.
     * Counts only when the error is about the model (see [aboutTheModel]): errors like "Your API key is not supported for this endpoint" are about the key
     * and still go to the caller by status code (403 is a key problem, and the whole save is still blocked).
     */
    private val ENDPOINT_MISMATCH = listOf(
        "unsupported_model",
        "must be called via",
        "only supported in v1/",
        "not supported for this endpoint",
        "unsupported for this endpoint",
    )

    /** Says "model ... deprecated / offline": deprecated alone may mean some parameter is deprecated, so it must be said together with model. */
    private val MODEL_RETIRED = Regex("""\bmodels?\b[^;,\n]{0,80}?\b(?:is|has been|was)\s+(?:deprecated|retired)|\bdeprecated\s+models?\b""")

    /** A 429 saying this account's quota on this model is zero: counts `limit: 0`, `"quotaValue": "0"`, or plainly says there is no free quota tier. */
    private val QUOTA_ZERO = Regex(
        """\blimit\s*:\s*0(?![\d.])|"quotavalue"\s*:\s*"?0"?\s*[,}]|(?:doesn't|does not|don't|do not) have (?:a |any )?free quota tier|has no free quota tier""",
    )

    private val NOT_FOUND = listOf(
        "model_not_found", "model not found", "model does not exist", "model not exist", "no such model", "unknown model",
        "not found for api version",
    )

    /** [model] is the requested model name. */
    fun of(status: Int, body: String, model: String): ModelError? {
        val lower = body.lowercase()
        if (status == 429) return if (QUOTA_ZERO.containsMatchIn(lower)) ModelError.ModelNotAvailable(model, detail(body)) else null
        if (status != 400 && status != 403 && status != 404) return null
        return when {
            TOOLS_UNSUPPORTED.any { it in lower } -> ModelError.ToolsUnsupported(model)
            ENDPOINT_MISMATCH.any { it in lower } && aboutTheModel(lower, body, model) -> ModelError.ModelNotAvailable(model, detail(body))
            NOT_AVAILABLE.any { it in lower } || MODEL_RETIRED.containsMatchIn(lower) -> ModelError.ModelNotAvailable(model, detail(body))
            status != 404 && NOT_FOUND.any { it in lower } -> ModelError.ModelNotFound(model, jsonDetail(body))
            else -> null
        }
    }

    /** The error is about the model itself: mentions model (including `unsupported_model`, `"param":"model"`), or the original words name the requested model directly. */
    private fun aboutTheModel(lower: String, body: String, model: String): Boolean =
        "model" in lower || (model.isNotBlank() && model.lowercase() in (said(body) ?: body).lowercase())

    /** The server's own words: those inside the JSON ([said]); if it is not JSON, the whole text; too long is shortened ([clip]). */
    internal fun detail(body: String): String = clip(said(body) ?: body)

    /** Same as [detail], but only the words inside the JSON: empty for non-JSON (an HTML page returned by a reverse proxy when the address is wrong, empty content). */
    internal fun jsonDetail(body: String): String = said(body)?.let(::clip).orEmpty()

    /** Trims leading and trailing whitespace; when longer than [DETAIL_MAX] characters it is shortened and "..." is added at the end so it is visible that more follows. */
    internal fun clip(text: String): String =
        text.trim().let { if (it.length <= DETAIL_MAX) it else it.take(DETAIL_MAX).trimEnd() + "…" }

    /** `error.message`, `error` (when a string), `message`, `msg`, `detail` of the JSON object (some services return an array, take the first); null if none. */
    private fun said(body: String): String? {
        val parsed = runCatching { json.parseToJsonElement(body) }.getOrNull()
        val root = parsed as? JsonObject ?: (parsed as? JsonArray)?.firstOrNull() as? JsonObject
        val err = root?.get("error")
        val errorsArray = (root?.get("errors") as? JsonArray)?.firstOrNull() as? JsonObject
        return (err as? JsonObject)?.str("message") ?: (err as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?: errorsArray?.str("message")
            ?: root?.str("message") ?: root?.str("msg") ?: root?.str("detail")
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private const val DETAIL_MAX = 160
}

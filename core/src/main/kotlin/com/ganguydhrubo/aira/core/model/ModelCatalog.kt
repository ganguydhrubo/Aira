package com.ganguydhrubo.aira.core.model

import com.ganguydhrubo.aira.core.net.ProxyFailure
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * A model listed by the provider. A null capability field means the interface did not say, and the caller keeps its own initial value; no guessing here.
 *
 * For some providers the models under one key use different interface protocols, so the list states the protocol and address of each model (the `api` table).
 * [endpoint] is the one of those that Aira can speak; when calling this model, the adapter and address are chosen by it; when null, the provider's interface type is used.
 * [unsupportedApis] are protocol names that are stated but that Aira cannot speak at all: calling such a model must fail, so it is not offered (see [usable]).
 * [chat] is whether the interface says it is a chat model (`type` is chat / embedding / rerank..., or whether the output modalities include text); null when not said.
 */
data class ListedModel(
    val id: String,
    val displayName: String = "",
    val toolCalls: Boolean? = null,
    val vision: Boolean? = null,
    val contextTokens: Int? = null,
    val reasoning: Boolean? = null,
    val endpoint: ModelEndpoint? = null,
    val unsupportedApis: List<String> = emptyList(),
    val chat: Boolean? = null,
    /** The thinking levels the provider explicitly gives; null means unknown, an empty list means there are no selectable levels. Keeps the provider's order. */
    val reasoningEfforts: List<String>? = null,
    /**
     * The thinking modes the provider says this model accepts (those supported in the Anthropic list `capabilities.thinking.types`,
     * such as `adaptive`, `enabled`, `disabled`); null means not said.
     */
    val thinkingTypes: List<String>? = null,
    /**
     * The interface states which protocols this model can use (some aggregation services give it with `supported_endpoints`, such as `/chat/completions`,
     * `/messages`); null means not said. Calling with an interface type not among them must fail, see [ModelProtocol.ofPath].
     */
    val protocols: List<ModelProtocol>? = null,
) {
    val usable: Boolean get() = endpoint != null || unsupportedApis.isEmpty()
}

/** The interface protocols the `api` table of the model list recognises; [wire] is the key name in the table. */
enum class ModelProtocol(val wire: String) {
    /** OpenAI Chat Completions, called by [OpenAiCompatModel]. */
    ChatCompletions("chat-completions"),
    /** Anthropic Messages, called by [AnthropicModel]. */
    Messages("messages"),
    /** Gemini generateContent, called by [GeminiModel]. */
    GenerateContent("generate-content"),
    /** OpenAI Responses, called by [ResponsesModel]. Last in order: a model that also lists one of the earlier ones still uses the earlier one. */
    Responses("responses");

    companion object {
        fun of(wire: String?): ModelProtocol? = entries.firstOrNull { it.wire == wire }

        /**
         * Recognise the protocol from the endpoint path: some aggregation services use `supported_endpoints` to give which endpoints each model can use (`/chat/completions`,
         * `/messages`, `/responses`, `/v1beta/models/{model}:generateContent`), writing only paths and not protocol names. null when it cannot be recognised.
         *
         * Only the `...:generateContent` Gemini generation endpoint is recognised: a bare `/models` (or `/v1/models`, `/provider/v1/models`)
         * is the endpoint that lists models, and being listed does not mean being callable; treating it as "can generate" would make models that should not be tried get tried once, so it is better not to recognise it.
         */
        fun ofPath(path: String?): ModelProtocol? {
            val p = path?.trim()?.trimEnd('/')?.lowercase() ?: return null
            return when {
                p.endsWith("/chat/completions") -> ChatCompletions
                p.endsWith("/messages") -> Messages
                p.endsWith("/responses") -> Responses
                p.endsWith(":generatecontent") -> GenerateContent
                else -> null
            }
        }
    }
}

/**
 * The interface specified for one model alone: the protocol, the address given in the list ([baseUrl], the root of that protocol, such as `.../anthropic/v1`),
 * and the field where the compatible interface puts the thinking content ([reasoningField], such as `reasoning_content`; null if not said).
 */
data class ModelEndpoint(val protocol: ModelProtocol, val baseUrl: String, val reasoningField: String? = null) {
    /**
     * The Base URL handed to the adapter. The adapter adds the version path itself: [AnthropicModel] adds `/v1/messages`, [GeminiModel] adds
     * `/v1beta/models/...`, so that part already at the end of the listed address is removed to avoid repeating it; Chat Completions only adds `/chat/completions`,
     * and Responses only adds `/responses`, and they are used as they are.
     */
    val adapterBaseUrl: String
        get() {
            val url = baseUrl.trim().trimEnd('/')
            return when (protocol) {
                ModelProtocol.ChatCompletions, ModelProtocol.Responses -> url
                ModelProtocol.Messages -> url.removeSuffix("/v1")
                ModelProtocol.GenerateContent -> url.removeSuffix("/v1beta")
            }
        }
}

/** Why listing the models failed; [text] is the reason shown to people. */
enum class ListFailure(val text: String) {
    BadUrl("The address is wrong, it must start with http:// or https://"),
    Auth("The API key is invalid or has no permission"),
    /** The pasted key contains characters that cannot go into an HTTP header. The request was not sent. */
    IllegalKey("The API key contains characters that cannot be used, please paste only the key itself"),
    Quota("The account quota is used up"),
    RateLimited("Too many requests, please try again later"),
    Network("Cannot reach this address, please check the network and the address"),
    ProxyUnreachable("Cannot reach the network proxy, or the proxy did not forward this request; please check Settings > Network proxy"),
    ProxyAuth("The network proxy rejected the username or password, please check Settings > Network proxy"),
    NotSupported("This service does not offer a model list"),
    Server("The service had a temporary error, please try again later"),
    BadResponse("The returned content cannot be understood, please check the address and the interface type"),
    ;

    companion object {
        /** The request could not be sent: a problem in the proxy part is stated as it is, anything else counts as unreachable. */
        fun of(e: Throwable): ListFailure = when ((e as? ModelError.Proxy)?.failure) {
            ProxyFailure.Unreachable -> ProxyUnreachable
            ProxyFailure.AuthFailed -> ProxyAuth
            null -> Network
        }
    }
}

sealed interface ModelListResult {
    data class Ok(val models: List<ListedModel>) : ModelListResult
    data class Failed(val reason: ListFailure, val detail: String = "") : ModelListResult {
        val message: String get() = if (detail.isEmpty()) reason.text else "${reason.text}($detail)"
    }
}

/**
 * Uses each provider's public "list models" interface to get the available models:
 * - OpenAI compatible: `GET {base}/models` (Bearer). Entries with only an id are returned as they are; capabilities are filled only for those with fields such as `context_length`,
 *   `architecture.input_modalities`, `supported_parameters` (some aggregation services give them).
 *   Another form is also recognised: `capabilities.tools.supported`, `capabilities.reasoning.supported`, `limit.context`,
 *   `modalities.input` (having `image/...` means it can see images), and the `api` table that gives addresses per protocol (see [ListedModel.endpoint]).
 *   Listing with a ChatGPT account returns a `models` table: the name is in `slug`, the display name in `display_name`, only those whose `visibility` is `list` are kept, in the server's order;
 *   `input_modalities`, `context_window`, `supported_reasoning_levels`, when given, are filled in as they are.
 * - Anthropic: `GET {base}/v1/models`, paged by `after_id`; `max_input_tokens` is the context,
 *   `capabilities.image_input` / `capabilities.thinking` are image input and reasoning. No tool-call information is given.
 *   The thinking levels are filled in item by item from `capabilities.effort` and `capabilities.thinking.types` (see [anthropicEfforts]).
 * - Gemini: `GET {base}/v1beta/models`, paged by `pageToken`; only those that can `generateContent` are kept,
 *   `inputTokenLimit` is the context, `thinking` is reasoning. No tool-call or image information is given, and no thinking levels either.
 */
class ModelCatalog(private val http: OkHttpClient) {
    // The headers of each method: the headers every request carries (see [ClientHeaders]); the key's header is added here itself
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun openAiCompat(baseUrl: String, apiKey: String?, headers: Map<String, String> = emptyMap()): ModelListResult = run {
        if (isCloudflareWorkersAi(baseUrl)) {
            val cfResult = cloudflareWorkersAi(baseUrl, apiKey, headers)
            if (cfResult is ModelListResult.Ok && cfResult.models.isNotEmpty()) {
                return@run cfResult
            }
        }
        val url = endpoint(baseUrl, "/models") ?: return@run badUrl()
        val req = buildRequest {
            Request.Builder().url(url).get().withHeaders(headers)
                .apply { if (!apiKey.isNullOrEmpty()) headerOrReject("Authorization", "Bearer $apiKey") }.build()
        } ?: return@run illegalKey()
        val root = fetch(req).getOrElse { return@run it.asFailure() }
        val data = (root["data"] ?: root["models"]) as? JsonArray ?: return@run ModelListResult.Failed(ListFailure.BadResponse)
        ModelListResult.Ok(data.mapNotNull { (it as? JsonObject)?.let(::openAiModel) }.distinctBy { it.id })
    }

    suspend fun anthropic(baseUrl: String, apiKey: String, headers: Map<String, String> = emptyMap()): ModelListResult = run {
        val base = endpoint(baseUrl, "/v1/models") ?: return@run badUrl()
        val all = mutableListOf<ListedModel>()
        var after: String? = null
        repeat(MAX_PAGES) {
            val url = base.newBuilder().addQueryParameter("limit", "1000")
                .apply { if (after != null) addQueryParameter("after_id", after) }.build()
            val req = buildRequest {
                Request.Builder().url(url).get().withHeaders(headers)
                    .headerOrReject("x-api-key", apiKey).header("anthropic-version", "2023-06-01").build()
            } ?: return@run illegalKey()
            val root = fetch(req).getOrElse { return@run it.asFailure() }
            val data = root["data"] as? JsonArray ?: return@run ModelListResult.Failed(ListFailure.BadResponse)
            all += data.mapNotNull { (it as? JsonObject)?.let(::anthropicModel) }
            after = root.str("last_id")
            if (root.bool("has_more") != true || after == null) return@run ModelListResult.Ok(all.distinctBy { it.id })
        }
        ModelListResult.Ok(all.distinctBy { it.id })
    }

    suspend fun gemini(baseUrl: String, apiKey: String, headers: Map<String, String> = emptyMap()): ModelListResult = run {
        val base = endpoint(baseUrl, "/v1beta/models") ?: return@run badUrl()
        val all = mutableListOf<ListedModel>()
        var token: String? = null
        repeat(MAX_PAGES) {
            val url = base.newBuilder().addQueryParameter("pageSize", "1000")
                .apply { if (token != null) addQueryParameter("pageToken", token) }.build()
            val req = buildRequest {
                Request.Builder().url(url).get().withHeaders(headers).headerOrReject("x-goog-api-key", apiKey).build()
            } ?: return@run illegalKey()
            val root = fetch(req).getOrElse { return@run it.asFailure() }
            val data = root["models"] as? JsonArray ?: JsonArray(emptyList())
            all += data.mapNotNull { (it as? JsonObject)?.let(::geminiModel) }
            token = root.str("nextPageToken")?.takeIf { it.isNotEmpty() }
            if (token == null) return@run ModelListResult.Ok(all.distinctBy { it.id })
        }
        ModelListResult.Ok(all.distinctBy { it.id })
    }

    private fun openAiModel(o: JsonObject): ListedModel? {
        // When listing models with a ChatGPT account (the `models` table) the name is in `slug` and the display name in `display_name`; only those whose `visibility` is list are kept
        o.str("visibility")?.let { if (it != "list") return null }
        val id = (o.str("id") ?: o.str("slug"))?.takeIf { it.isNotBlank() } ?: return null
        val arch = o["architecture"] as? JsonObject
        val inputs = (arch?.get("input_modalities") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        val modality = arch?.str("modality")?.substringBefore("->")
        val outputs = ((arch?.get("output_modalities") ?: o.obj("modalities")?.get("output")) as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?: arch?.str("modality")?.takeIf { "->" in it }?.substringAfter("->")?.split('+')
        val params = (o["supported_parameters"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        val caps = o["capabilities"] as? JsonObject
        val modalIn = ((o.obj("modalities")?.get("input") ?: o["input_modalities"]) as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        // DeepSeek's list is written in `effort.supported_levels` (there is also `default_level`, not used here)
        val reasoningLevels = (o["supported_reasoning_levels"] ?: caps?.obj("reasoning")?.get("effort")
            ?: o.obj("effort")?.get("supported_levels")) as? JsonArray
        val efforts = reasoningLevels?.mapNotNull { level ->
            (((level as? JsonObject)?.get("effort") ?: level) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                ?.trim()?.takeIf { it.isNotEmpty() }
        }?.distinct()
        val api = o.obj("api")
        // Some aggregation services give no `api` table and use `supported_endpoints` to say which endpoints this model can use
        val protocols = (o["supported_endpoints"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(ModelProtocol::ofPath) }
            ?.distinct()
            ?.takeIf { it.isNotEmpty() }
        // A model may list several protocols: take the first one that can be spoken, in the order Chat Completions, Messages, generateContent, Responses
        val endpoint = api?.let { a ->
            ModelProtocol.entries.firstNotNullOfOrNull { p ->
                val e = a.obj(p.wire) ?: return@firstNotNullOfOrNull null
                val url = e.str("base_url")?.takeIf { it.isNotBlank() } ?: return@firstNotNullOfOrNull null
                ModelEndpoint(p, url, e.obj("compatibility")?.str("reasoning_field"))
            }
        }
        return ListedModel(
            id = id,
            displayName = (o.str("name") ?: o.str("display_name")).orEmpty(),
            toolCalls = params?.let { "tools" in it } ?: caps?.obj("tools")?.bool("supported")
                ?: caps?.bool("function_calling") ?: caps?.bool("tool_calls"),
            vision = inputs?.let { "image" in it } ?: modalIn?.let { m -> m.any { it == "image" || it.startsWith("image/") } }
                ?: modality?.let { "image" in it } ?: o.bool("supports_image_in") ?: caps?.bool("vision"),
            contextTokens = o.int("context_length") ?: o.int("context_window") ?: o.int("max_context_length")
                ?: o.obj("limit")?.int("context"),
            reasoning = params?.let { "reasoning" in it || "include_reasoning" in it } ?: caps?.obj("reasoning")?.bool("supported")
                ?: o.bool("supports_reasoning") ?: reasoningLevels?.let { it.isNotEmpty() },
            endpoint = endpoint,
            reasoningEfforts = efforts,
            unsupportedApis = if (endpoint == null) api?.keys?.toList().orEmpty() else emptyList(),
            protocols = protocols,
            chat = when (o.str("type")?.lowercase()) {
                in CHAT_TYPES -> true
                in NON_CHAT_TYPES -> false
                // Models that only output images or sound are not chat models; those that output text are not recorded separately
                else -> outputs?.takeIf { "text" !in it }?.let { false }
            },
        )
    }

    private fun anthropicModel(o: JsonObject): ListedModel? {
        val id = o.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val caps = o["capabilities"] as? JsonObject
        val thinking = caps?.obj("thinking")
        val types = thinking?.obj("types")?.supportedKeys()
        return ListedModel(
            id = id,
            displayName = o.str("display_name").orEmpty(),
            vision = (caps?.get("image_input") as? JsonObject)?.bool("supported"),
            contextTokens = o.int("max_input_tokens"),
            reasoning = thinking?.bool("supported"),
            reasoningEfforts = types?.let { anthropicEfforts(caps?.obj("effort"), it) },
            thinkingTypes = types,
        )
    }

    /**
     * The thinking levels an Anthropic model can offer: given only when it accepts adaptive thinking (`adaptive`, with the level in `output_config.effort`);
     * the levels are those marked as supported in `capabilities.effort`; if it also accepts turning thinking off (`disabled`), a `none` level is added in front.
     * A model that accepts only budget-based thinking (`enabled` + `budget_tokens`) or has no levels has no selectable levels.
     */
    private fun anthropicEfforts(effort: JsonObject?, types: List<String>): List<String> {
        val levels = effort?.takeIf { it.bool("supported") == true }?.supportedKeys().orEmpty()
            .sortedBy { EFFORT_ORDER.indexOf(it).takeIf { i -> i >= 0 } ?: EFFORT_ORDER.size }
        if ("adaptive" !in types || levels.isEmpty()) return emptyList()
        return listOfNotNull("none".takeIf { "disabled" in types }) + levels
    }

    /** The sub-items marked as supported in `{"a":{"supported":true},"b":{"supported":false},"supported":true}`: `[a]`. */
    private fun JsonObject.supportedKeys(): List<String> = keys.filter { (this[it] as? JsonObject)?.bool("supported") == true }

    private fun geminiModel(o: JsonObject): ListedModel? {
        val id = o.str("name")?.removePrefix("models/")?.takeIf { it.isNotBlank() } ?: return null
        val methods = (o["supportedGenerationMethods"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        if (methods != null && "generateContent" !in methods) return null
        return ListedModel(
            id = id,
            displayName = o.str("displayName").orEmpty(),
            contextTokens = o.int("inputTokenLimit"),
            reasoning = o.bool("thinking"),
        )
    }

    private fun isCloudflareWorkersAi(baseUrl: String): Boolean {
        val trimmed = baseUrl.trim()
        return trimmed.contains("/accounts/", ignoreCase = true) &&
            (trimmed.contains("api.cloudflare.com", ignoreCase = true) || trimmed.contains("/ai", ignoreCase = true))
    }

    private suspend fun cloudflareWorkersAi(baseUrl: String, apiKey: String?, headers: Map<String, String>): ModelListResult = run {
        val trimmed = baseUrl.trim().trimEnd('/')
        val searchUrl = trimmed.removeSuffix("/v1").trimEnd('/') + "/models/search?task=Text%20Generation"
        val url = searchUrl.toHttpUrlOrNull() ?: return@run badUrl()
        val req = buildRequest {
            Request.Builder().url(url).get().withHeaders(headers)
                .apply { if (!apiKey.isNullOrEmpty()) headerOrReject("Authorization", "Bearer $apiKey") }.build()
        } ?: return@run illegalKey()
        val root = fetch(req).getOrElse { return@run it.asFailure() }
        val result = root["result"] as? JsonArray ?: return@run ModelListResult.Failed(ListFailure.BadResponse)
        val models = result.mapNotNull { (it as? JsonObject)?.let(::cloudflareModel) }
            .sortedWith(compareByDescending<ListedModel> { it.toolCalls == true }.thenBy { it.id })
            .distinctBy { it.id }
        ModelListResult.Ok(models)
    }

    private fun cloudflareModel(o: JsonObject): ListedModel? {
        val id = (o.str("name") ?: o.str("id"))?.takeIf { it.isNotBlank() } ?: return null
        val props = (o["properties"] as? JsonArray)?.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val pid = obj.str("property_id") ?: return@mapNotNull null
            pid to obj["value"]
        }?.toMap().orEmpty()

        if (props.containsKey("planned_deprecation_date")) return null

        fun propStr(pid: String): String? = (props[pid] as? JsonPrimitive)?.contentOrNull
        fun propBool(pid: String): Boolean? = propStr(pid)?.toBooleanStrictOrNull()

        val context = propStr("context_window")?.toIntOrNull()
        val tools = propBool("function_calling")
        val vision = propBool("vision")
        val reasoning = propBool("reasoning")

        val efforts = (props["reasoning_effort"] as? JsonObject)?.obj("value")?.let { effortObj ->
            (effortObj["supported_efforts"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        }

        return ListedModel(
            id = id,
            displayName = id.removePrefix("@cf/"),
            toolCalls = tools,
            vision = vision,
            contextTokens = context,
            reasoning = reasoning,
            reasoningEfforts = efforts,
            chat = true,
        )
    }

    private class Failure(val result: ModelListResult.Failed) : Exception(result.message)

    private fun Throwable.asFailure(): ModelListResult.Failed =
        (this as? Failure)?.result ?: ModelListResult.Failed(ListFailure.Network)

    private suspend fun fetch(req: Request): Result<JsonObject> {
        val raw = try {
            HttpSupport.execute(http, req)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(Failure(ModelListResult.Failed(ListFailure.of(e))))
        }
        if (raw.status !in 200..299) return Result.failure(Failure(failureFor(raw.status, raw.body)))
        val root = try { json.parseToJsonElement(raw.body).jsonObject } catch (e: Exception) { null }
            ?: return Result.failure(Failure(ModelListResult.Failed(ListFailure.BadResponse)))
        return Result.success(root)
    }

    private fun failureFor(status: Int, body: String): ModelListResult.Failed = when {
        status == 401 -> ModelListResult.Failed(ListFailure.Auth)
        // A 403 with insufficient_quota means the quota is used up, not an invalid key; keeps the same order as [ModelHttp.openAiError] (quota before 403).
        status == 402 || body.contains("insufficient_quota") -> ModelListResult.Failed(ListFailure.Quota)
        // Gemini replies 400 INVALID_ARGUMENT for an invalid key, with the reason written in the content
        status == 400 && (body.contains("API_KEY_INVALID") || body.contains("API key not valid")) -> ModelListResult.Failed(ListFailure.Auth)
        status == 429 -> ModelListResult.Failed(ListFailure.RateLimited)
        status == 404 || status == 405 || status == 501 -> ModelListResult.Failed(ListFailure.NotSupported)
        status in 500..599 -> ModelListResult.Failed(ListFailure.Server, "HTTP $status")
        status == 403 -> ModelListResult.Failed(ListFailure.Auth)
        else -> ModelListResult.Failed(ListFailure.BadResponse, "HTTP $status")
    }

    private fun badUrl() = ModelListResult.Failed(ListFailure.BadUrl)

    private fun illegalKey() = ModelListResult.Failed(ListFailure.IllegalKey)

    /**
     * Builds the request. Returns null when a header value cannot go into OkHttp, so [IllegalArgumentException] does not escape
     * (the message of that exception carries the header's original text).
     */
    private fun buildRequest(build: () -> Request): Request? = try {
        build()
    } catch (e: ModelError.IllegalHeader) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun endpoint(baseUrl: String, path: String) = (baseUrl.trim().trimEnd('/') + path).toHttpUrlOrNull()

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject
    private fun JsonObject.bool(k: String): Boolean? = (this[k] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }

    private companion object {
        /** Paging limit: prevents the server from giving a next page forever. */
        const val MAX_PAGES = 10
        /** Anthropic's `capabilities.effort` is sorted alphabetically; the UI sorts from light to deep, and unknown ones go last. */
        val EFFORT_ORDER = listOf("low", "medium", "high", "xhigh", "max")
        /** How the `type` entry in the list is written: those that are chat models, and those that are not (embedding, rerank, image, speech, moderation). */
        val CHAT_TYPES = setOf("chat", "llm", "language", "text", "vlm", "code")
        val NON_CHAT_TYPES = setOf(
            "embedding", "embeddings", "rerank", "reranker", "image", "images", "video", "audio", "tts", "stt", "asr",
            "speech", "transcription", "moderation",
        )
    }
}

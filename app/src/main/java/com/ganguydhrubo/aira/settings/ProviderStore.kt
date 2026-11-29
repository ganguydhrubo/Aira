package com.ganguydhrubo.aira.settings

import android.content.Context
import com.ganguydhrubo.aira.core.agent.GroupWeights
import com.ganguydhrubo.aira.core.agent.ModelHealthRegistry
import com.ganguydhrubo.aira.core.agent.StickyTable
import com.ganguydhrubo.aira.core.model.chatgpt.ChatGptAuth
import com.ganguydhrubo.aira.core.model.chatgpt.ChatGptTokens
import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.ClientHeaders
import com.ganguydhrubo.aira.core.model.ModelCatalog
import com.ganguydhrubo.aira.core.model.ModelEndpoint
import com.ganguydhrubo.aira.core.model.ModelGroup
import com.ganguydhrubo.aira.core.model.ModelListResult
import com.ganguydhrubo.aira.core.model.ModelRole
import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.net.NetProxy
import com.ganguydhrubo.aira.core.model.oauth.AccountTokens
import com.ganguydhrubo.aira.core.model.oauth.OpenRouterAuth
import com.ganguydhrubo.aira.core.model.oauth.XaiAuth
import com.ganguydhrubo.aira.core.model.usage.ProactiveBudget
import com.ganguydhrubo.aira.core.model.usage.UsageSink
import com.ganguydhrubo.aira.core.model.usage.metered
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient

/**
 * Storage and access of providers and model configurations, and role selection. Configurations are stored as a JSON file, API keys are encrypted with [KeyCipher] and stored in another file, one per provider.
 *
 * The user manages three layers: which providers are connected, which model or model group each role ([RoleChoices]) uses, and which models are in a model group.
 * The model configuration ([ProviderConfig]) is an internal layer: it is built on the spot when a model is chosen or put into a group, and deleted when no role and no group uses it any more
 * (see [prune]; keys are stored per provider, and deleting a configuration does not touch the key). When a specific model is chosen, the matching capability flag is recorded as true (see [choose]).
 *
 * Files of old versions: only model configurations, with keys stored per configuration id; on reading they are grouped into providers by [ProviderConnection.keyOf],
 * the key is taken from any one in the group, and the keys originally stored per configuration id are cleared (see [migrate]); roles recorded only the explicitly specified ones,
 * and on reading, the assignment actually in effect then is written out once (see [migrateRoles]). What has already been migrated is not touched again, and repeating it has no side effects.
 *
 * A model used for calls leaves only through [modelFor], and before leaving it always has metering applied (see [metered]), and every call is recorded in [usage]:
 * whoever calls, and however many times, nobody needs to keep their own accounts.
 */
class ProviderStore(
    dir: File,
    internal val cipher: KeyCipher,
    internal val usage: UsageSink = UsageSink { _, _ -> },
    /** Before each request, looks up in real time this provider's reported tokens for the current local day; the daily limit is not enabled by default. */
    internal val dailyUsage: (String) -> Long = { 0L },
    internal val newId: () -> String = { UUID.randomUUID().toString() },
    /** The User-Agent sent to model services; the app gives `Aira/<version>`. */
    internal val userAgent: String = "Aira",
    /** Listing models: API type, address, key, and the headers carried by every request. */
    internal val modelLister: suspend (ProviderConfig.Kind, String, String?, Map<String, String>) -> ModelListResult = ::listAvailable,
    /** The authorisation service for "Sign in with ChatGPT" (token exchange, refresh, revocation). */
    val chatGptAuth: ChatGptAuth = defaultChatGptAuth,
    /** xAI subscription sign-in (device code, refresh). */
    val xaiAuth: XaiAuth = defaultXaiAuth,
    /** OpenRouter account authorisation (exchanging for a key). */
    val openRouterAuth: OpenRouterAuth = defaultOpenRouterAuth,
    /** Tokens reported today for proactive features (all providers combined), its daily budget, and the number of requests sent today; read in real time before each request. */
    internal val proactiveUsage: () -> Long = { 0L },
    internal val proactiveLimit: () -> Long = { ProactiveBudget.DEFAULT_DAILY_LIMIT },
    internal val proactiveCalls: () -> Long = { 0L },
    /** External references that still own configurations outside roles and groups; the composition root only provides the id set, so the settings layer does not depend on chat or the UI. */
    internal val externalConfigReferences: () -> Set<String> = { emptySet() },
    /**
     * Builds a callable model: configuration, key, the separately specified API for this model in the provider's list (null if none, then by the configured API type and address), request headers, etc.
     * When null the built-in adapter is used (replaced with a fake in tests).
     */
    modelFactory: ((ProviderConfig, String?, ModelEndpoint?, ClientSetup) -> ChatModel)? = null,
) {
    internal val modelFactory: (ProviderConfig, String?, ModelEndpoint?, ClientSetup) -> ChatModel = modelFactory ?: ::buildModel
    /** One per ChatGPT provider: only one at a time exchanges tokens. */
    internal val chatGptTokens = mutableMapOf<String, ChatGptTokens>()
    /** One per subscription account; like ChatGPT, only one at a time exchanges tokens. */
    internal val accountTokens = mutableMapOf<String, AccountTokens>()
    internal val configFile = File(dir, CONFIG_FILE)
    internal val keyFile = File(dir, KEY_FILE)
    internal val chatGptHostFile = File(dir, CHATGPT_HOST_FILE)
    internal val json = Json { ignoreUnknownKeys = true }

    internal val _providers = MutableStateFlow<List<Provider>>(emptyList())
    /** Connected providers, in the order they were connected. */
    val providers: StateFlow<List<Provider>> = _providers.asStateFlow()

    // When the key changes the provider list may not change; the quota page uses a version number to invalidate old results.
    internal val _providerKeyRevisions = MutableStateFlow<Map<String, Long>>(emptyMap())
    internal val providerKeyRevisions = _providerKeyRevisions.asStateFlow()

    internal val _configs = MutableStateFlow<List<ProviderConfig>>(emptyList())
    val configs: StateFlow<List<ProviderConfig>> = _configs.asStateFlow()

    internal val _roles = MutableStateFlow(RoleChoices())
    /** What each of the three roles chose; the configurations pointed to are all in [configs]. */
    val roles: StateFlow<RoleChoices> = _roles.asStateFlow()

    internal val _groups = MutableStateFlow<List<ModelGroup>>(emptyList())
    /** Model groups, in the order created / saved. */
    val groups: StateFlow<List<ModelGroup>> = _groups.asStateFlow()

    /** Group member health state, shared within the process: for the same model of the same provider, one cooldown is enough. */
    internal val health = ModelHealthRegistry()
    /** Members pinned within the same conversation, in the process; cleared on restart. */
    internal val sticky = StickyTable()
    /** Cumulative weighted round-robin values, shared per group; reused when each task builds a new pool. */
    internal val weights = GroupWeights()

    /** Provider id -> encrypted key. */
    internal var keys: Map<String, String> = emptyMap()

    init {
        dir.mkdirs()
        load()
    }

    fun list(): List<ProviderConfig> = _configs.value

    fun provider(id: String): Provider? = _providers.value.firstOrNull { it.id == id }

    internal fun ProviderConfig.canUseForChat(): Boolean = model.isNotBlank()

    internal sealed interface GroundingTarget {
        val providerName: String

        class Gemini(
            override val providerName: String,
            val baseUrl: String,
            val apiKey: String,
            val model: String,
            val sessionHeader: String?,
        ) : GroundingTarget

        class Unsupported(override val providerName: String) : GroundingTarget
    }

    internal fun JsonObject.str(k: String) = this[k]!!.jsonPrimitive.content
    internal fun JsonObject.positiveInt(k: String) = (this[k] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
    internal fun JsonObject.positiveLong(k: String) = (this[k] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }

    /** Gives the Application of the one in the process. */
    interface Owner {
        val providers: ProviderStore
    }

    /**
     * Saves the model roles the user chose.
     */
    @Synchronized
    fun use(role: ModelRole, providerId: String, model: String, caps: Capabilities): Boolean {
        val p = provider(providerId) ?: return false
        val name = model.trim()
        if (name.isEmpty()) return false
        val existing = _configs.value.firstOrNull { it.providerId == p.id && it.model == name }
        val config = existing ?: ProviderConfig(newId(), p.kind, p.baseUrl, name, caps, p.name, p.id)
        val selected = if (role == ModelRole.Main) config.copy(capabilities = config.capabilities.copy(toolCalls = true)) else config
        var roles = _roles.value.with(role, RoleChoice.Model(config.id)) ?: return false
        roles.main?.let { roles = roles.copy(mainFallbacks = roles.mainFallbacks - it) }
        val configs = if (existing == null) _configs.value + selected else _configs.value.map {
            if (it.id == existing.id) selected else it
        }
        // Delete configurations that no role, group or conversation refers to (same as [prune])
        val used = roles.referenced + _groups.value.flatMap { g -> g.members.map { it.configId } } + externalConfigReferences()
        return saveRoleSelection(_providers.value, configs.filter { it.id in used }, roles)
    }

    companion object {
        internal const val CONFIG_FILE = "providers.json"
        internal const val KEY_FILE = "provider-keys.json"
        internal const val CHATGPT_HOST_FILE = "chatgpt-host.json"

        /** The old context default that presets used; after a preset changes its default, configurations still holding this value are brought along by [repairStaleContextDefaults]. */
        internal const val LEGACY_DEFAULT_CONTEXT_TOKENS = 64_000

        /** The `use` of each role in `uses`: specific model (with `config` recorded), model group (with `group` recorded), use main model, not used. Files of old versions have only `roles`. */
        internal const val USE_MODEL = "model"
        internal const val USE_GROUP = "group"
        internal const val USE_MAIN = "main"
        internal const val USE_NONE = "none"

        // Even the client for connecting to providers is built through NetProxy: it follows Settings > Network proxy, and local and LAN addresses (local models) connect directly
        internal val http by lazy { NetProxy.shared.client(OkHttpClient.Builder().readTimeout(120, TimeUnit.SECONDS)) }

        /** The connection pool shared with the conversation model; other requests to the same provider (such as voice transcription) use it too. */
        val modelHttp: OkHttpClient get() = http

        /** For listing models and account sign-in token exchange: shorter read timeout, likewise through the network proxy. */
        internal val shortHttp by lazy { NetProxy.shared.client(OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS)) }

        internal val catalog by lazy { ModelCatalog(shortHttp) }

        internal val defaultChatGptAuth by lazy { ChatGptAuth(shortHttp) }
        internal val defaultOpenRouterAuth by lazy { OpenRouterAuth(shortHttp) }
        internal val defaultXaiAuth by lazy { XaiAuth(shortHttp) }

        /** The name of the ChatGPT provider (a brand name, does not change with the UI language). */
        const val CHATGPT_NAME = "ChatGPT"
        /** The name of the provider signed in with an xAI account (a brand name, does not change with the UI language). It is not the same as the "xAI" preset where a key is entered. */
        const val XAI_NAME = "xAI / Grok"
        /** The provider authorised with an OpenRouter account: the name is the same as the preset, and [Provider.signIn] is marked as this. */
        const val OPENROUTER_NAME = "OpenRouter"
        const val OPENROUTER_SIGN_IN = "openrouter"
        /** How to refer to this provider's sign-in in error messages. */
        internal const val XAI_ACCOUNT = "xAI"

        /**
         * Trial call: the id of the temporary configuration, the system prompt, the sentence, the tool to try, and the reply limit.
         * The limit is left big enough for one tool call, plus the reasoning of models that must think first (Messages and generateContent count reasoning in the limit too).
         */
        internal const val PROBE_ID = "probe"
        internal const val PROBE_SYSTEM = "This is a connection test. Call the get_time tool now. Do not answer with text."
        internal const val PROBE_TEXT = "What time is it? Use the get_time tool."
        internal val PROBE_TOOL = ToolSpec("get_time", "Returns the current time.", """{"type":"object","properties":{}}""")
        internal const val PROBE_MAX_TOKENS = 1024

        /**
         * The API for listing models: OpenAI-compatible, Responses, ChatGPT and xAI are all `GET {base}/models` (Bearer; for subscription sign-in the [apiKey] is the access token).
         * [headers] are carried by every request (see [ClientHeaders]).
         */
        suspend fun listAvailable(kind: ProviderConfig.Kind, baseUrl: String, apiKey: String?, headers: Map<String, String>): ModelListResult =
            when (kind) {
                ProviderConfig.Kind.OpenAiCompat, ProviderConfig.Kind.OpenAiResponses, ProviderConfig.Kind.ChatGpt, ProviderConfig.Kind.Xai ->
                    catalog.openAiCompat(baseUrl, apiKey, headers)
                ProviderConfig.Kind.Anthropic -> catalog.anthropic(baseUrl, apiKey.orEmpty(), headers)
                ProviderConfig.Kind.Gemini -> catalog.gemini(baseUrl, apiKey.orEmpty(), headers)
            }

        /**
         * Which adapter to use for calling this model, and what Base URL to give it. Building a model ([buildModel]) and offering reasoning levels ([ReasoningOptions]) both follow it.
         * Subscription sign-in (xAI) always uses this provider's own API and does not follow other protocols written in the model list, so the subscription is not diverted to another API.
         */
        internal fun adapterFor(cfg: ProviderConfig, endpoint: ModelEndpoint?): Pair<ProviderConfig.Kind, String> =
            if (endpoint == null || cfg.kind == ProviderConfig.Kind.Xai) cfg.kind to cfg.baseUrl
            else ProviderConfig.Kind.of(endpoint.protocol) to endpoint.adapterBaseUrl

        /** The one in the product (built by the app): configuration is under files/settings, keys are encrypted with the Android keystore, and usage is recorded in [usage]. */
        fun create(
            context: Context, usage: UsageSink, userAgent: String, dailyUsage: (String) -> Long = { 0L },
            proactiveUsage: () -> Long = { 0L }, proactiveLimit: () -> Long = { ProactiveBudget.DEFAULT_DAILY_LIMIT },
            proactiveCalls: () -> Long = { 0L }, externalConfigReferences: () -> Set<String> = { emptySet() },
        ): ProviderStore =
            ProviderStore(File(context.applicationContext.filesDir, "settings"), KeystoreKeyCipher(), usage,
                dailyUsage = dailyUsage, userAgent = userAgent, proactiveUsage = proactiveUsage, proactiveLimit = proactiveLimit,
                proactiveCalls = proactiveCalls, externalConfigReferences = externalConfigReferences)

        /** The one shared within the app (given through [Owner]). */
        fun get(context: Context): ProviderStore = (context.applicationContext as? Owner)?.providers
            ?: error("the Application (${context.applicationContext.javaClass.name}) must implement ProviderStore.Owner to give the model settings")
    }
}

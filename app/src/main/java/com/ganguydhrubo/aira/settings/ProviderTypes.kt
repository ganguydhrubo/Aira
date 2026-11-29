package com.ganguydhrubo.aira.settings

import com.ganguydhrubo.aira.core.agent.ContextLimits
import com.ganguydhrubo.aira.core.model.chatgpt.ChatGptSession
import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.ClientHeaders
import com.ganguydhrubo.aira.core.model.ListedModel
import com.ganguydhrubo.aira.core.model.ModelEndpoint
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.ModelProtocol
import com.ganguydhrubo.aira.core.model.ModelRole
import com.ganguydhrubo.aira.core.model.OpenAiServiceTier
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * One model integration: which provider it belongs to ([providerId]), the model name, and capabilities. The API type, address and name copy the owning provider (used when building the model);
 * the key is stored on the provider. This is an internal storage layer: the user chooses "which model for which role" or adds a model to a group, and the configuration is built along with the choice; it is deleted when nobody uses it and it is in no group.
 */
data class ProviderConfig(
    val id: String,
    val kind: Kind,
    val baseUrl: String,
    val model: String,
    val capabilities: Capabilities,
    /** The name shown in the UI. */
    val name: String = "",
    /** The id of the owning [Provider]; when empty, [ProviderStore.save] files it under the matching provider by API type, address and name. */
    val providerId: String = "",
) {
    /**
     * API type. [OpenAiResponses] is used when the model list states the Responses protocol for a model, for the "OpenAI" preset, and when it was chosen while adding a custom provider;
     * [ChatGpt] is the provider signed in with a ChatGPT account and called with plan quota: the credential is the sign-in (see [ChatGptSession]), not an API key.
     * [Xai] is likewise an account sign-in (device code); the credential is the sign-in, not an API key, and it calls xAI's own Responses API.
     */
    enum class Kind {
        OpenAiCompat, Anthropic, Gemini, OpenAiResponses, ChatGpt, Xai;

        /**
         * Which protocol requests of this API type use. Used to filter out models the API states are not supported, see the trial call in [com.ganguydhrubo.aira.settings.ui.models.ModelSetupViewModel].
         * The two account sign-in types (ChatGpt, Xai) both use Responses; these two do not go through that form's trial call (already checked at sign-in),
         * so here it only needs to be written correctly and does not affect who gets filtered.
         */
        val protocol: ModelProtocol
            get() = when (this) {
                OpenAiCompat -> ModelProtocol.ChatCompletions
                Anthropic -> ModelProtocol.Messages
                Gemini -> ModelProtocol.GenerateContent
                OpenAiResponses, ChatGpt, Xai -> ModelProtocol.Responses
            }

        companion object {
            /** Which API type's adapter the protocol separately specified by a model uses. */
            fun of(protocol: ModelProtocol): Kind = when (protocol) {
                ModelProtocol.ChatCompletions -> OpenAiCompat
                ModelProtocol.Messages -> Anthropic
                ModelProtocol.GenerateContent -> Gemini
                ModelProtocol.Responses -> OpenAiResponses
            }

            /** The API types selectable when adding a custom provider (where address and API key are entered). Responses is last, matching the order in the README. */
            val withApiKey: List<Kind> = listOf(OpenAiCompat, Anthropic, Gemini, OpenAiResponses)
        }
    }
}

/**
 * A connected provider: name, API type, address; the key is saved separately, encrypted.
 * [models] is the models listed most recently (recorded on "Test and save" or on refresh, and stored in the same file as the configuration);
 * null means never listed, and an empty list means listed but the service does not offer a list (or has none at all).
 * [sessionHeader] is the request header name where it requires the conversation session number (from the preset, see [ProviderPreset.sessionHeader]); null if not needed.
 * [verifiedModels] is the model names that got a reply to a trial call on this provider (see [ProviderStore.probe]): for providers that offer no list, model names are typed in,
 * and those not here have not been verified (none for files saved by old versions, since back then providers with no list were not trial-called).
 * [typedModels] is model names the user typed in and added after the trial call passed (not in the list, or this provider cannot list models): kept across list refreshes and marked "typed in" when choosing a model.
 * [savedUntested] is a provider the user saved directly by skipping the test (see [ProviderStore.connect]): no model was listed and no trial call was made,
 * so [models] is an empty list and [verifiedModels] is empty, but the statement "this provider offers no list" does not hold for it.
 * It is cleared after one successful listing of models or one passed trial call (see [ProviderStore.rememberModels], [ProviderStore.markVerified]).
 */
data class Provider(
    val id: String,
    val name: String,
    val kind: ProviderConfig.Kind,
    val baseUrl: String,
    val models: List<ListedModel>? = null,
    val sessionHeader: String? = null,
    val verifiedModels: Set<String> = emptySet(),
    val typedModels: Set<String> = emptySet(),
    /**
     * Where the key came from: if exchanged through account authorisation (currently only [ProviderStore.OPENROUTER_SIGN_IN]), the mark of that provider; if the user typed it, null.
     * A marked provider's details show the account sign-in look (sign out, delete the key on the other side's page), not "Change key".
     */
    val signIn: String? = null,
    val savedUntested: Boolean = false,
    /** Kept by model name, so it can be found again after a role switch. */
    val contextSettings: Map<String, ModelContextSettings> = emptyMap(),
    /** Whether the user said a certain model can see images (by model name): it outranks both the list and the preset's initial value, see [ModelOptions.seesImages]. */
    val visionOverrides: Map<String, Boolean> = emptyMap(),
    /** This provider's daily reported-token budget across all models and roles; null means no limit. */
    val dailyTokenBudget: Long? = null,
    /** Speed levels for direct OpenAI and ChatGPT sign-in, saved by model name. */
    val serviceTiers: Map<String, OpenAiServiceTier> = emptyMap(),
    /** Model names the user marked as TTS, independent of the conversation roles and the provider's model list. */
    val ttsModels: Set<String> = emptySet(),
    /**
     * A note the user gave this account (such as "Work", "Personal"), used only for display, written in the UI as "Name (note)" (see ModelsCopy.providerName).
     * It is not in [key] or the id and takes no part in finding the same provider: changing the note does not create a new provider and does not touch the key. null if none given; passed through [cleanNickname] before saving.
     */
    val nickname: String? = null,
) {
    val key: String get() = ProviderConnection.keyOf(kind, baseUrl, name)

    companion object {
        /** The maximum characters in a note (counted by code point). */
        const val MAX_NICKNAME = 32

        /** Notes are tidied uniformly: control characters and leading and trailing whitespace are removed, and it is cut to [MAX_NICKNAME] characters; an empty one counts as none (null). */
        fun cleanNickname(raw: String?): String? {
            val text = raw?.filterNot { it.isISOControl() }?.trim()?.ifEmpty { null } ?: return null
            val n = text.codePointCount(0, text.length)
            return if (n <= MAX_NICKNAME) text else text.substring(0, text.offsetByCodePoints(0, MAX_NICKNAME)).trimEnd()
        }
    }

    fun supportsServiceTier(model: String, endpoint: ModelEndpoint? = models?.firstOrNull { it.id == model }?.endpoint): Boolean {
        if (kind != ProviderConfig.Kind.OpenAiResponses && kind != ProviderConfig.Kind.ChatGpt) return false
        if (endpoint != null && endpoint.protocol != ModelProtocol.Responses) return false
        val url = (endpoint?.adapterBaseUrl ?: baseUrl).toHttpUrlOrNull()
        return url?.isHttps == true && url.host == "api.openai.com"
    }

    internal fun requestedServiceTier(model: String, endpoint: ModelEndpoint?): OpenAiServiceTier? =
        serviceTiers[model]?.takeIf { supportsServiceTier(model, endpoint) }

    /**
     * [model] has not passed testing on this provider: this provider has no usable list (it does not offer one, or it was saved with the test skipped and never listed), the model name was typed in, and it is not in
     * [verifiedModels]. The models of account sign-in providers are fixed and do not count. The provider page offers "Test again" for a model in use like this.
     */
    fun untested(model: String): Boolean =
        kind != ProviderConfig.Kind.ChatGpt && kind != ProviderConfig.Kind.Xai && models?.isEmpty() == true && model !in verifiedModels
}

/** OkHttp converts timeouts to Int milliseconds, so the seconds must still fit after conversion. */
internal val MODEL_READ_TIMEOUT_SECONDS = 1..(Int.MAX_VALUE / 1_000)

/** The maximum number of slots in each role's fallback chain. Supports up to 8 levels of waterfall cascade. */
internal const val MAX_MAIN_FALLBACKS = 8
internal const val MAX_FALLBACKS = 8

/**
 * Temporary: before verifying on a real device that "tasks can still finish after folding", fold the history every 16 rounds for all models (after exceeding keepRecent);
 * after verification it becomes a setting or is tuned per model, and this constant is then deleted.
 */
internal const val TEMP_COMPACTION_EVERY_ROUNDS = 16

/** A blank window follows the selected model configuration, a blank trigger point is left to the core to compute automatically, and a blank read timeout uses the global default (120 seconds). */
data class ModelContextSettings(val windowTokens: Int? = null, val triggerTokens: Int? = null, val readTimeoutSeconds: Int? = null) {
    fun limits(modelWindow: Int): ContextLimits = ContextLimits.of(windowTokens ?: modelWindow, triggerTokens)

    fun validFor(modelWindow: Int): Boolean = (windowTokens == null || windowTokens > 0) &&
        (triggerTokens == null || (triggerTokens > 0 && triggerTokens == limits(modelWindow).trigger)) &&
        (readTimeoutSeconds == null || readTimeoutSeconds in MODEL_READ_TIMEOUT_SECONDS)
}

/** The override of the main model in a conversation: a specific model or a model group; null means follow the global one. */
sealed interface ModelChoice {
    data class Model(val configId: String) : ModelChoice
    data class Group(val groupId: String) : ModelChoice
}

/** What a role chose: a specific model, a model group, use the main model, or not used (only vision may be unused). */
sealed interface RoleChoice {
    /** Use this model configuration [configId]. */
    data class Model(val configId: String) : RoleChoice
    /** Use this model group [groupId] (routed by group members and strategy). */
    data class Group(val groupId: String) : RoleChoice
    data object SameAsMain : RoleChoice
    data object Off : RoleChoice
}

/**
 * What each of the three roles chose, all explicitly stated by the user, with no default assignment inferred from capabilities.
 * [main] is the main model's configuration id and [mainGroup] is the main model group's id, at most one non-empty; both null means not chosen yet.
 * Vision is not used by default, and light uses the main model by default. All roles (Main, Vision, Light) have independent fallback chains (Waterfall Chain).
 */
data class RoleChoices(
    val main: String? = null,
    val mainGroup: String? = null,
    val vision: RoleChoice = RoleChoice.Off,
    val light: RoleChoice = RoleChoice.SameAsMain,
    /** Fallback configuration ids for the main model (item 3), in takeover order; whether to switch when the main model fails is decided by Failover's decision table. */
    val mainFallbacks: List<String> = emptyList(),
    /** Fallback configuration ids for the vision model, in takeover order. */
    val visionFallbacks: List<String> = emptyList(),
    /** Fallback configuration ids for the light model, in takeover order. */
    val lightFallbacks: List<String> = emptyList(),
    /** Saved per role, so the same model can have different levels in different roles; "use main model" follows along together with its level. */
    val reasoningEfforts: Map<ModelRole, String> = emptyMap(),
) {
    /** Gets the fallback configuration list of the given role */
    fun fallbacks(role: ModelRole): List<String> = when (role) {
        ModelRole.Main -> mainFallbacks
        ModelRole.Vision -> visionFallbacks
        ModelRole.Light -> lightFallbacks
    }

    /** Updates the fallback configuration list of the given role */
    fun withFallbacks(role: ModelRole, list: List<String>): RoleChoices = when (role) {
        ModelRole.Main -> copy(mainFallbacks = list)
        ModelRole.Vision -> copy(visionFallbacks = list)
        ModelRole.Light -> copy(lightFallbacks = list)
    }

    /** Whether a main model is chosen: a specific model or a model group both count. */
    val hasMain: Boolean get() = main != null || mainGroup != null

    /** This role's choice; null when the main model is not chosen. */
    operator fun get(role: ModelRole): RoleChoice? = when (role) {
        ModelRole.Main -> mainGroup?.let(RoleChoice::Group) ?: main?.let(RoleChoice::Model)
        ModelRole.Vision -> vision
        ModelRole.Light -> light
    }

    /** The configuration id this role actually uses: "use main model" takes the main model's; null for a group, not used, or when the main model is not chosen yet. */
    fun resolveConfig(role: ModelRole): String? = when (val c = get(role)) {
        is RoleChoice.Model -> c.configId
        RoleChoice.SameAsMain -> resolveConfig(ModelRole.Main)
        is RoleChoice.Group, RoleChoice.Off, null -> null
    }

    /** Whether two roles resolve to the same configuration or the same model group; if either role is not configured, they do not count as the same. */
    fun sameModel(first: ModelRole, second: ModelRole): Boolean {
        resolveConfig(first)?.let { return it == resolveConfig(second) }
        val g = resolveGroup(first) ?: return false
        return g == resolveGroup(second)
    }

    /** The group id this role actually uses: "use main model" takes the main model's; null for a specific model, not used, or when the main model is not chosen yet. */
    fun resolveGroup(role: ModelRole): String? = when (val c = get(role)) {
        is RoleChoice.Group -> c.groupId
        RoleChoice.SameAsMain -> resolveGroup(ModelRole.Main)
        is RoleChoice.Model, RoleChoice.Off, null -> null
    }

    /** Configuration ids that a role uses; the other configurations are used by nobody and will be deleted. */
    val referenced: Set<String> get() = ModelRole.entries.mapNotNull(::resolve).toSet() + mainFallbacks + visionFallbacks + lightFallbacks

    /** Compatibility with old callers: the configuration id this role actually uses. */
    fun resolve(role: ModelRole): String? = resolveConfig(role)

    /** Changes a role; returns null for a choice this role does not accept (the main model can only be a specific model or a group, and light cannot be unused). */
    fun with(role: ModelRole, choice: RoleChoice): RoleChoices? = (when (role) {
        ModelRole.Main -> when (choice) {
            is RoleChoice.Model -> copy(main = choice.configId, mainGroup = null)
            is RoleChoice.Group -> copy(main = null, mainGroup = choice.groupId)
            RoleChoice.SameAsMain, RoleChoice.Off -> null
        }
        ModelRole.Vision -> copy(vision = choice)
        ModelRole.Light -> if (choice == RoleChoice.Off) null else copy(light = choice)
    })?.let { next ->
        if (get(role) == choice) next else next.copy(reasoningEfforts = reasoningEfforts - role)
    }

    fun reasoningEffort(role: ModelRole): String? = when (get(role)) {
        is RoleChoice.Model, is RoleChoice.Group -> reasoningEfforts[role]
        RoleChoice.SameAsMain -> reasoningEfforts[ModelRole.Main]
        else -> null
    }

    /**
     * A choice pointing outside [validConfigs] / [validGroups] goes back to default: the main model becomes unchosen, vision is not used, and light uses the main model.
     * When a group is empty or has no usable member, the caller removes it from [validGroups].
     */
    fun keepOnly(validConfigs: Set<String>, validGroups: Set<String> = emptySet()): RoleChoices {
        fun RoleChoice.gone() = when (this) {
            is RoleChoice.Model -> configId !in validConfigs
            is RoleChoice.Group -> groupId !in validGroups
            else -> false
        }
        val mainModel = main?.takeIf { it in validConfigs }
        val mainGroupId = mainGroup?.takeIf { it in validGroups }
        return RoleChoices(
            main = mainModel,
            mainGroup = if (mainModel == null) mainGroupId else null,
            vision = if (vision.gone()) RoleChoice.Off else vision,
            light = if (light.gone()) RoleChoice.SameAsMain else light,
            mainFallbacks = mainFallbacks.filter { it in validConfigs },
            visionFallbacks = visionFallbacks.filter { it in validConfigs },
            lightFallbacks = lightFallbacks.filter { it in validConfigs },
            reasoningEfforts = reasoningEfforts.filterKeys { role ->
                when (val c = get(role)) {
                    is RoleChoice.Model -> c.configId in validConfigs
                    is RoleChoice.Group -> c.groupId in validGroups
                    else -> false
                }
            },
        )
    }
}

/**
 * Extras given when building a model client: [headers] are carried by every request (client identifier, session number, see [ClientHeaders]);
 * [maxOutputTokens] limits the reply length (used for connection tests), null follows the adapter default; [reasoningEffort] is the reasoning strength chosen for this role;
 * [thinkingTypes] is the reasoning modes the model list states this model accepts (see [ListedModel.thinkingTypes]), null if not stated;
 * [readTimeoutSeconds] is this configuration's own read timeout; slow local inference (#295) can raise it, and null uses the global default (120 seconds).
 */
data class ClientSetup(
    val headers: Map<String, String> = emptyMap(),
    val maxOutputTokens: Int? = null,
    val reasoningEffort: String? = null,
    val thinkingTypes: List<String>? = null,
    val readTimeoutSeconds: Int? = null,
    val serviceTier: OpenAiServiceTier? = null,
)

/** The result of the "Test and save" trial call (see [ProviderStore.probe]). */
sealed interface ProbeResult {
    /** The model called the trial tool: the API works, and it can call tools too. */
    data object ToolCalled : ProbeResult
    /** The API works, but the model only replied with text and called no tool: Aira works through tools, so this model cannot be the main model. */
    data object NoToolCall : ProbeResult
    /** The request failed; [error] carries the server's error. */
    data class Failed(val error: ModelError) : ProbeResult
}

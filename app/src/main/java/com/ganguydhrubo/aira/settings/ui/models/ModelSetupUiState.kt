package com.ganguydhrubo.aira.settings.ui.models

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.model.chatgpt.signInWithChatGpt
import com.ganguydhrubo.aira.core.model.ApiKeyText
import com.ganguydhrubo.aira.core.model.ModelGroup
import com.ganguydhrubo.aira.core.model.ModelRole
import com.ganguydhrubo.aira.core.net.LocalHosts
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.settings.ModelOption
import com.ganguydhrubo.aira.settings.ModelOptions
import com.ganguydhrubo.aira.settings.Provider
import com.ganguydhrubo.aira.settings.ProviderConfig
import com.ganguydhrubo.aira.settings.ProviderConnection
import com.ganguydhrubo.aira.settings.ProviderPreset
import com.ganguydhrubo.aira.settings.ProviderPresets
import com.ganguydhrubo.aira.settings.ProviderStore
import com.ganguydhrubo.aira.settings.RoleChoice
import com.ganguydhrubo.aira.settings.RoleChoices
import com.ganguydhrubo.aira.settings.SignInTarget
import com.ganguydhrubo.aira.settings.configFor
import com.ganguydhrubo.aira.settings.markVerified
import com.ganguydhrubo.aira.settings.openRouterAccount
import com.ganguydhrubo.aira.settings.rememberModels
import com.ganguydhrubo.aira.voice.SpeechChoice
import com.ganguydhrubo.aira.voice.SystemCapability
import com.ganguydhrubo.aira.voice.model.VoiceCatalogSnapshot

/** Progress of listing models ("Test and save" or refreshing one provider). */
sealed interface ListState {
    data object Idle : ListState
    data object Running : ListState
    data class Failed(val message: String) : ListState
}

/** The account signed in with ChatGPT: [email] comes from the verified ID token (may be empty); after signing out [signedIn] is false. */
data class ChatGptAccount(val email: String, val signedIn: Boolean)

/**
 * The providers other than ChatGPT that use account sign-in: xAI / Grok uses a device code (confirm the short code in the browser), OpenRouter uses the official PKCE authorisation (the local callback exchanges for a Key).
 * ChatGPT sign-in is a separate flow (see [ModelSetupViewModel.signInWithChatGpt]), shown side by side with them in the UI.
 */
enum class AccountProvider(val target: SignInTarget) {
    Xai(SignInTarget.Xai), OpenRouter(SignInTarget.OpenRouter);

    companion object {
        fun of(target: SignInTarget): AccountProvider? = entries.firstOrNull { it.target == target }
    }
}

/** The account of one account sign-in. [label] is the account name for people (email etc., may be empty); after signing out [signedIn] is false. Null when this provider does not exist. */
data class SubscriptionAccount(val label: String, val signedIn: Boolean)

/**
 * An account sign-in in progress or just failed. [provider] is null when not signing in and nothing failed.
 * For device code sign-in, [userCode] is the short code shown to the user, [openUrl] is the verification page whose host was checked, [expiresAtMs] is when the short code expires.
 */
data class AccountSignInUi(
    val provider: AccountProvider? = null,
    val running: Boolean = false,
    val userCode: String = "",
    val openUrl: String = "",
    val expiresAtMs: Long = 0,
    val failure: String? = null,
)

/**
 * System capabilities needed for account sign-in: open the authorisation page in the browser, return to Aira after signing in, the web page shown in the browser once the local callback is received.
 * Provided by the UI (needs a Context); tests do not provide it, so sign-in is not possible.
 */
interface SignInBrowser {
    fun open(url: String)
    fun returnToApp()
    /** The web page given back to the browser after the callback is handled: [failure] null means sign-in succeeded, otherwise it is the failure reason (the same sentence as in the UI). */
    fun page(failure: String?): String
}

/**
 * "Add provider" form. When [noList] is true the last test listed no models, and [model] can be filled to continue configuring.
 * When [manual] is true the typed model name field is also shown. [name] is the custom provider's name (only filled for custom, optional, see [providerName]).
 */
data class AddForm(
    val preset: String,
    val kind: ProviderConfig.Kind,
    val baseUrl: String,
    val apiKey: String,
    /**
     * Hint from the latest Key edit: zero-width characters were removed, or characters that cannot go into a request header (including line breaks) remain.
     * With [ApiKeyText.Notice.IllegalCharacters] testing and saving are not possible.
     */
    val keyNotice: ApiKeyText.Notice = ApiKeyText.Notice.None,
    val test: ListState = ListState.Idle,
    val model: String = "",
    val noList: Boolean = false,
    val name: String = "",
    val manual: Boolean = false,
    val nickname: String = "",
) {
    /** Show the "Model name" field: no models were listed, or the user wants to type it. */
    val showModel: Boolean get() = noList || manual

    /** The typed model name; does not count when that field is not shown. */
    val typedModel: String get() = if (showModel) model.trim() else ""

    val isCloudflare: Boolean get() = preset == "Cloudflare Workers AI"

    val accountId: String
        get() = if (baseUrl.contains("/accounts/") && !baseUrl.contains("{account_id}")) {
            baseUrl.substringAfter("/accounts/").substringBefore("/").trim()
        } else ""

    val isCustom: Boolean get() = preset == ProviderPresets.custom.label

    /** A service running on the user's own machine (see [ProviderPreset.selfHosted]): the address is pre-filled with the local default port and must be changeable to that machine's. */
    val isSelfHosted: Boolean get() = presetFor(preset).selfHosted

    /** The address must be filled or changed by the user: custom, self-run services, or presets whose address contains parameters. Cloudflare shows an Account ID input separately. */
    val urlEditable: Boolean get() = (isCustom || isSelfHosted || presetFor(preset).urlEditable) && !isCloudflare

    val urlProblem: String?
        get() = when {
            baseUrl.isBlank() -> tr(R.string.model_need_url)
            !baseUrl.trim().startsWith("http://") && !baseUrl.trim().startsWith("https://") -> tr(R.string.model_url_scheme)
            baseUrl.contains("{account_id}") -> tr(R.string.model_url_account_id)
            else -> null
        }

    /** A plain http address that is not local or on the LAN: give a reminder, does not block (see [LocalHosts]). */
    val unencryptedWarning: String?
        get() = if (urlProblem == null && LocalHosts.unencryptedRemote(baseUrl)) tr(R.string.model_url_unencrypted) else null

    /** Self-run services and custom OpenAI-compatible endpoints (mostly local services) can leave the Key empty, all others need one. */
    val keyRequired: Boolean get() = !isSelfHosted && !(isCustom && kind == ProviderConfig.Kind.OpenAiCompat)

    /** The Key still has characters that cannot go into a request header: neither save action may send a request or store the Key. */
    val keyRejected: Boolean get() = keyNotice == ApiKeyText.Notice.IllegalCharacters

    val canTest: Boolean get() =
        urlProblem == null && !keyRejected && (!keyRequired || apiKey.isNotBlank()) && test != ListState.Running && (!noList || model.isNotBlank())

    /** Can be saved without testing: the address format is right, a Key is present where one is needed, the Key fits in a request header. Unlike [canTest], it does not look at test progress and does not require a model name. */
    val canSaveUntested: Boolean get() =
        urlProblem == null && !keyRejected && (!keyRequired || apiKey.isNotBlank()) && test != ListState.Running

    /** The custom address is a provider's official address (host name matches, see [ProviderPresets.forHost]): suggest switching to that preset. */
    val suggestedPreset: ProviderPreset? get() = if (isCustom && urlProblem == null) ProviderPresets.forHost(baseUrl) else null

    /** The address is exactly that of [suggestedPreset] but the chosen endpoint type differs from its: it would certainly not work this way. */
    val presetKindMismatch: Boolean
        get() = suggestedPreset?.let { s -> ProviderPresets.forBaseUrl(baseUrl.trim()) == s && kind != s.kind } == true

    /** Which kind of endpoint to use for the example model name: if the address matches a preset use that preset, otherwise use the chosen endpoint type. */
    val exampleKind: ProviderConfig.Kind get() = suggestedPreset?.kind ?: kind

    val defaultName: String
        get() = when {
            isCloudflare && accountId.isNotBlank() -> {
                val shortId = if (accountId.length >= 8) "${accountId.take(4)}…${accountId.takeLast(4)}" else accountId
                "$preset ($shortId)"
            }
            else -> ProviderConnection.nameForUrl(baseUrl)
        }

    /**
     * The name used when saved as a provider: a preset uses the preset name, a custom one uses the typed name, or [defaultName] if none was typed.
     * Providers are grouped by endpoint type, address and name; the same address with different names is two providers (for example two Keys of the same relay service).
     */
    val providerName: String
        get() = when {
            isCustom -> name.trim().ifEmpty { defaultName }
            isCloudflare -> name.trim().ifEmpty { defaultName }
            else -> preset
        }

    /** The header name in which to put the session id for this provider: the selected preset's if it declares one; for a custom address that matches a preset, that preset's too. */
    val sessionHeader: String? get() = presetFor(preset).sessionHeader ?: ProviderPresets.forBaseUrl(baseUrl.trim())?.sessionHeader

    /** Words in this provider's own model names (see [ProviderPreset.familyTokens]): the selected preset's if it gave one, otherwise the preset matching the address. */
    val familyTokens: List<String> get() = presetFor(preset).familyTokens.ifEmpty { ModelOptions.familyOf(baseUrl) }

    companion object {
        fun of(p: ProviderPreset) = AddForm(p.label, p.kind, p.baseUrl, "")
        fun presetFor(label: String): ProviderPreset = ProviderPresets.all.firstOrNull { it.label == label } ?: ProviderPresets.custom
    }
}

/**
 * All state shared by model configuration (during setup) and Settings > Models: connected providers, the add provider form, the three roles.
 * [providers], [configs], [roles] are a snapshot of [ProviderStore], [keyed] are the ids of providers with a stored Key;
 * [listing] is the progress of each provider's list refresh (by provider id).
 */
data class ModelSetupUi(
    val form: AddForm,
    val formOpen: Boolean = false,
    val providers: List<Provider> = emptyList(),
    val configs: List<ProviderConfig> = emptyList(),
    val roles: RoleChoices = RoleChoices(),
    val groups: List<ModelGroup> = emptyList(),
    val keyed: Set<String> = emptySet(),
    val providerKeyMap: Map<String, List<String>> = emptyMap(),
    val listing: Map<String, ListState> = emptyMap(),
    /** The ChatGPT provider's account; null when this provider does not exist. */
    val chatGptAccount: ChatGptAccount? = null,
    /** Progress of signing in with ChatGPT. */
    val chatGptSignIn: ListState = ListState.Idle,
    /** After the first successful sign-in, explain once "your ChatGPT plan is in use", tap "Got it" to dismiss. */
    val chatGptWelcome: Boolean = false,
    /** When signing out, ChatGPT did not confirm the sign-out (the local token is already cleared). */
    val chatGptRevokeUnconfirmed: Boolean = false,
    /** The connected Grok subscription; null when this provider does not exist. */
    val xaiAccount: SubscriptionAccount? = null,
    /** The provider connected through OpenRouter account authorisation; null if none. */
    val openRouterAccount: SubscriptionAccount? = null,
    /** Sign-in progress of xAI and OpenRouter. */
    val accountSignIn: AccountSignInUi = AccountSignInUi(),
    /** Id of the provider that has just signed in with an account: the UI opens its details page (see account and models, set the main model), cleared once opened. */
    val signedInProvider: String? = null,
    /**
     * Note when a provider is saved: there is no main model yet and the recommended one did not pass the trial call (see [ModelSetupViewModel.testAndSave]),
     * or this provider was saved by skipping the test (see [ModelSetupViewModel.saveWithoutTest]). Cleared once a main model is chosen.
     */
    val probeNote: String? = null,
    /** Id of the provider just saved whose recommended model did not pass the trial: the UI gives an entry "Pick main model"; cleared once chosen. */
    val pickToProbe: String? = null,
    /**
     * Progress of saving a model on the picker page and the "Use as" sheet, by provider id. Setting the main model needs a trial call first (see [ModelSetupViewModel.pick]),
     * during which it is [ListState.Running]; if it does not pass it is [ListState.Failed].
     */
    val manualPick: Map<String, ListState> = emptyMap(),
    /** Test progress on the provider page, by provider id and model name. */
    val retest: Map<Pair<String, String>, ListState> = emptyMap(),
    /** The current choice of speech to text, and the capabilities of this phone's built-in recognition (for the role card and the picker page). */
    val speech: SpeechChoice = SpeechChoice.Auto,
    val systemSpeech: SystemCapability = SystemCapability(available = false, onDevice = false),
    /** The voice catalog after migration; null means the old settings are still used. */
    val sttCatalog: VoiceCatalogSnapshot? = null,
    /** Id of the provider currently trial-transcribing a short recording; null if none. */
    val speechTesting: String? = null,
) {
    /** When there is no provider yet the form is always expanded. */
    val showForm: Boolean get() = formOpen || providers.isEmpty()

    /** Once a main model is chosen "Next" is available. */
    val canNext: Boolean get() = roles.hasMain

    /** The config actually used for this role ("Use main model" gives the main model's; for a group, the first enabled member). */
    fun configFor(role: ModelRole): ProviderConfig? =
        (roles.resolveConfig(role) ?: groups.firstOrNull { it.id == roles.resolveGroup(role) }?.enabledMembers?.firstOrNull()?.configId)
            ?.let { id -> configs.firstOrNull { it.id == id } }

    /** The config for a config id; used by group members and the picker page. */
    fun configOf(id: String): ProviderConfig? = configs.firstOrNull { it.id == id }

    /** Whether a group can be used for this role (the main model requires tool support for all members, vision requires at least one that can see images). */
    fun usable(group: ModelGroup, role: ModelRole): Boolean =
        group.usableFor(role) { id -> configOf(id)?.capabilities }

    fun providerOf(cfg: ProviderConfig): Provider? = providers.firstOrNull { it.id == cfg.providerId }

    /** Models selectable for the chat roles. The provider details also show TTS models. */
    fun options(p: Provider): List<ModelOption> = ModelOptions.ofProvider(p, configs)

    /** All models of one provider, those in use first, the rest keep their original order. */
    fun sortedOptions(p: Provider): List<ModelOption> = ModelOptions.ofProvider(p, configs, includeTts = true)
        .sortedBy { if (rolesOf(p.id, it.id).isNotEmpty()) 0 else 1 }

    /** Roles that actually use this model (including ones following "Use main model"), in the order main model, vision, light. */
    fun rolesOf(providerId: String, model: String): List<ModelRole> =
        ModelRole.entries.filter { role -> configFor(role)?.let { it.providerId == providerId && it.model == model } == true }

    /** Roles that actually use this provider. */
    fun rolesOf(p: Provider): List<ModelRole> = ModelRole.entries.filter { configFor(it)?.providerId == p.id }

    /** The chat models this provider is using, including the fallbacks of each role. */
    fun usedChatModels(p: Provider): List<String> =
        roles.referenced.mapNotNull { id -> configs.firstOrNull { it.id == id && it.providerId == p.id }?.model }
            .distinct().filter { it.isNotBlank() }

    /** Typed models that are in use, have no model list and are unverified. */
    fun unverified(p: Provider): List<String> = usedChatModels(p).filter(p::untested)

    /**
     * This provider was saved directly by skipping the test (see [ModelSetupViewModel.saveWithoutTest]): it never listed models and no model ever passed a trial.
     * The provider page uses this to say "not tested yet", instead of the general "provides no model list", which is wrong for it.
     * It no longer counts after models were listed once or a trial passed once (see [ProviderStore.rememberModels], [ProviderStore.markVerified]).
     */
    fun untested(p: Provider): Boolean = p.savedUntested

    /** This account-signed-in provider has been signed out (the ChatGPT and xAI tokens are cleared, the OpenRouter Key deleted). */
    fun signedOut(p: Provider): Boolean = when {
        p.kind == ProviderConfig.Kind.ChatGpt -> chatGptAccount?.signedIn != true
        p.kind == ProviderConfig.Kind.Xai -> xaiAccount?.signedIn != true
        p.signIn != null -> p.id !in keyed
        else -> false
    }

    /** Whether this role explicitly chose this model ("Use main model" does not count). */
    fun picked(role: ModelRole, providerId: String, model: String): Boolean {
        val id = (roles[role] as? RoleChoice.Model)?.configId ?: return false
        return configs.firstOrNull { it.id == id }?.let { it.providerId == providerId && it.model == model } == true
    }
}

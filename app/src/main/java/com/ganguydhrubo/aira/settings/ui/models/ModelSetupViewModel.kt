package com.ganguydhrubo.aira.settings.ui.models

import com.ganguydhrubo.aira.settings.ChatGptSignIns
import com.ganguydhrubo.aira.settings.ProviderPresets
import com.ganguydhrubo.aira.settings.ProviderStore
import com.ganguydhrubo.aira.settings.SignInTarget
import com.ganguydhrubo.aira.settings.accountSession
import com.ganguydhrubo.aira.settings.chatGptProvider
import com.ganguydhrubo.aira.settings.chatGptSession
import com.ganguydhrubo.aira.settings.hasKey
import com.ganguydhrubo.aira.settings.openRouterAccount
import com.ganguydhrubo.aira.settings.providerKeys
import com.ganguydhrubo.aira.settings.xaiProvider
import com.ganguydhrubo.aira.voice.SpeechChoice
import com.ganguydhrubo.aira.voice.SpeechSettings
import com.ganguydhrubo.aira.voice.SystemCapability
import com.ganguydhrubo.aira.voice.model.SttSelectionController
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * State and actions of model configuration. When adding a provider, "Test and save" saves it once models can be listed; when there is no main model yet, one recommended model is then tried with a call, and only becomes the main model if it works.
 * After the provider, address or Key changes, a running test is voided. Roles: pick from the remembered models of all connected providers; the main model first needs a trial call to pass
 * (ones that passed before are not tried again); vision, light and fallback take effect once selected; vision can also be "Use main model" or "Don't use", light can be "Use main model".
 * Shared by first setup and Settings > Models.
 */
class ModelSetupViewModel(
    internal val store: ProviderStore,
    internal val scope: CoroutineScope,
    internal val io: CoroutineDispatcher = Dispatchers.IO,
    internal val browser: SignInBrowser? = null,
    /** Where sign-in runs: the UI gives the App's own scope (it survives going to the background and UI rebuilds, and a foreground service runs meanwhile); tests use [scope]. */
    internal val signIns: ChatGptSignIns = ChatGptSignIns(scope),
    /** The speech-to-text choice; tests and the setup flow do not pass it, so the card does not appear. */
    internal val speech: SpeechSettings? = null,
    internal val systemSpeech: () -> SystemCapability = { SystemCapability(available = false, onDevice = false) },
    internal val stt: SttSelectionController? = null,
    /** Account management of the unified voice catalog: deleting a provider also clears the voice models that depend on it; tests and the setup flow may leave it out. */
    internal val voiceAccounts: com.ganguydhrubo.aira.voice.model.VoiceAccountManager? = null,
) {
    internal val _state = MutableStateFlow(snapshot(ModelSetupUi(AddForm.of(ProviderPresets.all.first()))))
    val state: StateFlow<ModelSetupUi> = _state.asStateFlow()

    internal val _speechProbe = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Provider id -> reason why the trial transcription failed when its voice model was picked (using the existing wording); cleared when it works or is picked again. */
    val speechProbe: StateFlow<Map<String, String>> = _speechProbe.asStateFlow()

    internal var testJob: Job? = null
    internal val refreshJobs = mutableMapOf<String, Job>()

    init {
        // Follow updates when storage is changed elsewhere (developer options etc.)
        scope.launch { merge(store.providers, store.configs, store.roles, store.groups).collect { sync() } }
        speech?.let { s -> scope.launch { s.choice.collect { sync() } } }
        stt?.let { controller -> scope.launch { controller.catalog.state.collect { sync() } } }
        // The sign-in ended elsewhere (cancelled from the notification) or started before the UI was rebuilt: follow its progress
        scope.launch {
            signIns.running.collect { running ->
                val prompt = signIns.devicePrompt
                val target = signIns.target
                _state.update {
                    when {
                        running && target == SignInTarget.ChatGpt && it.chatGptSignIn == ListState.Idle ->
                            it.copy(chatGptSignIn = ListState.Running)
                        !running && it.chatGptSignIn == ListState.Running -> snapshot(it.copy(chatGptSignIn = ListState.Idle))
                        running && AccountProvider.of(target) != null -> it.copy(
                            accountSignIn = it.accountSignIn.copy(
                                provider = AccountProvider.of(target),
                                running = true,
                                userCode = prompt?.userCode ?: it.accountSignIn.userCode,
                                openUrl = prompt?.openUrl ?: it.accountSignIn.openUrl,
                                expiresAtMs = prompt?.expiresAtMs ?: it.accountSignIn.expiresAtMs,
                            ),
                        )
                        !running && it.accountSignIn.running -> snapshot(it.copy(accountSignIn = AccountSignInUi()))
                        else -> it
                    }
                }
            }
        }
        // The device code's short code may arrive only after the UI is rebuilt
        scope.launch {
            signIns.device.collect { prompt ->
                if (prompt == null) return@collect
                val provider = AccountProvider.of(signIns.target) ?: return@collect
                _state.update {
                    it.copy(accountSignIn = it.accountSignIn.copy(
                        provider = provider, running = true,
                        userCode = prompt.userCode, openUrl = prompt.openUrl, expiresAtMs = prompt.expiresAtMs,
                    ))
                }
            }
        }
        // Hand the account sign-in result to the current UI (the sign-in may have been started by the UI before the rebuild)
        scope.launch {
            signIns.outcome.collect { o ->
                if (o == null) return@collect
                val provider = AccountProvider.of(o.target) ?: return@collect
                _state.update {
                    if (o.providerId != null) snapshot(it.copy(accountSignIn = AccountSignInUi(), formOpen = false, signedInProvider = o.providerId))
                    else it.copy(accountSignIn = AccountSignInUi(provider = provider, failure = o.failure))
                }
                signIns.consumeOutcome(o)
            }
        }
    }

    internal fun snapshot(ui: ModelSetupUi): ModelSetupUi {
        val providers = store.providers.value
        return ui.copy(
            providers = providers, configs = store.configs.value, roles = store.roles.value, groups = store.groups.value,
            keyed = providers.filter { store.hasKey(it.id) }.map { it.id }.toSet(),
            providerKeyMap = providers.associate { it.id to store.providerKeys(it.id) },
            chatGptAccount = store.chatGptProvider()?.let { p ->
                store.chatGptSession(p.id).let { ChatGptAccount(it?.email.orEmpty(), it?.signedIn == true) }
            },
            xaiAccount = store.xaiProvider()?.let { p ->
                store.accountSession(p.id).let { SubscriptionAccount(it?.label.orEmpty(), it?.signedIn == true) }
            },
            openRouterAccount = store.openRouterAccount()?.let { p -> SubscriptionAccount("", store.hasKey(p.id)) },
            speech = speech?.choice?.value ?: SpeechChoice.Auto,
            systemSpeech = systemSpeech(),
            sttCatalog = stt?.takeIf { it.migrated }?.catalog?.state?.value,
        )
    }

    internal fun sync() = _state.update(::snapshot)

    // ---------- ---------- Add provider ----------

    /**
     * Conclusion of the trial call: passed, [model] did not call a tool, failed ([message] is the reason for people).
     */
    internal sealed interface ProbeOutcome {
        data object Passed : ProbeOutcome
        data class NoToolCall(val model: String) : ProbeOutcome
        data class Failed(val message: String) : ProbeOutcome
    }

    companion object {
        /** The longest to wait for a trial call of a user-specified model. */
        const val PROBE_TIMEOUT_MS = 20_000L

        /** The longest name of a custom provider in characters (so that a provider list row fits it). */
        const val MAX_NAME = 32
    }
}

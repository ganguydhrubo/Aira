package com.ganguydhrubo.aira.settings.ui.models

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.model.ListedModel
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.ModelGroup
import com.ganguydhrubo.aira.core.model.ModelRole
import com.ganguydhrubo.aira.core.model.OpenAiServiceTier
import com.ganguydhrubo.aira.core.net.ProxyFailure
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.settings.ModelContextSettings
import com.ganguydhrubo.aira.settings.ModelOption
import com.ganguydhrubo.aira.settings.ModelOptions
import com.ganguydhrubo.aira.settings.Provider
import com.ganguydhrubo.aira.settings.ProviderConfig
import com.ganguydhrubo.aira.settings.RoleChoice
import com.ganguydhrubo.aira.settings.choose
import com.ganguydhrubo.aira.settings.configFor
import com.ganguydhrubo.aira.settings.deleteGroup
import com.ganguydhrubo.aira.settings.ensureConfig
import com.ganguydhrubo.aira.settings.ensureConfigId
import com.ganguydhrubo.aira.settings.isMainModel
import com.ganguydhrubo.aira.settings.markTyped
import com.ganguydhrubo.aira.settings.markVerified
import com.ganguydhrubo.aira.settings.moveFallback
import com.ganguydhrubo.aira.settings.saveGroup
import com.ganguydhrubo.aira.settings.setDailyTokenBudget
import com.ganguydhrubo.aira.settings.setFallback
import com.ganguydhrubo.aira.settings.setModelContext
import com.ganguydhrubo.aira.settings.setModelServiceTier
import com.ganguydhrubo.aira.settings.setModelVision
import com.ganguydhrubo.aira.settings.setReasoningEffort
import com.ganguydhrubo.aira.voice.SpeechChoice
import com.ganguydhrubo.aira.voice.TranscribeMethod
import com.ganguydhrubo.aira.voice.model.VoiceAccount
import com.ganguydhrubo.aira.voice.model.VoiceCapability
import com.ganguydhrubo.aira.voice.model.VoiceModelRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.ganguydhrubo.aira.settings.ui.models.ModelSetupViewModel.ProbeOutcome

// Model settings: pick role, backup, model group, voice model and per-model settings
/** Set this provider's default model (see [ModelOptions.defaultMain]) as the main model: like [pick] it does a trial call first, progress is in [ModelSetupUi.manualPick]. */
fun ModelSetupViewModel.useAsMain(providerId: String) {
    val p = store.provider(providerId) ?: return
    val options = ModelOptions.ofProvider(p, store.list())
    val m = ModelOptions.defaultMain(options) ?: options.firstOrNull()?.id ?: return
    pick(ModelRole.Main, providerId, m)
}

fun ModelSetupViewModel.setReasoningEffort(role: ModelRole, effort: String?) {
    store.setReasoningEffort(role, effort)
    sync()
}

fun ModelSetupViewModel.setModelContext(configId: String, settings: ModelContextSettings): Boolean {
    val saved = store.setModelContext(configId, settings)
    sync()
    return saved
}

fun ModelSetupViewModel.setDailyTokenBudget(providerId: String, limit: Long?): Boolean {
    val saved = store.setDailyTokenBudget(providerId, limit)
    sync()
    return saved
}

fun ModelSetupViewModel.setModelVision(providerId: String, model: String, sees: Boolean) {
    store.setModelVision(providerId, model, sees)
    sync()
}

fun ModelSetupViewModel.setModelServiceTier(providerId: String, model: String, tier: OpenAiServiceTier?): Boolean {
    val saved = store.setModelServiceTier(providerId, model, tier)
    sync()
    return saved
}

/**
 * Explicitly change the role in the provider details "Use as".
 * The main model does a trial call first like [pick]; vision and light also do a trial call first when typed in (not in the list) (see [verifyTyped]). Nothing changes if it fails;
 * progress and reason are in [ModelSetupUi.manualPick]. Calls [onDone] after a successful save.
 */
fun ModelSetupViewModel.useFromProvider(role: ModelRole, providerId: String, model: String, onDone: () -> Unit = {}) {
    saveModelSelection(
        providerId, model, clearNote = role == ModelRole.Main,
        // The main model still does a trial call first; vision and light are only tried when typed in (not in the list), ones in the list are not tried
        verify = when {
            role == ModelRole.Main -> { p, name -> verifyMain(p, name) }
            else -> { p, name -> if (listed(p, name)) null else verifyTyped(p, name, role) }
        },
        onPicked = onDone,
    ) { provider, name ->
        val caps = ModelOptions.ofProvider(provider, store.list()).firstOrNull { it.id == name }?.capabilities
            ?: ModelOptions.baseOf(provider)
        if (store.use(role, provider.id, name, caps)) null else tr(R.string.model_context_save_failed)
    }
}

/**
 * Save a chat model picked from the list. The main model first does a trial call with this model (see [verifyMain]) and only switches if it passes,
 * if it fails the old main model stays; vision and light do no trial call. Typed ones go through [pickManual].
 */
fun ModelSetupViewModel.pick(role: ModelRole, providerId: String, model: String, onPicked: () -> Unit = {}) =
    pickRole(role, providerId, model, onPicked, if (role == ModelRole.Main) { p, name -> verifyMain(p, name) } else null)

/**
 * A model name typed on the picker page: whichever role, it does a trial call first (see [verifyTyped]; for the main model see [verifyMain]) and is only used if it works,
 * ones not in the list are recorded as typed; if it fails the reason is explained and the old choice stays.
 */
fun ModelSetupViewModel.pickManual(role: ModelRole, providerId: String, model: String, onPicked: () -> Unit = {}) =
    pickRole(role, providerId, model, onPicked) { p, name ->
        if (role == ModelRole.Main) verifyMain(p, name) else verifyTyped(p, name, role)
    }

internal fun ModelSetupViewModel.pickRole(
    role: ModelRole, providerId: String, model: String, onPicked: () -> Unit,
    verify: (suspend (Provider, String) -> String?)?,
) {
    saveModelSelection(providerId, model, clearNote = role == ModelRole.Main, onPicked = onPicked, verify = verify) { provider, name ->
        if (use(role, provider, name, ModelOptions.ofProvider(provider, store.list()))) null
        else tr(R.string.model_context_save_failed)
    }
}

/** Save a fallback model picked from the list, normally without a trial call; the main model's fallback is an exception, see below. Typed ones go through [pickFallbackManual]. */
fun ModelSetupViewModel.pickFallback(role: ModelRole, slot: Int, providerId: String, model: String, onPicked: () -> Unit = {}) =
    saveFallback(role, slot, providerId, model, onPicked, verify = if (role != ModelRole.Main) null else { p, name ->
        // Fallback of the main model: for a provider saved by skipping the test, or a model not in the list (typed in), do a trial call first
        if (!p.savedUntested && listed(p, name)) null else verifyTyped(p, name, ModelRole.Main)
    })

/**
 * [model] is in the model catalog this provider listed, and Aira can use it ([ListedModel.usable]: ones the catalog says only work on another endpoint do not count).
 * Ones that cannot be used are handled like typed ones, with a trial call first: a model in the catalog that Aira does not speak must not be silently set as vision/light/fallback.
 */
internal fun ModelSetupViewModel.listed(p: Provider, model: String): Boolean = p.models.orEmpty().any { it.id == model && it.usable }

/** A typed model name in a fallback: do a trial call first (see [verifyTyped]) and only set it if it works; if it fails this slot stays unchanged. */
fun ModelSetupViewModel.pickFallbackManual(role: ModelRole, slot: Int, providerId: String, model: String, onPicked: () -> Unit = {}) =
    saveFallback(role, slot, providerId, model, onPicked) { p, name -> verifyTyped(p, name, role) }

/** Move one place in the fallback chain (up/down), see [com.ganguydhrubo.aira.settings.moveFallback]. */
fun ModelSetupViewModel.moveFallback(role: ModelRole, from: Int, to: Int) {
    if (store.moveFallback(role, from, to)) sync()
}

internal fun ModelSetupViewModel.saveFallback(
    role: ModelRole, slot: Int, providerId: String, model: String, onPicked: () -> Unit,
    verify: (suspend (Provider, String) -> String?)?,
) {
    saveModelSelection(providerId, model, clearNote = true, onPicked = onPicked, verify = verify) { provider, name ->
        if (store.configFor(role)?.let { it.providerId == provider.id && it.model == name } == true) {
            return@saveModelSelection tr(if (role == ModelRole.Main) R.string.main_fallback_is_main else R.string.main_fallback_failed)
        }
        val caps = ModelOptions.ofProvider(provider, store.list()).firstOrNull { it.id == name }?.capabilities
            ?: ModelOptions.baseOf(provider)
        val targetCaps = if (role == ModelRole.Vision) caps.copy(vision = true) else caps.copy(toolCalls = true)
        val configId = store.ensureConfigId(provider.id, name, targetCaps)
        if (configId != null && store.setFallback(role, slot, configId)) null
        else tr(R.string.main_fallback_failed)
    }
}

/**
 * The picker page and the "Use as" sheet save a model: if there is a [verify], it goes through it first (the trial call for setting the main model),
 * then [save]. Progress and reason are recorded in [ModelSetupUi.manualPick].
 */
internal fun ModelSetupViewModel.saveModelSelection(
    providerId: String, model: String, clearNote: Boolean, onPicked: () -> Unit,
    verify: (suspend (Provider, String) -> String?)? = null,
    save: (Provider, String) -> String?,
) {
    val name = model.trim()
    if (name.isEmpty() || _state.value.manualPick[providerId] == ListState.Running) return
    _state.update { it.copy(manualPick = it.manualPick + (providerId to ListState.Running)) }
    scope.launch {
        val problem = try {
            val checked = store.provider(providerId)
            when {
                checked == null -> tr(R.string.model_context_save_failed)
                else -> verify?.invoke(checked, name)
            } ?: withContext(io) {
                val provider = store.provider(providerId) ?: return@withContext tr(R.string.model_context_save_failed)
                val failure = save(provider, name)
                if (failure == null && provider.models.orEmpty().none { it.id == name }) {
                    store.markTyped(providerId, name)
                }
                failure
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            tr(R.string.model_context_save_failed)
        }
        _state.update {
            snapshot(it.copy(
                manualPick = if (problem == null) it.manualPick - providerId
                    else it.manualPick + (providerId to ListState.Failed(problem)),
                probeNote = if (problem == null && clearNote) null else it.probeNote,
                pickToProbe = if (problem == null && clearNote) null else it.pickToProbe,
            ))
        }
        if (problem == null) onPicked()
    }
}

/** Remove the fallback in slot [slot] of the given role. */
fun ModelSetupViewModel.clearFallback(role: ModelRole, slot: Int) {
    scope.launch {
        withContext(io) { store.setFallback(role, slot, null) }
        sync()
    }
}

/** Remove the main model's fallback in slot [slot] (item 3). */
fun ModelSetupViewModel.clearFallback(slot: Int) = clearFallback(ModelRole.Main, slot)

/** Fixed options for vision and light: "Use main model" or (vision only) "Don't use". */
fun ModelSetupViewModel.choose(role: ModelRole, choice: RoleChoice) {
    scope.launch {
        withContext(io) { store.choose(role, choice) }
        sync()
    }
}

/** Switch a role to a model group; does nothing if the group is not usable. */
fun ModelSetupViewModel.chooseGroup(role: ModelRole, groupId: String) {
    scope.launch {
        withContext(io) { store.choose(role, RoleChoice.Group(groupId)) }
        sync()
    }
}

/** Save a group (new or replacing the same id); returns false if a member config does not exist, or a main-model group does not have tool support for all members. */
suspend fun ModelSetupViewModel.saveGroup(group: ModelGroup): Boolean = withContext(io) { store.saveGroup(group) }

suspend fun ModelSetupViewModel.deleteGroup(groupId: String) = withContext(io) { store.deleteGroup(groupId) }

/** When editing a group, add a "provider + model" as a member: reuse the existing config, if none build one from the current capabilities. */
suspend fun ModelSetupViewModel.ensureConfig(providerId: String, model: String): String? = withContext(io) {
    val p = store.provider(providerId) ?: return@withContext null
    val caps = ModelOptions.ofProvider(p, store.list()).firstOrNull { it.id == model }?.capabilities
        ?: ModelOptions.baseOf(p)
    store.ensureConfig(providerId, model, caps)
}

/** Choose "Phone built-in" or "Don't use", takes effect at once. */
fun ModelSetupViewModel.pickSpeech(choice: SpeechChoice) {
    if (choice is SpeechChoice.Provider) return
    if (stt?.migrated == true) {
        when (choice) {
            SpeechChoice.Auto, SpeechChoice.System, SpeechChoice.Off -> {
                if (choice != SpeechChoice.Off) speech?.retrySystem()
                stt.select(choice)
            }
            else -> return
        }
    } else {
        speech?.set(choice)
    }
    _speechProbe.value = emptyMap()
    sync()
}

/** A catalog selection after migration only writes the model reference, no trial transcription, no protocol probing. */
fun ModelSetupViewModel.pickSttModel(ref: VoiceModelRef, onPicked: () -> Unit = {}) {
    val controller = stt?.takeIf { it.migrated } ?: return
    controller.select(ref)
    _speechProbe.value = emptyMap()
    sync()
    onPicked()
}

/**
 * After migration select directly by catalog reference; before migration, no longer probe the endpoint with a silent trial transcription, instead turn it into an explicit choice by provider type (default endpoint),
 * then call [onPicked]. An old choice still carries an explicit [TranscribeMethod] after migration, so it is not probed again at runtime.
 */
fun ModelSetupViewModel.pickSpeechModel(providerId: String, model: String, onPicked: () -> Unit = {}) {
    val m = model.trim()
    if (m.isEmpty() || _state.value.speechTesting != null) return
    val migrated = stt?.takeIf { it.migrated }
    if (migrated != null) {
        val snapshot = migrated.catalog.state.value
        val matches = snapshot.models.filter { candidate ->
            candidate.id == m && candidate.stt != null && snapshot.services.any { service ->
                service.id == candidate.serviceId && (
                    service.id == "provider:$providerId" ||
                        (service.account as? VoiceAccount.ExistingProvider)?.providerId == providerId
                    )
            }
        }.map { VoiceModelRef(it.serviceId, it.id, VoiceCapability.STT) }
        if (matches.size == 1) pickSttModel(matches.single(), onPicked)
        return
    }
    val settings = speech ?: return
    val p = store.provider(providerId) ?: return
    // Before migration there is no catalog to rely on, so turn it into an explicit choice by provider type; default endpoint, no more trial transcription probing
    val method = if (p.kind == ProviderConfig.Kind.Gemini) TranscribeMethod.GeminiInline else TranscribeMethod.AudioTranscriptions
    settings.set(SpeechChoice.Provider(p.id, m, method))
    sync()
    onPicked()
}

internal fun ModelSetupViewModel.proxyReason(e: ModelError.Proxy): String = tr(
    if (e.failure == ProxyFailure.AuthFailed) R.string.net_proxy_auth_failed else R.string.net_proxy_unreachable,
)

/** When the picker page opens, the last trial transcription result is voided. */
fun ModelSetupViewModel.clearSpeechProbe() { _speechProbe.value = emptyMap() }

/** When the picker page or the "Use as" sheet opens, clear the last saved result; ones still doing a trial call are kept (they update themselves when done). */
fun ModelSetupViewModel.clearManualPick() = _state.update { it.copy(manualPick = it.manualPick.filterValues { v -> v == ListState.Running }) }

/** Only test the one model the user confirmed on the provider page. */
fun ModelSetupViewModel.retestModel(providerId: String, model: String) {
    val provider = store.provider(providerId) ?: return
    val key = providerId to model
    if (model !in _state.value.usedChatModels(provider) || _state.value.retest[key] == ListState.Running) return
    _state.update { it.copy(retest = it.retest + (key to ListState.Running)) }
    scope.launch {
        val outcome = probeSaved(provider, model)
        val problem = when {
            outcome is ProbeOutcome.Failed -> outcome.message
            outcome is ProbeOutcome.NoToolCall && store.isMainModel(providerId, model) ->
                tr(R.string.model_probe_no_tools_pick, model)
            else -> null
        }
        if (problem == null) withContext(io) { store.markVerified(providerId, model) }
        _state.update {
            snapshot(it.copy(retest = if (problem == null) it.retest - key else it.retest + (key to ListState.Failed(problem))))
        }
    }
}

internal fun ModelSetupViewModel.use(role: ModelRole, p: Provider, model: String, options: List<ModelOption>): Boolean {
    val caps = options.firstOrNull { it.id == model }?.capabilities ?: ModelOptions.baseOf(p)
    return store.use(role, p.id, model, caps)
}

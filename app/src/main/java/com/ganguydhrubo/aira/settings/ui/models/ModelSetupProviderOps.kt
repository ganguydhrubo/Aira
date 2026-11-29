package com.ganguydhrubo.aira.settings.ui.models

import com.ganguydhrubo.aira.core.model.ListFailure
import com.ganguydhrubo.aira.core.model.ListedModel
import com.ganguydhrubo.aira.core.model.ModelListResult
import com.ganguydhrubo.aira.settings.Provider
import com.ganguydhrubo.aira.settings.ProviderConfig
import com.ganguydhrubo.aira.settings.accountSession
import com.ganguydhrubo.aira.settings.addProviderKey
import com.ganguydhrubo.aira.settings.chatGptSession
import com.ganguydhrubo.aira.settings.hasKey
import com.ganguydhrubo.aira.settings.listModels
import com.ganguydhrubo.aira.settings.rememberModels
import com.ganguydhrubo.aira.settings.removeProvider
import com.ganguydhrubo.aira.settings.removeProviderKey
import com.ganguydhrubo.aira.settings.setProviderNickname
import com.ganguydhrubo.aira.settings.signOutAccount
import com.ganguydhrubo.aira.settings.signOutChatGpt
import com.ganguydhrubo.aira.settings.updateProviderKey
import com.ganguydhrubo.aira.voice.model.VoiceModelRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.ganguydhrubo.aira.chat.ui.isActive

// Model settings: refresh list, change Key, change note and remove provider
/** Change this provider's note (see [com.ganguydhrubo.aira.settings.Provider.nickname]); empty means remove it. */
fun ModelSetupViewModel.renameProvider(providerId: String, nickname: String?) {
    store.setProviderNickname(providerId, nickname)
    sync()
}

/** List this provider's models again and remember them; on failure the reason is recorded. */
fun ModelSetupViewModel.refresh(providerId: String) {
    val p = store.provider(providerId) ?: return
    if (refreshJobs[providerId]?.isActive == true) return
    _state.update { it.copy(listing = it.listing + (providerId to ListState.Running)) }
    refreshJobs[providerId] = scope.launch {
        val r = listSafely { store.listModels(p) }
        val models: List<ListedModel>? = when (r) {
            is ModelListResult.Ok -> r.models
            is ModelListResult.Failed -> if (r.reason == ListFailure.NotSupported) emptyList() else null
        }
        if (models != null) withContext(io) { store.rememberModels(p.id, models) }
        val after = if (r is ModelListResult.Failed && models == null) ListState.Failed(listMessage(r)) else ListState.Idle
        _state.update { snapshot(it.copy(listing = it.listing + (providerId to after))) }
    }
}

/** When the picker page or provider page opens: list once for providers that have no remembered list yet. */
fun ModelSetupViewModel.ensureListed() {
    _state.value.providers.filter { it.models == null && _state.value.listing[it.id] == null && listable(it) }.forEach { refresh(it.id) }
}

/** A provider that was signed out cannot list models, wait for sign-in again. */
internal fun ModelSetupViewModel.listable(p: Provider) = if (p.signIn != null) store.hasKey(p.id) else when (p.kind) {
    ProviderConfig.Kind.ChatGpt -> store.chatGptSession(p.id)?.signedIn == true
    ProviderConfig.Kind.Xai -> store.accountSession(p.id)?.signedIn == true
    else -> true
}

/**
 * Change the Key, then list models again with the new Key. Zero-width characters are removed first; line breaks and other characters that cannot go into a request header are not saved and no models are listed.
 */
fun ModelSetupViewModel.changeKey(providerId: String, apiKey: String) {
    val k = headerKey(apiKey) ?: return
    if (k.isEmpty()) return
    scope.launch {
        try {
            withContext(io) { store.updateProviderKey(providerId, k) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(listing = it.listing + (providerId to ListState.Failed(listFailureText(e)))) }
            return@launch
        }
        refreshJobs.remove(providerId)?.cancel()
        refresh(providerId)
        sync()
    }
}

fun ModelSetupViewModel.addProviderKey(providerId: String, apiKey: String) {
    val k = headerKey(apiKey) ?: return
    if (k.isEmpty()) return
    scope.launch {
        try {
            withContext(io) { store.addProviderKey(providerId, k) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(listing = it.listing + (providerId to ListState.Failed(listFailureText(e)))) }
            return@launch
        }
        refreshJobs.remove(providerId)?.cancel()
        refresh(providerId)
        sync()
    }
}

fun ModelSetupViewModel.removeProviderKey(providerId: String, keyToRemove: String) {
    scope.launch {
        try {
            withContext(io) { store.removeProviderKey(providerId, keyToRemove) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(listing = it.listing + (providerId to ListState.Failed(listFailureText(e)))) }
            return@launch
        }
        refreshJobs.remove(providerId)?.cancel()
        refresh(providerId)
        sync()
    }
}

/** Before deleting a provider, preview the voice model capability references under it; the delete panel uses it to explain the impact. */
fun ModelSetupViewModel.providerVoiceUsage(providerId: String): List<com.ganguydhrubo.aira.voice.model.VoiceModelRef> =
    voiceAccounts?.providerVoiceUsage(providerId) ?: emptyList()

/** Delete the provider and its Key; roles using it fall back to the default, voice models that depend on it are cleared too. */
fun ModelSetupViewModel.removeProvider(providerId: String) {
    scope.launch {
        withContext(io) {
            // For ChatGPT, sign out on the server first, then delete
            when (store.provider(providerId)?.kind) {
                ProviderConfig.Kind.ChatGpt -> store.signOutChatGpt(providerId)
                ProviderConfig.Kind.Xai -> store.signOutAccount(providerId)
                else -> Unit
            }
            // Keys obtained by OpenRouter authorisation are deleted together with the provider; the Key on the OpenRouter side must be deleted by the user on the Keys page
            store.removeProvider(providerId)
            voiceAccounts?.deleteProviderWithVoiceUsage(providerId)
        }
        _state.update { snapshot(it.copy(listing = it.listing - providerId)) }
    }
}

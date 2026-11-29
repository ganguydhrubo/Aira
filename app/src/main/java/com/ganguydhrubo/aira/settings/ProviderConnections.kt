package com.ganguydhrubo.aira.settings

import com.ganguydhrubo.aira.core.model.ListedModel
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Provider storage: connections, remembered models, verification state and removing providers
/**
 * Adds or replaces a model configuration with the same id (a new one must also be handed to [choose], otherwise nobody uses it and it is deleted on the next read).
 * The configuration hangs under the provider that [ProviderConfig.providerId] points to (API type, address and name follow the provider's);
 * if it points to none or to one that does not exist, the matching provider is looked up by API type, address and name, and a new one is created if not found.
 * [apiKey] is that provider's key: null means no change, an empty string means clear.
 */
fun ProviderStore.save(cfg: ProviderConfig, apiKey: String?) {
    synchronized(this) {
        val p = provider(cfg.providerId) ?: findOrAddProvider(ProviderConnection.displayName(cfg), cfg.kind, cfg.baseUrl)
        val attached = cfg.copy(providerId = p.id, kind = p.kind, baseUrl = p.baseUrl, name = p.name)
        val list = _configs.value
        val i = list.indexOfFirst { it.id == cfg.id }
        if (attached.id in _roles.value.referenced && !attached.canUseForChat()) {
            require(list.getOrNull(i)?.let { it.providerId == p.id && it.model == attached.model } == true)
        }
        _configs.value = if (i >= 0) list.toMutableList().also { it[i] = attached } else list + attached
        if (apiKey != null) setKey(p.id, apiKey)
        writeConfig()
    }
}

/**
 * "Test and save" connected to a provider: saves it (name, API type, address, key) and the listed models.
 * If a provider with the same API type, address and name already exists, that one is updated (new key, new list) rather than added twice.
 * When [apiKey] is null, the stored key is not changed. [verified] is the model names that replied to the trial call this time, recorded into [Provider.verifiedModels];
 * [typed] is those among them typed in by the user, recorded into [Provider.typedModels].
 * [signIn] is where the key came from (see [Provider.signIn]): null if the user typed the key, or the mark of that provider if it came from authorisation.
 * The two origins are separate providers (not merged even with the same address and name): authorisation does not displace a key the user typed, and signing out deletes only the authorised one.
 * [untested] true means the user skipped the test and saved directly (see [Provider.savedUntested]): no model was listed and no trial call was made.
 * If this provider already exists and has listed models or been verified, it is not marked untested again because of this parameter.
 */
fun ProviderStore.connect(
    name: String, kind: ProviderConfig.Kind, baseUrl: String, apiKey: String?, models: List<ListedModel>,
    sessionHeader: String? = ProviderPresets.forBaseUrl(baseUrl)?.sessionHeader,
    verified: Set<String> = emptySet(),
    signIn: String? = null,
    typed: Set<String> = emptySet(),
    untested: Boolean = false,
    nickname: String? = null,
): Provider {
    return synchronized(this) {
        val found = findOrAddProvider(name, kind, baseUrl, signIn)
        // When the test is skipped there is no list to save: keep what this provider listed before, and do not overwrite the existing list with an empty one
        val listed = if (untested && models.isEmpty()) found.models ?: models else models
        val p = found.copy(
            models = listed, sessionHeader = sessionHeader,
            verifiedModels = found.verifiedModels + verified, typedModels = found.typedModels + typed,
            // It is "untested" only if this time it was not tested, this provider has no verified models, and it never listed a list; in every other case it counts as tested
            savedUntested = untested && verified.isEmpty() && found.verifiedModels.isEmpty() && listed.isEmpty(),
            // If no note was given this time, keep the old one; the note does not take part in finding the same provider (see [Provider.nickname])
            nickname = Provider.cleanNickname(nickname) ?: found.nickname,
        )
        _providers.value = _providers.value.map { if (it.id == p.id) p else it }
        repairUnavailableReasoningEfforts()
        if (apiKey != null) setKey(p.id, apiKey)
        writeConfig()
        return p
    }
}

/** Changes this provider's note (see [Provider.nickname]); an empty one removes the note. Like other changes it is made under the lock and written to the same configuration file. */
fun ProviderStore.setProviderNickname(providerId: String, nickname: String?) {
    synchronized(this) {
        val p = provider(providerId) ?: return
        val clean = Provider.cleanNickname(nickname)
        if (p.nickname == clean) return
        _providers.value = _providers.value.map {
            if (it.id == providerId) it.copy(nickname = clean) else it
        }
        writeConfig()
    }
}

/** Records the models the provider listed most recently. Once listed, "untested" no longer holds (the provider saved by skipping the test has its mark cleared here). */
fun ProviderStore.rememberModels(providerId: String, models: List<ListedModel>) {
    synchronized(this) {
        if (provider(providerId) == null) return
        _providers.value = _providers.value.map {
            if (it.id == providerId) it.copy(models = models, savedUntested = false) else it
        }
        repairUnavailableReasoningEfforts()
        writeConfig()
    }
}

/**
 * Records that [model] got a reply to a trial call on this provider (see [Provider.verifiedModels]).
 * Passing the trial means "untested" no longer holds, and the provider saved by skipping the test has its mark cleared here; this must also be cleared when the model is already in
 * [Provider.verifiedModels], so do not return early.
 */
fun ProviderStore.markVerified(providerId: String, model: String) {
    synchronized(this) {
        val p = provider(providerId) ?: return
        if (model in p.verifiedModels && !p.savedUntested) return
        _providers.value = _providers.value.map {
            if (it.id == providerId) it.copy(verifiedModels = it.verifiedModels + model, savedUntested = false) else it
        }
        writeConfig()
    }
}

/** Records a [model] the user typed in on this provider (see [Provider.typedModels]). */
fun ProviderStore.markTyped(providerId: String, model: String) {
    synchronized(this) {
        val p = provider(providerId) ?: return
        if (model in p.typedModels) return
        _providers.value = _providers.value.map { if (it.id == providerId) it.copy(typedModels = it.typedModels + model) else it }
        writeConfig()
    }
}

/**
 * Deletes a provider: the model configurations and key under it are deleted together. Roles that used it go back to default (main model becomes unselected, vision is not used, light uses the main model);
 * the UI explains before deleting which roles must be chosen again. If it is ChatGPT's, the registered client_id is forgotten too (the local identifier is kept):
 * the next sign-in registers again, and may use a different account.
 */
fun ProviderStore.removeProvider(providerId: String) {
    synchronized(this) {
        if (provider(providerId)?.kind == ProviderConfig.Kind.ChatGpt) {
            writeAtomically(chatGptHostFile, buildJsonObject { put("hostId", chatGptRegistration().first) }.toString())
        }
        _providers.value = _providers.value.filterNot { it.id == providerId }
        val gone = _configs.value.filter { it.providerId == providerId }.map { it.id }.toSet()
        _configs.value = _configs.value.filterNot { it.providerId == providerId }
        // The group loses these members; a group left with no members is deleted, and roles that used it go back to default
        _groups.value = _groups.value
            .map { g -> g.copy(members = g.members.filterNot { it.configId in gone }) }
            .filter { it.members.isNotEmpty() }
        repairGroupRoles()
        _roles.value = _roles.value.keepOnly(_configs.value.map { it.id }.toSet(), usableGroupIds())
        prune()
        if (providerId in keys) setKey(providerId, "")
        _providerKeyRevisions.value -= providerId
        writeConfig()
    }
}

internal fun ProviderStore.findOrAddProvider(name: String, kind: ProviderConfig.Kind, baseUrl: String, signIn: String? = null): Provider {
    val key = ProviderConnection.keyOf(kind, baseUrl, name)
    _providers.value.firstOrNull { it.key == key && it.signIn == signIn }?.let { return it }
    val p = Provider(newId(), name.trim(), kind, baseUrl.trim(), signIn = signIn)
    _providers.value = _providers.value + p
    return p
}

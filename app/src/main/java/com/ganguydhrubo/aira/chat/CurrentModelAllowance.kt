package com.ganguydhrubo.aira.chat

import com.ganguydhrubo.aira.core.model.ModelGroup
import com.ganguydhrubo.aira.core.model.ModelRole
import com.ganguydhrubo.aira.settings.ModelChoice
import com.ganguydhrubo.aira.settings.Provider
import com.ganguydhrubo.aira.settings.ProviderConfig
import com.ganguydhrubo.aira.settings.ProviderStore
import com.ganguydhrubo.aira.settings.RoleChoices
import com.ganguydhrubo.aira.settings.effectiveRoles

/**
 * What the "Current model" section of the usage panel shows: the display name of the main model, and its related providers (balance is queried per provider).
 */
data class CurrentModelAllowance(
    val modelLabel: String,
    val providers: List<Provider>,
)

/**
 * When the main model is a concrete model it shows the model identifier (the same convention as the model row in settings, see [com.ganguydhrubo.aira.settings.ui.models.ModelsCopy.modelLine];
 * `ProviderConfig.name` in a configuration built by `use()` is the provider name and cannot be used as the model name), and the balance is queried only for its one provider;
 * when it is a model group it shows the group name, and the balance is shown per enabled member provider with duplicates removed. If no main model is chosen, or the referenced configuration or provider
 * no longer exists (key deleted, configuration pruned), it returns null and the panel does not show this section.
 */
fun currentModelAllowance(
    roles: RoleChoices, configs: List<ProviderConfig>, groups: List<ModelGroup>, providers: List<Provider>,
): CurrentModelAllowance? {
    val configId = roles.resolveConfig(ModelRole.Main)
    if (configId != null) {
        val config = configs.firstOrNull { it.id == configId } ?: return null
        val provider = providers.firstOrNull { it.id == config.providerId } ?: return null
        return CurrentModelAllowance(config.model, listOf(provider))
    }
    val groupId = roles.resolveGroup(ModelRole.Main) ?: return null
    val group = groups.firstOrNull { it.id == groupId } ?: return null
    val used = group.enabledMembers
        .mapNotNull { member -> configs.firstOrNull { it.id == member.configId } }
        .mapNotNull { config -> providers.firstOrNull { it.id == config.providerId } }
        .distinctBy { it.id }
    if (group.name.isBlank() && used.isEmpty()) return null
    return CurrentModelAllowance(group.name, used)
}

/**
 * The main model of this conversation right now: [mainOverride] is the choice stored by the conversation itself (the main-model entry above the input box), and it goes through
 * the same resolution entry as task start (`ProviderStore.effectiveRoles`) -- the model the panel shows must match what the next task of this conversation
 * really uses; when the choice is no longer valid (configuration deleted, group unavailable) it falls back to the global main model.
 */
fun currentModelAllowance(store: ProviderStore, mainOverride: ModelChoice? = null): CurrentModelAllowance? =
    currentModelAllowance(store.effectiveRoles(mainOverride), store.configs.value, store.groups.value, store.providers.value)

package com.ganguydhrubo.aira.voice.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.settings.Provider
import com.ganguydhrubo.aira.settings.ui.models.ModelsCopy
import com.ganguydhrubo.aira.ui.components.ActionSheet
import com.ganguydhrubo.aira.ui.components.FallbackChainCard
import com.ganguydhrubo.aira.ui.components.FallbackChainItem
import com.ganguydhrubo.aira.ui.components.SheetAction
import com.ganguydhrubo.aira.voice.model.SttSelection
import com.ganguydhrubo.aira.voice.model.VoiceCapability
import com.ganguydhrubo.aira.voice.model.VoiceCatalogSnapshot
import com.ganguydhrubo.aira.voice.model.VoiceFallbacks
import com.ganguydhrubo.aira.voice.model.VoiceModelRef

/**
 * The fallback chain on the voice input / read-aloud pages: the same card as the chat model's fallback chain ([FallbackChainCard]).
 * It is not shown when the chain head is not chosen or the chain head is recognition that shows words as you speak (that kind of recognition cannot switch models midway). Fallbacks list only models that can enter the chain, not the chain head itself;
 * a voice model that a chat account brings and that is not yet in the catalog is written into the catalog first when selected.
 */
@Composable
internal fun VoiceFallbackSection(
    capability: VoiceCapability,
    snapshot: VoiceCatalogSnapshot,
    providers: List<Provider>,
    voiceVm: VoiceCatalogViewModel,
) {
    val selections = snapshot.selections
    val (primary, chain) = when (capability) {
        VoiceCapability.STT -> (selections.stt as? SttSelection.Model)?.ref to selections.sttFallbacks
        VoiceCapability.TTS -> selections.tts to selections.ttsFallbacks
        VoiceCapability.REALTIME -> null to emptyList()
    }
    if (primary == null) return
    val primaryModel = snapshot.models.firstOrNull { it.serviceId == primary.serviceId && it.id == primary.modelId } ?: return
    if (!VoiceFallbacks.eligible(primaryModel, capability)) return

    val options = voiceOptions(capability, snapshot, providers)
    val label = stringResource(if (capability == VoiceCapability.STT) R.string.voice_hub_stt else R.string.voice_hub_tts)
    var picking by rememberSaveable(capability.name) { mutableStateOf<Int?>(null) }

    @Composable
    fun item(ref: VoiceModelRef): FallbackChainItem {
        val option = options.firstOrNull { it.ref == ref }
        return FallbackChainItem(
            name = option?.model?.displayName?.ifBlank { null } ?: option?.model?.id ?: ModelsCopy.UNSET,
            detail = option?.let { voiceSourceLabel(it.source) }.orEmpty(),
            missing = option == null,
        )
    }

    FallbackChainCard(
        title = stringResource(R.string.model_fallback_chain_title, label),
        primary = item(primary),
        fallbacks = chain.map { item(it) },
        max = VoiceFallbacks.MAX,
        tagPrefix = "voice-fallback-${capability.name.lowercase()}",
        icon = ModelsCopy.FALLBACK_ICON,
        removeBody = { model -> stringResource(R.string.model_fallback_remove_body, model, label) },
        footer = stringResource(
            if (capability == VoiceCapability.STT) R.string.voice_fallback_footer_stt else R.string.voice_fallback_footer_tts,
        ),
        onPick = { slot -> picking = slot },
        onRemove = { slot -> voiceVm.catalog.setFallback(capability, slot, null) },
        onMove = { from, to -> voiceVm.catalog.moveFallback(capability, from, to) },
    )

    val slot = picking ?: return
    val candidates = options.filter { it.ref != primary && VoiceFallbacks.eligible(it.model, capability) }
    val actions = if (candidates.isEmpty()) {
        listOf(SheetAction(stringResource(R.string.voice_fallback_none), searchable = false) { picking = null })
    } else {
        candidates.map { option ->
            val name = option.model.displayName.ifBlank { option.model.id }
            SheetAction(stringResource(R.string.voice_fallback_pick_option, name, voiceSourceLabel(option.source))) {
                picking = null
                voiceVm.catalog.setFallback(capability, slot, voiceVm.ensureInCatalog(option))
            }
        }
    }
    ActionSheet(
        title = stringResource(R.string.voice_fallback_pick_title, label),
        actions = actions,
        searchHint = stringResource(R.string.search),
        onDismiss = { picking = null },
    )
}

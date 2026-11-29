package com.ganguydhrubo.aira.voice.model

import android.content.Context
import com.ganguydhrubo.aira.core.model.TtsCapabilities
import com.ganguydhrubo.aira.core.model.TtsModel

/**
 * Maps a catalog TTS protocol to the settings protocol family used for capability hints. Vendor protocols
 * deliver WAV/PCM only, the same output family as the device engine.
 */
internal fun TtsProtocol.settingsProtocol(): com.ganguydhrubo.aira.settings.TtsProtocol = when (this) {
    TtsProtocol.OpenAiSpeech -> com.ganguydhrubo.aira.settings.TtsProtocol.OpenAiSpeech
    TtsProtocol.GeminiTts -> com.ganguydhrubo.aira.settings.TtsProtocol.GeminiTts
    else -> com.ganguydhrubo.aira.settings.TtsProtocol.AndroidSystem
}

/** Reads and writes only TTS selection; resolution and protocol work happen when speech is actually used. */
class TtsSelectionController(private val environment: VoiceModelEnvironment) {
    internal val catalog: VoiceCatalogStore get() = environment.catalog
    val migrated: Boolean get() = environment.catalog.state.value.legacyMigrationComplete

    fun current(): VoiceModelRef? = environment.catalog.state.value.selections.tts

    fun select(ref: VoiceModelRef?) {
        environment.catalog.setTtsSelection(ref)
    }

    /**
     * The default choice for a fresh install: when the catalog has not been migrated and there is no read-aloud choice, it lands on the built-in system TTS.
     * A choice produced by migration (cloud included) is never rewritten; the catalog after migration is left to the migration result.
     */
    internal fun ensureDefault() {
        val snapshot = environment.catalog.state.value
        if (!snapshot.legacyMigrationComplete && snapshot.selections.tts == null) {
            environment.catalog.setTtsSelection(SYSTEM_TTS_REF)
        }
    }

    /** Package of the device engine the built-in system TTS uses; empty is the device default. */
    fun systemEngine(): String = systemModel()?.tts?.engine.orEmpty()

    /**
     * Points the built-in system TTS at another device engine (empty = device default). Returns whether the engine
     * changed; a failed catalog write throws and leaves the old engine. Callers reset the picked voice only after this
     * returns true, because voice names belong to one engine.
     */
    fun setSystemEngine(engine: String): Boolean {
        val model = systemModel() ?: throw VoiceModelError.IncompleteConfig("System TTS is not registered")
        val binding = model.tts ?: throw VoiceModelError.Unsupported(VoiceCapability.TTS)
        val next = engine.trim()
        if (binding.engine == next) return false
        environment.catalog.upsertModel(model.copy(tts = binding.copy(engine = next)))
        return true
    }

    private fun systemModel(): VoiceModel? = environment.catalog.state.value.models.firstOrNull {
        it.serviceId == SYSTEM_TTS_REF.serviceId && it.id == SYSTEM_TTS_REF.modelId
    }

    fun requireModel(ref: VoiceModelRef): ResolvedVoiceModel {
        val snapshot = environment.catalog.state.value
        if (snapshot.error != null) throw VoiceModelError.IncompleteConfig("Voice catalog is not readable")
        if (ref.capability != VoiceCapability.TTS) throw VoiceModelError.Unsupported(VoiceCapability.TTS)
        val model = snapshot.models.firstOrNull { it.serviceId == ref.serviceId && it.id == ref.modelId }
            ?: throw VoiceModelError.IncompleteConfig("Selected TTS model is not registered")
        if (model.tts == null) throw VoiceModelError.Unsupported(VoiceCapability.TTS)
        val service = snapshot.services.firstOrNull { it.id == model.serviceId }
            ?: throw VoiceModelError.IncompleteConfig("Selected TTS service is not registered")
        return environment.accountResolver.resolve(service, model)
    }

    /** Builds only this one model [ref] (used for sample listening and testing: the one tried is the one, with no quiet switching to another). */
    fun createTts(context: Context, ref: VoiceModelRef, capabilities: TtsCapabilities): TtsModel {
        val model = requireModel(ref)
        return environment.registry.tts(model).create(context, model, capabilities)
    }

    /**
     * Used for real read-aloud: when [backups] (usually [backupsFor]) is not empty, or the borrowed chat account has several keys, it is wrapped as [FallbackTtsModel]
     * and tried in turn by the fallback chain and key pool; otherwise it is the same as [createTts]. A head that is not configured throws as usual.
     */
    fun createSpeaker(
        context: Context,
        ref: VoiceModelRef,
        capabilities: TtsCapabilities,
        backups: List<VoiceModelRef> = backupsFor(ref),
    ): TtsModel {
        val model = requireModel(ref)
        val chain = listOf(ref) + backups.filter { it != ref }.take(VoiceFallbacks.MAX)
        val create = { resolved: ResolvedVoiceModel -> environment.registry.tts(resolved).create(context, resolved, capabilities) }
        if (chain.size == 1 && !environment.accountResolver.pooled(model)) return create(model)
        return FallbackTtsModel.of(chain, model, ::requireModel, environment.accountResolver, create)
    }

    /** The fallback chain of [ref]: when it is the model chosen for read-aloud it is [VoiceSelections.ttsFallbacks], otherwise (for example a read-aloud model chosen by the AI call itself) there is none. */
    fun backupsFor(ref: VoiceModelRef): List<VoiceModelRef> {
        val selections = environment.catalog.state.value.selections
        return if (selections.tts == ref) selections.ttsFallbacks else emptyList()
    }

    companion object {
        val SYSTEM_TTS_REF = VoiceModelRef("android-system", "system-tts", VoiceCapability.TTS)

        /** Shares the same android-system service as the built-in system recognition, and builds no separate service. */
        val SYSTEM_TTS_SERVICE = SttSelectionController.SYSTEM_STT_SERVICE

        val SYSTEM_TTS_MODEL = VoiceModel(
            serviceId = "android-system",
            id = "system-tts",
            displayName = "Android system speech synthesis",
            tts = TtsBinding(TtsProtocol.AndroidSystem),
        )
    }
}

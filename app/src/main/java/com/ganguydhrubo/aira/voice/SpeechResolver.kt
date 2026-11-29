package com.ganguydhrubo.aira.voice

import com.ganguydhrubo.aira.settings.Provider

/**
 * The capability of the phone's built-in recognition: whether the system says there is one ([available]), whether it recognises on the device (not going online),
 * and whether it responds to us when tried on this phone ([responsive]; if the system says there is one, the request was sent and not a single callback comes back, it is recorded as false).
 */
data class SystemCapability(val available: Boolean, val onDevice: Boolean, val responsive: Boolean = true) {
    /** Really usable for dictation: the system has it and it has not been recorded as not responding. */
    val usable get() = available && responsive
}

/** The recognition engine actually to be used this time; when the chosen thing is gone, [Unavailable] and a reason are given, for the UI to hint. */
sealed interface SpeechEngineSpec {
    data class System(val onDevice: Boolean) : SpeechEngineSpec
    data class Provider(val provider: com.ganguydhrubo.aira.settings.Provider, val model: String, val method: TranscribeMethod) : SpeechEngineSpec
    data class Doubao(val resourceId: String) : SpeechEngineSpec
    data class FunAsr(val url: String, val language: AsrLanguage = AsrLanguage.Auto) : SpeechEngineSpec
    data class Bailian(val model: String, val region: BailianRegion, val workspace: String = "", val language: AsrLanguage = AsrLanguage.Auto) : SpeechEngineSpec
    /** A vendor's own recognition API (upload per utterance). */
    data class Vendor(val model: String) : SpeechEngineSpec
    /** On-device offline recognition, using the installed voice pack [packId]. */
    data class OnDevice(val packId: String) : SpeechEngineSpec
    data class Unavailable(val why: Why) : SpeechEngineSpec
    /**
     * [SystemNoResponse]: the system says the phone's built-in recognition exists, but requests sent to it never get a response (recorded, and cleared when the user chooses it again).
     * [SystemFailed]: the phone's built-in recognition could not start and can be retried; it is not taken to mean the service does not exist or the microphone is in use.
     * [VoicePackMissing]: the chosen on-device voice pack is not installed (for example after restoring from a backup), and after downloading it can be used without choosing again.
     * [OnDeviceUnsupported]: this device cannot run on-device recognition (the processor architecture is not supported), or it is an occasion such as a call where it cannot be used.
     */
    enum class Why {
        Off, NoSystemNoModel, SystemGone, SystemNoResponse, SystemFailed, ProviderGone, DoubaoNotConfigured, BailianNotConfigured,
        VoicePackMissing, OnDeviceUnsupported,
    }
}

/** Matches the user's choice, the phone's capabilities and the existing providers to work out which engine to use this time. A pure function that does not touch the system. */
object SpeechResolver {
    /**
     * [autoPack] is the installed voice pack that "Automatic" can fall back to (see [com.ganguydhrubo.aira.voice.ondevice.OnDeviceAuto]);
     * it is used only when the phone's built-in recognition cannot be used, and other choices do not look at it.
     */
    fun resolve(
        choice: SpeechChoice,
        system: SystemCapability,
        providers: List<Provider>,
        autoPack: String? = null,
    ): SpeechEngineSpec = when (choice) {
        SpeechChoice.Off -> SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.Off)
        is SpeechChoice.Doubao -> if (choice.resourceId in DoubaoProtocol.resources) SpeechEngineSpec.Doubao(choice.resourceId)
            else SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.DoubaoNotConfigured)
        is SpeechChoice.FunAsr -> SpeechEngineSpec.FunAsr(choice.url, choice.language)
        // Whether a key is stored is looked at by VoiceInput when it opens the session (the key does not go into the choice), and here it goes only by the choice
        is SpeechChoice.Bailian -> SpeechEngineSpec.Bailian(choice.model, choice.region, choice.workspace, choice.language)
        // If the built-in recognition can be used, use it (it can show words as you speak); when it cannot, fall back to an installed voice pack; if there is neither, say so as it is and point to settings,
        // and do not quietly switch to a provider model that costs money
        SpeechChoice.Auto -> when {
            system.usable -> SpeechEngineSpec.System(system.onDevice)
            autoPack != null -> SpeechEngineSpec.OnDevice(autoPack)
            system.available -> SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.SystemNoResponse)
            else -> SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.NoSystemNoModel)
        }
        SpeechChoice.System -> when {
            system.usable -> SpeechEngineSpec.System(system.onDevice)
            system.available -> SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.SystemNoResponse)
            else -> SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.SystemGone)
        }
        is SpeechChoice.Provider -> {
            val p = providers.firstOrNull { it.id == choice.providerId }
            when {
                p == null -> SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.ProviderGone)
                else -> SpeechEngineSpec.Provider(p, choice.model, choice.method)
            }
        }
    }
}

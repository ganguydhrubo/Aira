package com.ganguydhrubo.aira.voice

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.settings.Provider

/**
 * The pure logic used by "Speech to text" in Settings > Models: how the selection page groups providers and what is written on the right of the purpose card.
 * It touches neither the UI nor the network, so it can be unit tested directly.
 */
object SpeechOptions {
    /**
     * A group on the selection page: [models] holds only those that look like speech models. Under every group there is also a hand-typed entry (the UI's job):
     * a provider's model list is often incomplete, speech models are especially easy to miss, and it may not offer a list at all.
     */
    data class Group(val provider: Provider, val models: List<String>)

    /** One group for each provider that can transcribe; models are listed as the provider's list gives them, and the purpose is not guessed from the name. */
    fun groups(providers: List<Provider>): List<Group> =
        providers.filter(Transcriber::supports).map { provider ->
            Group(provider, provider.models.orEmpty().map { it.id })
        }

    /** The two lines on the right of the card: [title] is what was chosen, and [sub] is a supplement (may be absent); when [subOk] is true the supplement uses the "available" green. */
    data class Summary(val title: String, val sub: String?, val subOk: Boolean)

    fun summary(choice: SpeechChoice, system: SystemCapability, providers: List<Provider>): Summary {
        val unset = Summary(tr(R.string.settings_not_set), null, false)
        // The system says there is one, but it was tried and did not respond
        val silent = Summary(tr(R.string.speech_system), tr(R.string.speech_system_silent), false)
        return when (choice) {
            SpeechChoice.Off -> Summary(tr(R.string.models_off), null, false)
            is SpeechChoice.Doubao -> Summary(tr(R.string.speech_doubao_model), tr(R.string.speech_doubao_provider), false)
            is SpeechChoice.FunAsr -> Summary(tr(R.string.speech_funasr_model), FunAsrProtocol.hostOf(choice.url), false)
            is SpeechChoice.Bailian -> Summary(
                choice.model,
                tr(R.string.speech_bailian_provider) + " · " + tr(if (choice.region == BailianRegion.Singapore) R.string.speech_bailian_singapore else R.string.speech_bailian_beijing),
                false,
            )
            SpeechChoice.Auto -> when {
                system.usable -> systemSummary(system)
                system.available -> silent
                else -> unset
            }
            SpeechChoice.System -> when {
                // Explicitly chose the phone's built-in recognition and it cannot be used now: say so as it is, and do not quietly switch to another
                system.usable -> systemSummary(system)
                system.available -> silent
                else -> Summary(tr(R.string.speech_system), tr(R.string.speech_system_gone), false)
            }
            is SpeechChoice.Provider -> {
                val p = providers.firstOrNull { it.id == choice.providerId } ?: return unset
                Summary(choice.model, p.name, false)
            }
        }
    }

    /** The wording when a streaming-while-speaking service fails the connection test on the settings page; it does not carry the server's original words. */
    fun probeFailure(e: Throwable): String = when {
        e is ModelError.Auth || e is LiveAsrError && e.auth -> tr(R.string.speech_live_auth)
        e is LiveAsrError -> tr(R.string.speech_live_refused, e.code)
        e is ModelError.RateLimited -> tr(R.string.speech_live_refused, "429")
        else -> tr(R.string.speech_live_unreachable)
    }

    private fun systemSummary(system: SystemCapability) = Summary(
        tr(R.string.speech_system),
        tr(if (system.onDevice) R.string.speech_system_offline else R.string.speech_system_online),
        subOk = system.onDevice,
    )
}

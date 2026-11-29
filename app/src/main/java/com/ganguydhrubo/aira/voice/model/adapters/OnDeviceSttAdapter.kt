package com.ganguydhrubo.aira.voice.model.adapters

import android.content.Context
import com.ganguydhrubo.aira.voice.FailedSession
import com.ganguydhrubo.aira.voice.PcmRecorder
import com.ganguydhrubo.aira.voice.ProviderSpeech
import com.ganguydhrubo.aira.voice.SpeechEngineSpec
import com.ganguydhrubo.aira.voice.SpeechFailure
import com.ganguydhrubo.aira.voice.SpeechSession
import com.ganguydhrubo.aira.voice.Wav
import com.ganguydhrubo.aira.voice.model.ResolvedVoiceModel
import com.ganguydhrubo.aira.voice.model.SttProtocol
import com.ganguydhrubo.aira.voice.model.VoiceCapability
import com.ganguydhrubo.aira.voice.model.VoiceModelError
import com.ganguydhrubo.aira.voice.ondevice.InstalledVoicePack
import com.ganguydhrubo.aira.voice.ondevice.OnDeviceBackends
import com.ganguydhrubo.aira.voice.ondevice.OnDeviceEngines
import com.ganguydhrubo.aira.voice.ondevice.OnDeviceLanguage
import com.ganguydhrubo.aira.voice.ondevice.OnDeviceSttException
import com.ganguydhrubo.aira.voice.ondevice.OnDeviceTimeout
import com.ganguydhrubo.aira.voice.ondevice.VoicePackCatalog
import com.ganguydhrubo.aira.voice.ondevice.VoicePackEntry
import com.ganguydhrubo.aira.voice.ondevice.VoicePackStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Local offline recognition (an installed voice pack). Like whole-recording upload recognition: it records while held and transcribes the whole recording after release, so it can be the head of a fallback chain,
 * and can also follow a cloud model. It recognises only the two interfaces [com.ganguydhrubo.aira.voice.ondevice.OnDeviceSttBackend] /
 * [com.ganguydhrubo.aira.voice.ondevice.OnDeviceSttEngine], and does not know which inference library it is.
 *
 * All failures are turned into [VoiceModelError]: a pack not present is [VoiceModelError.PackMissing], and the rest are [VoiceModelError.OnDeviceFailed],
 * both switch to the next on the chain, and neither is a network error. [budgetMs] can be replaced only for tests, and by default follows the recording length ([OnDeviceTimeout.budgetMs]).
 */
class OnDeviceSttAdapter(
    private val catalog: () -> VoicePackCatalog,
    private val store: VoicePackStore,
    private val engines: OnDeviceEngines,
    private val backends: OnDeviceBackends,
    private val budgetMs: (samples: Int) -> Long = { OnDeviceTimeout.budgetMs(it) },
) : SttAdapter {
    override val protocol = SttProtocol.OnDevice

    override fun spec(model: ResolvedVoiceModel): SpeechEngineSpec {
        val packId = packId(model)
        val entry = entry(packId)
        if (backends.find(entry.backend)?.abiSupported() != true) {
            throw VoiceModelError.Unsupported(VoiceCapability.STT, protocol.name)
        }
        installed(entry)
        return SpeechEngineSpec.OnDevice(packId)
    }

    override fun start(context: Context, model: ResolvedVoiceModel, language: String?, hooks: SttHooks): SpeechSession {
        spec(model)
        // Call sound is fed in from outside; the first version of calls does not use a local voice pack (words come out too slowly)
        if (hooks.recorder != null) return FailedSession(SpeechFailure.Unavailable(SpeechEngineSpec.Why.OnDeviceUnsupported))
        prewarm(model)
        val transcribe = utterance(context, model, languageTag(context, language))
        // The transcription limit is worked out by the utterance itself from the recording length, and does not use the 30 seconds of whole-recording upload (it would be taken as "cannot connect" at the deadline)
        return categorizedSession { ProviderSpeech(PcmRecorder(), transcribe, timeoutMs = Long.MAX_VALUE) }
    }

    /** When pressing to talk, model loading starts in the background at once, in parallel with recording; an error is kept until transcription reports it. */
    override fun prewarm(model: ResolvedVoiceModel) {
        val pack = runCatching { installed(entry(packId(model))) }.getOrNull() ?: return
        engines.prewarm(pack)
    }

    override fun utterance(context: Context, model: ResolvedVoiceModel, language: String?): UtteranceTranscribe {
        val packId = packId(model)
        return { wav ->
            // Looked up fresh each time: one downloaded later can be used directly, and a deleted one reports "needs a download"
            val entry = entry(packId)
            val pack = installed(entry)
            try {
                val pcm = Wav.decode(wav)
                val code = OnDeviceLanguage.pick(language, entry.languages)
                // Waiting for the model to load (it has its own limit) does not count in the recognition budget
                val engine = engines.engine(pack)
                val budget = budgetMs(pcm.size)
                // Native decoding runs separately in OnDeviceEngines, so here it can return at the deadline without waiting for it
                withTimeoutOrNull(budget) { engine.transcribe(pcm, code) }
                    // Recorded as a local failure, not a network timeout: on a slow machine "cannot connect" should not be shown
                    ?: throw VoiceModelError.OnDeviceFailed("On-device recognition took longer than $budget ms")
            } catch (e: OnDeviceSttException) {
                throw mapped(e, entry)
            } catch (e: VoiceModelError) {
                throw e
            } catch (e: CancellationException) {
                // When the caller itself is cancelled it is passed outward as usual; when the caller is still waiting but gets a cancellation (for example the load was cancelled), it counts as this local failure and the next is tried
                currentCoroutineContext().ensureActive()
                throw VoiceModelError.OnDeviceFailed("On-device recognition was cancelled", e)
            } catch (e: Exception) {
                // Unexpected things such as audio that cannot be decoded or an error selecting the language: also count as a local failure and the next can always be tried (otherwise it would be taken as a protocol error and stop here)
                throw VoiceModelError.OnDeviceFailed("On-device recognition failed: ${e.message}", e)
            }
        }
    }

    /**
     * A missing file ([OnDeviceSttException.Kind.Missing]) says "needs a download" only when the pack really is not installed at this moment;
     * if the pack is still installed (the model was released, or a recognition was in progress at a version change) it is a local failure this time, the next is tried, and the user is not made to download again.
     */
    private fun mapped(error: OnDeviceSttException, entry: VoicePackEntry): VoiceModelError =
        if (error.kind == OnDeviceSttException.Kind.Missing && store.installedAny(entry) != null) {
            VoiceModelError.OnDeviceFailed(error.message ?: "On-device model was released", error)
        } else {
            VoiceModelError.from(error, entry.id)
        }

    private fun packId(model: ResolvedVoiceModel): String =
        model.sttBinding(protocol).endpoint.ifBlank { model.model.id }

    private fun entry(packId: String): VoicePackEntry {
        val packs = try {
            catalog()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A manifest shipped with the APK that cannot be read is a packaging problem, counted as local unavailability, and not taken as a network error
            throw VoiceModelError.OnDeviceFailed("Voice pack catalog is unavailable", e)
        }
        return packs.entry(packId) ?: throw VoiceModelError.PackMissing(packId)
    }

    private fun installed(entry: VoicePackEntry): InstalledVoicePack =
        store.installedAny(entry) ?: throw VoiceModelError.PackMissing(entry.id)
}

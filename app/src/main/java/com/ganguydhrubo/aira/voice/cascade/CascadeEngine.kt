package com.ganguydhrubo.aira.voice.cascade

import android.content.Context
import android.util.Log
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.frontdesk.DeskBackground
import com.ganguydhrubo.aira.core.frontdesk.LlmBrain
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.model.TtsCapabilities
import com.ganguydhrubo.aira.core.model.TtsRequest
import com.ganguydhrubo.aira.core.model.usage.ConversationMeter
import com.ganguydhrubo.aira.frontdesk.deskModel
import com.ganguydhrubo.aira.settings.VoiceSettings
import com.ganguydhrubo.aira.voice.Pcm16
import com.ganguydhrubo.aira.voice.model.CallEngine
import com.ganguydhrubo.aira.voice.model.SttSelection
import com.ganguydhrubo.aira.voice.model.SttSelectionController
import com.ganguydhrubo.aira.voice.model.VoiceErrorCategory
import com.ganguydhrubo.aira.voice.model.VoiceModelEnvironment
import com.ganguydhrubo.aira.voice.model.VoiceModelError
import com.ganguydhrubo.aira.voice.model.VoiceModelRef
import com.ganguydhrubo.aira.voice.model.VoiceSelections
import com.ganguydhrubo.aira.voice.model.adapters.SttHooks
import com.ganguydhrubo.aira.voice.ondevice.OnDeviceCatalog

/** Which call is asking: the in-app voice call or an AI phone call (which may have its own models). */
enum class CallUse { InApp, Phone }

/** Why a standard call cannot start; each one has a settings page that fixes it. */
enum class StandardBlocker { NoListenModel, ListenNotConfigured, NoSpeakModel, SpeakNotConfigured, NoThinkModel }

/**
 * Builds standard (listen → think → speak) calls from the voice selections. Device speech recognition cannot hear
 * a call's audio, so listening always uses a service model.
 */
class CascadeEngine(private val context: Context, private val environment: VoiceModelEnvironment = VoiceModelEnvironment.get(context)) {
    private val selections: VoiceSelections get() = environment.catalog.state.value.selections

    fun engine(use: CallUse): CallEngine = when (use) {
        CallUse.InApp -> selections.resolvedEngine
        CallUse.Phone -> selections.resolvedCallEngine
    }

    /**
     * Which model the call dictation uses. The phone's built-in recognition cannot hear the call's sound; the local voice pack is not used in the first version either (words come out too slowly,
     * for example Whisper takes about 4 seconds for 5 seconds of speech), and when only those exist [StandardBlocker.NoListenModel] is the result.
     */
    fun listenRef(use: CallUse): VoiceModelRef? {
        val shared = (selections.stt as? SttSelection.Model)?.ref
            ?.takeIf { it != SttSelectionController.SYSTEM_STT_REF && !OnDeviceCatalog.isOnDevice(it) }
        return when (use) {
            CallUse.InApp -> shared
            CallUse.Phone -> when (val own = selections.callStt) {
                null -> shared
                // The AI call itself chose a voice pack: say plainly that none is usable, and do not quietly switch to the voice input one
                else -> own.takeUnless(OnDeviceCatalog::isOnDevice)
            }
        }
    }

    fun speakRef(use: CallUse): VoiceModelRef? = when (use) {
        CallUse.InApp -> selections.tts
        CallUse.Phone -> selections.callTts ?: selections.tts
    }

    /** The phone's own voice when calls have their own speak model, else the voice chosen for reading aloud. */
    private fun voice(use: CallUse): String? =
        selections.callTtsVoice.takeIf { use == CallUse.Phone && selections.callTts != null && it.isNotBlank() }
            ?: VoiceSettings.get(context).state.value.voice.takeIf { it.isNotBlank() && !(use == CallUse.Phone && selections.callTts != null) }

    /** The same thinking model as the front desk (see [deskModel]). */
    private fun thinkModel(): ChatModel? = deskModel(context)

    /** The first thing missing, or null when a standard call can start. Reads no secrets. */
    fun blocker(use: CallUse): StandardBlocker? {
        val listen = listenRef(use) ?: return StandardBlocker.NoListenModel
        if (!configured(listen)) return StandardBlocker.ListenNotConfigured
        val speak = speakRef(use) ?: return StandardBlocker.NoSpeakModel
        if (!configured(speak)) return StandardBlocker.SpeakNotConfigured
        if (thinkModel() == null) return StandardBlocker.NoThinkModel
        return null
    }

    private fun configured(ref: VoiceModelRef): Boolean = runCatching {
        val snapshot = environment.catalog.state.value
        val service = snapshot.services.firstOrNull { it.id == ref.serviceId } ?: return false
        snapshot.models.any { it.serviceId == ref.serviceId && it.id == ref.modelId } &&
            environment.accountResolver.credentialsConfigured(service)
    }.getOrDefault(false)

    /**
     * Opens a standard call. [instructions] are the call's own rules (phone policy, or the in-app voice rules);
     * [tools] are offered to the thinking model and surface as function calls. Throws [VoiceModelError] when
     * something is missing. [prior] seeds the thinking model's history with the conversation so far (only when the
     * brain has none yet); [background] is fetched before every model call (the front desk's task board and memory).
     */
    fun open(
        use: CallUse,
        instructions: String,
        tools: List<ToolSpec>,
        language: String?,
        prior: List<Turn> = emptyList(),
        background: DeskBackground? = null,
        meter: ConversationMeter? = null,
    ): CascadeVoiceSession {
        blocker(use)?.let { throw VoiceModelError.IncompleteConfig("Standard call is not ready: $it") }
        val listen = listenRef(use)!!
        val speakRef = speakRef(use)!!
        val think = thinkModel() ?: throw VoiceModelError.IncompleteConfig("No chat model")
        // When the one chosen is the read-aloud / voice input one, its fallback chain is carried (see backupsFor); one the AI call chose separately does not carry it
        val tts = environment.tts.createSpeaker(context, speakRef, TtsCapabilities())
        // A local voice pack in the fallback chain is also not used for calls
        val listenBackups = environment.stt.backupsFor(listen).filterNot(OnDeviceCatalog::isOnDevice)
        val voice = voice(use)
        val speed = VoiceSettings.get(context).state.value.speed.takeIf { it > 0f && it != 1f }
        // The spoken-style instruction is placed only once: the front desk's spoken-style prompt already carries it.
        val system = if (instructions.startsWith(LlmBrain.SPOKEN_STYLE)) instructions else LlmBrain.SPOKEN_STYLE + "\n\n" + instructions
        val brain = LlmBrain(think, system, tools, background = background, log = { Log.w(TAG, it) }, recordRequest = use == CallUse.InApp)
        brain.seed(prior)
        val s = selections
        return CascadeVoiceSession(
            brain = brain,
            listen = { feed -> environment.stt.start(context, listen, language, SttHooks(recorder = feed), listenBackups) },
            speak = { text ->
                val response = tts.synthesize(TtsRequest(text, voice = voice, speed = speed, format = "wav"))
                val wav = Pcm16.parseWav(response.bytes)
                    ?: throw VoiceModelError.Protocol(VoiceErrorCategory.UNSUPPORTED, "Speech is not WAV audio")
                CascadeVoiceSession.PcmAudioOut(Pcm16.toBytes(wav.samples), wav.sampleRate)
            },
            silenceMs = s.silenceMs.coerceIn(VoiceSelections.MIN_SILENCE_MS, VoiceSelections.MAX_SILENCE_MS),
            bargeIn = s.bargeIn,
            meter = meter,
        )
    }

    private companion object {
        const val TAG = "AiraCascade"
    }
}

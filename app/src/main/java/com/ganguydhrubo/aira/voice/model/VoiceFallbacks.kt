package com.ganguydhrubo.aira.voice.model

import com.ganguydhrubo.aira.core.agent.FailoverPolicy
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.settings.movedFallbacks
import kotlinx.coroutines.CancellationException

/**
 * How the voice fallback chains ([VoiceSelections.sttFallbacks] / [VoiceSelections.ttsFallbacks]) are changed. Pure functions,
 * and both [VoiceCatalogStore] and the UI calculate by it; the rules are the same as the chat model's fallback chain ([com.ganguydhrubo.aira.settings.setFallback]).
 */
object VoiceFallbacks {
    /** The most fallbacks in one chain. Voice is something waited on while speaking, and a chain that is too long may mean a very long wait in the worst case. */
    const val MAX = 3

    /**
     * Only models that do whole-recording upload recognition are accepted: after release the whole recording is handed out for transcription, and if it fails the same recording can be handed to the next one.
     * Streaming recognition that shows words as you speak (and system recognition) is connected to its service while speaking and cannot be switched midway, so it neither enters the chain nor serves as its head.
     */
    val UTTERANCE_STT_PROTOCOLS: Set<SttProtocol> = setOf(
        SttProtocol.AudioTranscriptions,
        SttProtocol.ChatInputAudio,
        SttProtocol.GeminiInline,
        SttProtocol.ElevenLabsUpload,
        SttProtocol.DeepgramUpload,
        SttProtocol.AzureShortAudio,
        SttProtocol.TencentSentence,
        SttProtocol.XfyunDictation,
        // A local voice pack also transcribes the whole recording after release: it can be a chain head, and can also be the fallback of a cloud model
        SttProtocol.OnDevice,
    )

    /** Whether [model] can enter the [capability] fallback chain (also whether this chain can hang after it). A real-time call has no fallback chain. */
    fun eligible(model: VoiceModel, capability: VoiceCapability): Boolean = when (capability) {
        VoiceCapability.STT -> model.stt?.protocol in UTTERANCE_STT_PROTOCOLS
        VoiceCapability.TTS -> model.tts != null
        VoiceCapability.REALTIME -> false
    }

    /**
     * Changes the [slot]th place: a null [ref] withdraws that place (later ones move forward); one already in the chain is moved to the target place (no duplicate place);
     * a new one replaces whoever is at the target place, or is appended at the end when the chain is not full. Out of range or a full chain returns null.
     */
    fun set(chain: List<VoiceModelRef>, slot: Int, ref: VoiceModelRef?): List<VoiceModelRef>? {
        if (slot < 0 || slot >= MAX) return null
        return when {
            ref == null -> if (slot in chain.indices) chain.toMutableList().apply { removeAt(slot) } else chain
            ref in chain -> {
                val rest = chain.filter { it != ref }
                rest.toMutableList().apply { add(minOf(slot, rest.size), ref) }
            }
            slot in chain.indices -> chain.toMutableList().apply { this[slot] = ref }
            chain.size < MAX -> chain + ref
            else -> null
        }
    }

    /** Moves the [from]th place to the [to]th; the same algorithm as the chat fallback chain. Out of range is null. */
    fun moved(chain: List<VoiceModelRef>, from: Int, to: Int): List<VoiceModelRef>? = movedFallbacks(chain, from, to)

    /**
     * Tidied before saving: de-duplicated, with the chain head [primary] itself, ones of the wrong capability, and ones [usable] says are no longer in the catalog or cannot enter the chain removed, cut to [MAX].
     */
    fun normalized(
        chain: List<VoiceModelRef>,
        primary: VoiceModelRef?,
        capability: VoiceCapability,
        usable: (VoiceModelRef) -> Boolean,
    ): List<VoiceModelRef> = chain
        .asSequence()
        .distinct()
        .filter { it.capability == capability && it != primary && usable(it) }
        .take(MAX)
        .toList()
}

/**
 * Whether to switch to the next one on the chain after a voice step fails: the judgement is only in this one place. The error returned by a provider ([ModelError], possibly wrapped once by the voice layer)
 * is given to the same judgement [FailoverPolicy.canFailover] as the chat model chain (rate limit, 5xx, network, authentication, quota, model missing... switch;
 * content refused, wrong request, reply cannot be parsed: do not switch). Among the voice layer's own classes: timeout, network, rate limit, authentication, this model not configured well
 * (missing credentials, missing address), the engine on the device missing, are all matters of this model / account, so switch; cancellation and a reply that cannot be parsed do not switch.
 */
object VoiceFailover {
    fun canTryNext(error: Throwable): Boolean {
        if (error is CancellationException || error is VoiceModelError.Cancelled) return false
        val modelError = generateSequence(error) { it.cause }.take(8).firstOrNull { it is ModelError }
        if (modelError != null) return FailoverPolicy.canFailover(modelError)
        return when (VoiceModelError.from(error).category) {
            VoiceErrorCategory.TIMEOUT,
            VoiceErrorCategory.NETWORK,
            VoiceErrorCategory.RATE_LIMITED,
            VoiceErrorCategory.AUTH_FAILED,
            VoiceErrorCategory.MISSING_CREDENTIALS,
            VoiceErrorCategory.INCOMPLETE_CONFIG,
            VoiceErrorCategory.SYSTEM_UNAVAILABLE -> true
            VoiceErrorCategory.UNSUPPORTED,
            VoiceErrorCategory.PROTOCOL_ERROR,
            VoiceErrorCategory.CANCELLED -> false
        }
    }

    /**
     * Tries in the order of [candidates]: each first [resolve]s (reads the account; a fallback not configured well is simply skipped, and a chain head not configured well throws as usual), then [attempt]s.
     * After a failure, the next is tried only if [canTryNext] says to switch and [mayContinue] still allows it (for example streaming read-aloud has not handed out sound yet);
     * if none works, the error of the last request really sent is thrown, and a configuration error is thrown only when none was ever sent.
     */
    suspend fun <C, M, T> run(
        candidates: List<C>,
        resolve: (C) -> M,
        mayContinue: () -> Boolean = { true },
        attempt: suspend (model: M, index: Int) -> T,
    ): T {
        require(candidates.isNotEmpty())
        var lastAttemptError: Throwable? = null
        var lastConfigError: Throwable? = null
        for ((index, candidate) in candidates.withIndex()) {
            val model = try {
                resolve(candidate)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (index == 0) throw e
                lastConfigError = e
                continue
            }
            try {
                return attempt(model, index)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastAttemptError = e
                if (!canTryNext(e) || !mayContinue()) throw e
            }
        }
        throw lastAttemptError ?: lastConfigError!!
    }
}

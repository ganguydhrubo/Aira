package com.ganguydhrubo.aira.voice.model

import com.ganguydhrubo.aira.core.model.StreamingTtsModel
import com.ganguydhrubo.aira.core.model.TtsAudioPart
import com.ganguydhrubo.aira.core.model.TtsCapabilities
import com.ganguydhrubo.aira.core.model.TtsModel
import com.ganguydhrubo.aira.core.model.TtsRequest
import com.ganguydhrubo.aira.core.model.TtsResponse
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * The fallback chain and key pool rotation for read-aloud: each synthesis uses the head of the chain first, and on failure [VoiceFailover] decides whether to switch to the next; each model goes through its own account's
 * key pool ([VoiceAccountResolver.withPooledKey]). The fallback uses its own default voice (the voice in the request was chosen for the head of the chain, and other providers mostly do not recognise it),
 * and the speed is used as it is. Streaming read-aloud switches only before any sound has been handed out; once playback has started an error is reported as usual, and one sentence does not switch voice and carry on.
 */
internal class FallbackTtsModel(
    private val chain: List<VoiceModelRef>,
    private val first: ResolvedVoiceModel,
    private val resolve: (VoiceModelRef) -> ResolvedVoiceModel,
    private val accounts: VoiceAccountResolver,
    private val create: (ResolvedVoiceModel) -> TtsModel,
    private val head: TtsModel,
) : TtsModel {
    override val name: String get() = head.name
    override val capabilities: TtsCapabilities get() = head.capabilities

    /** Built models are kept by "which one + which key": a system engine or HTTP client need not be rebuilt for every sentence. */
    private val built = mutableMapOf<Pair<Int, String>, TtsModel>()

    @Synchronized
    private fun modelFor(index: Int, keyed: ResolvedVoiceModel): TtsModel {
        val key = index to keyed.account.credentials.apiKey
        if (index == 0 && keyed.account.credentials.apiKey == first.account.credentials.apiKey) return head
        return built.getOrPut(key) { create(keyed) }
    }

    private fun resolveAt(ref: VoiceModelRef): ResolvedVoiceModel = if (ref == chain.first()) first else resolve(ref)

    private fun TtsRequest.forIndex(index: Int): TtsRequest = if (index == 0) this else copy(voice = null)

    override suspend fun synthesize(request: TtsRequest): TtsResponse =
        VoiceFailover.run(chain, ::resolveAt) { resolved, index ->
            accounts.withPooledKey(resolved) { keyed -> modelFor(index, keyed).synthesize(request.forIndex(index)) }
        }

    /** Only when the chain head can synthesise while playing is it a [StreamingTtsModel]; a fallback that cannot stream is synthesised as a whole and handed out as one complete audio. */
    fun streamAudio(request: TtsRequest): Flow<TtsAudioPart> = flow {
        var started = false
        VoiceFailover.run(chain, ::resolveAt, mayContinue = { !started }) { resolved, index ->
            accounts.withPooledKey(resolved, mayRetry = { !started }) { keyed ->
                val model = modelFor(index, keyed)
                val piece = request.forIndex(index)
                if (model is StreamingTtsModel) {
                    model.streamAudio(piece).collect { part ->
                        // Record first and then hand over: an error that comes out downstream also counts as started, and the model is not switched to start over
                        started = true
                        emit(part)
                    }
                } else {
                    val response = model.synthesize(piece)
                    started = true
                    emit(TtsAudioPart.Complete(response))
                }
            }
        }
    }

    companion object {
        /** When the chain head can stream a streaming shell is given, otherwise an ordinary one. */
        fun of(
            chain: List<VoiceModelRef>,
            first: ResolvedVoiceModel,
            resolve: (VoiceModelRef) -> ResolvedVoiceModel,
            accounts: VoiceAccountResolver,
            create: (ResolvedVoiceModel) -> TtsModel,
        ): TtsModel {
            val head = create(first)
            val model = FallbackTtsModel(chain, first, resolve, accounts, create, head)
            if (head !is StreamingTtsModel) return model
            return object : StreamingTtsModel {
                override val name: String get() = model.name
                override val capabilities: TtsCapabilities get() = model.capabilities
                override suspend fun synthesize(request: TtsRequest): TtsResponse = model.synthesize(request)
                override fun streamAudio(request: TtsRequest): Flow<TtsAudioPart> = model.streamAudio(request)
            }
        }
    }
}

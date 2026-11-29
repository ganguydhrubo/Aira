package com.ganguydhrubo.aira.calls

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject

interface CallRealtimeSession : AutoCloseable {
    val events: Flow<VolcRealtimeEvent>
    val playbackTruncation: CallPlaybackTruncation? get() = null
    val inputSampleRate: Int get() = VolcRealtimeClient.INPUT_SAMPLE_RATE
    val outputSampleRate: Int get() = VolcRealtimeClient.OUTPUT_SAMPLE_RATE
    val inputChunkBytes: Int get() = VolcRealtimeClient.INPUT_CHUNK_BYTES
    fun sendPcm16(bytes: ByteArray, byteCount: Int = bytes.size): Boolean
    fun sendGreeting(text: String): Boolean
    fun setMuted(muted: Boolean): Boolean
    fun sendToolResult(callId: String, result: JsonObject): Boolean = false
    /**
     * A background task has a message: it is said once the current sentence is finished and the user is not speaking, without interrupting; returns false when it cannot be said (the caller takes another route).
     * A message that was accepted always gets one final [ended]: true when it was said in full; false when interrupted by an interjection, or the call dropped before its turn.
     */
    fun sendNotice(text: String, ended: (spoken: Boolean) -> Unit = {}): Boolean = false
    /**
     * A hint handed to the model (not what the other party said, and not read out as it is): the model reads it and carries on in its own words. The queueing and [ended] conventions are the same as [sendNotice].
     * Returns false when the protocol has no text input that lets the model carry on replying, and the caller takes another route.
     */
    fun sendCue(text: String, ended: (spoken: Boolean) -> Unit = {}): Boolean = false

    /** A hint given to the model only as background: added to the context without making it speak for it; returns false when the protocol has no such input. */
    fun sendContext(text: String): Boolean = false

    /** What the user typed, handled as one sentence to answer; returns false when not supported. */
    fun sendUserText(text: String): Boolean = false
    override fun close()
}

interface CallRealtimeProvider {
    /** Local validation only: invalid config must fail before an outgoing carrier call is placed. */
    fun validate(profile: CallVoiceProfile, systemPrompt: String, enablePhoneDtmf: Boolean = false) {}

    suspend fun connect(
        profile: CallVoiceProfile,
        credentials: VolcRealtimeCredentials,
        systemPrompt: String,
        enablePhoneDtmf: Boolean = false,
    ): CallRealtimeSession
}

class ProfileRealtimeProvider : CallRealtimeProvider {
    private fun config(profile: CallVoiceProfile, systemPrompt: String, enablePhoneDtmf: Boolean): VolcRealtimeConfig {
        if (profile.protocol == CallVoiceProtocol.OPENAI_REALTIME) require(profile.endpoint == OpenAiCallProtocol.ENDPOINT)
        return VolcRealtimeConfig(systemPrompt = systemPrompt, speaker = profile.speaker, model = profile.model, enablePhoneDtmf = enablePhoneDtmf, protocol = profile.protocol)
    }

    override fun validate(profile: CallVoiceProfile, systemPrompt: String, enablePhoneDtmf: Boolean) {
        config(profile, systemPrompt, enablePhoneDtmf)
    }

    override suspend fun connect(
        profile: CallVoiceProfile,
        credentials: VolcRealtimeCredentials,
        systemPrompt: String,
        enablePhoneDtmf: Boolean,
    ): CallRealtimeSession {
        return VolcRealtimeClient(endpoint = profile.endpoint).connect(credentials, config(profile, systemPrompt, enablePhoneDtmf))
    }
}

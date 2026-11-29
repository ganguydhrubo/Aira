package com.ganguydhrubo.aira.voice.cascade

import com.ganguydhrubo.aira.calls.CallRealtimeProvider
import com.ganguydhrubo.aira.calls.CallRealtimeSession
import com.ganguydhrubo.aira.calls.CallVoiceProfile
import com.ganguydhrubo.aira.calls.VolcRealtimeCredentials
import com.ganguydhrubo.aira.calls.VolcRealtimeProtocol
import com.ganguydhrubo.aira.core.frontdesk.DeskBackground
import com.ganguydhrubo.aira.core.frontdesk.LlmBrain
import com.ganguydhrubo.aira.core.model.usage.ConversationMeter
import com.ganguydhrubo.aira.voice.model.VoiceModelError
import kotlinx.serialization.json.JsonObject

/**
 * A standard call behind the realtime provider seam. The phone call's prompt becomes the thinking model's
 * instructions, and its keypad and ask-the-owner tools are offered as functions; credentials come from the voice models themselves.
 */
class CascadeCallProvider(
    private val engine: CascadeEngine,
    private val use: CallUse,
    private val language: String? = null,
    /** The trailing note of the call front desk (the state of the task this call belongs to), taken once before each model call; null when there is no owning task. */
    private val background: DeskBackground? = null,
    private val meter: ConversationMeter? = null,
) : CallRealtimeProvider {
    override fun validate(profile: CallVoiceProfile, systemPrompt: String, enablePhoneDtmf: Boolean) {
        engine.blocker(use)?.let { throw VoiceModelError.IncompleteConfig("Standard call is not ready: $it") }
    }

    override suspend fun connect(
        profile: CallVoiceProfile,
        credentials: VolcRealtimeCredentials,
        systemPrompt: String,
        enablePhoneDtmf: Boolean,
    ): CallRealtimeSession {
        // Carrier phone call: dial keys + call front desk (only asking the owner)
        val tools = if (enablePhoneDtmf) VolcRealtimeProtocol.phoneCallTools().map { LlmBrain.toolSpec(it as JsonObject) } else emptyList()
        return engine.open(use, systemPrompt, tools, language, background = background, meter = meter)
    }
}

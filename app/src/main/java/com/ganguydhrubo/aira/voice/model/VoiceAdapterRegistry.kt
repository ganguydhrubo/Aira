package com.ganguydhrubo.aira.voice.model

import com.ganguydhrubo.aira.voice.model.adapters.AndroidSystemSttAdapter
import com.ganguydhrubo.aira.voice.model.adapters.AndroidSystemTtsAdapter
import com.ganguydhrubo.aira.voice.model.adapters.BailianSttAdapter
import com.ganguydhrubo.aira.voice.model.adapters.DoubaoSttAdapter
import com.ganguydhrubo.aira.voice.model.adapters.FunAsrSttAdapter
import com.ganguydhrubo.aira.voice.model.adapters.GeminiTtsAdapter
import com.ganguydhrubo.aira.voice.model.adapters.OpenAiRealtimeAdapter
import com.ganguydhrubo.aira.voice.model.adapters.OpenAiSpeechTtsAdapter
import com.ganguydhrubo.aira.voice.model.adapters.ProviderSttAdapter
import com.ganguydhrubo.aira.voice.model.adapters.RealtimeAdapter
import com.ganguydhrubo.aira.voice.model.adapters.SttAdapter
import com.ganguydhrubo.aira.voice.model.adapters.TtsAdapter
import com.ganguydhrubo.aira.voice.model.adapters.VendorSttAdapter
import com.ganguydhrubo.aira.voice.model.adapters.VendorTtsAdapter
import com.ganguydhrubo.aira.voice.model.adapters.VolcDuplexRealtimeAdapter

class VoiceAdapterRegistry(
    sttAdapters: List<SttAdapter> = defaultSttAdapters(),
    ttsAdapters: List<TtsAdapter> = listOf(
        OpenAiSpeechTtsAdapter(),
        GeminiTtsAdapter(),
        AndroidSystemTtsAdapter(),
    ) + VendorTtsAdapter.PROTOCOLS.map(::VendorTtsAdapter),
    realtimeAdapters: List<RealtimeAdapter> = listOf(
        VolcDuplexRealtimeAdapter(),
        OpenAiRealtimeAdapter(),
    ),
) {
    private val stt = sttAdapters.associateBy { it.protocol }
    private val tts = ttsAdapters.associateBy { it.protocol }
    private val realtime = realtimeAdapters.associateBy { it.protocol }

    fun stt(model: ResolvedVoiceModel): SttAdapter {
        val binding = model.model.stt ?: throw VoiceModelError.Unsupported(VoiceCapability.STT)
        return stt[binding.protocol] ?: throw VoiceModelError.Unsupported(VoiceCapability.STT, binding.protocol.name)
    }

    fun tts(model: ResolvedVoiceModel): TtsAdapter {
        val binding = model.model.tts ?: throw VoiceModelError.Unsupported(VoiceCapability.TTS)
        return tts[binding.protocol] ?: throw VoiceModelError.Unsupported(VoiceCapability.TTS, binding.protocol.name)
    }

    companion object {
        /**
         * Recognition protocols that do not depend on the device. The local voice pack ([com.ganguydhrubo.aira.voice.model.adapters.OnDeviceSttAdapter])
         * needs the app's file directory and the shared models, and is added separately by [VoiceModelEnvironment.get].
         */
        fun defaultSttAdapters(): List<SttAdapter> = listOf(
            AndroidSystemSttAdapter(),
            ProviderSttAdapter(SttProtocol.AudioTranscriptions),
            ProviderSttAdapter(SttProtocol.ChatInputAudio),
            ProviderSttAdapter(SttProtocol.GeminiInline),
            DoubaoSttAdapter(),
            FunAsrSttAdapter(),
            BailianSttAdapter(),
        ) + VendorSttAdapter.PROTOCOLS.map(::VendorSttAdapter)
    }

    fun realtime(model: ResolvedVoiceModel): RealtimeAdapter {
        val binding = model.model.realtime ?: throw VoiceModelError.Unsupported(VoiceCapability.REALTIME)
        return realtime[binding.protocol]
            ?: throw VoiceModelError.Unsupported(VoiceCapability.REALTIME, binding.protocol.name)
    }
}

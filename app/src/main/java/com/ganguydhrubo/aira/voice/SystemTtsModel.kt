package com.ganguydhrubo.aira.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import com.ganguydhrubo.aira.core.model.TtsCapabilities
import com.ganguydhrubo.aira.core.model.TtsModel
import com.ganguydhrubo.aira.core.model.TtsRequest
import com.ganguydhrubo.aira.core.model.TtsResponse
import com.ganguydhrubo.aira.i18n.AppLanguage
import com.ganguydhrubo.aira.voice.model.VoiceErrorCategory
import com.ganguydhrubo.aira.voice.model.VoiceModelError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale

/**
 * A non-streaming voice model that synthesises a complete WAV with the system [TextToSpeech]. Each synthesis creates a new engine, synthesises to a temporary file after initialisation,
 * waits for the completion callback of [SystemTtsEngine.setOnUtteranceProgressListener] before reading out the bytes, and always stops/shuts down on completion, error or cancellation.
 * After [TtsResponse] is handed back it is played by the existing [VoicePlayer], with no separate playback path or background service. Initialisation and synthesis each have an upper limit,
 * and when the engine does not respond or dies midway it fails by timeout. Which engine is used is decided by [engineFactory] (the adapter builds it from [com.ganguydhrubo.aira.voice.model.TtsBinding.engine] in the catalog).
 */
class SystemTtsModel(
    private val context: Context,
    private val engineFactory: (Context) -> SystemTtsEngine,
    private val resolvedLanguage: () -> AppLanguage,
    private val outputDir: () -> File,
    private val maxChars: Int = TtsCapabilities().maxChars,
    private val initTimeoutMs: Long = INIT_TIMEOUT_MS,
    private val synthesisTimeoutMs: Long = SYNTHESIS_TIMEOUT_MS,
) : TtsModel {
    override val name: String = "system-tts"
    override val capabilities: TtsCapabilities = TtsCapabilities(voices = null, maxChars = maxChars, formats = setOf("wav"))

    override suspend fun synthesize(request: TtsRequest): TtsResponse {
        val engine = engineFactory(context)
        return try {
            val ready = CompletableDeferred<Int>()
            engine.init { ready.complete(it) }
            // When the engine does not respond (the process cannot start or was killed) it does not wait forever
            val status = withTimeoutOrNull(initTimeoutMs) { ready.await() }
                ?: throw VoiceModelError.Protocol(
                    VoiceErrorCategory.TIMEOUT, "System text-to-speech engine did not respond",
                )
            if (status != TextToSpeech.SUCCESS) {
                throw VoiceModelError.Protocol(
                    VoiceErrorCategory.SYSTEM_UNAVAILABLE, "System text-to-speech engine is unavailable",
                )
            }

            // The voice the user chose carries its own language, so once applied it is no longer picked by the UI language; when this engine does not have it (the engine was changed, another vendor's voice name left by old settings,
            // the voice data was deleted) the engine's default voice for the UI language is used
            val voiceName = request.voice?.trim().orEmpty()
            val voiceApplied = voiceName.isNotEmpty() && when (engine.setVoice(voiceName)) {
                SystemVoiceResult.Applied -> true
                SystemVoiceResult.NotOffered -> false
                SystemVoiceResult.Failed -> throw VoiceModelError.Protocol(
                    VoiceErrorCategory.SYSTEM_UNAVAILABLE, "System text-to-speech could not use the selected voice",
                )
            }
            if (!voiceApplied) {
                val locale = resolvedLanguage().speechTag?.let(Locale::forLanguageTag) ?: Locale.getDefault()
                when (engine.setLanguage(locale)) {
                    TextToSpeech.LANG_MISSING_DATA -> throw VoiceModelError.Protocol(
                        VoiceErrorCategory.SYSTEM_UNAVAILABLE, "System text-to-speech language data is missing",
                    )
                    TextToSpeech.LANG_NOT_SUPPORTED -> throw VoiceModelError.Protocol(
                        VoiceErrorCategory.SYSTEM_UNAVAILABLE, "System text-to-speech does not support this language",
                    )
                }
            }
            engine.setSpeechRate(request.speed ?: 1f)

            val dir = outputDir()
            dir.mkdirs()
            val file = File(dir, "aira-tts-${System.nanoTime()}.wav")
            val utteranceId = "aira-tts-${System.nanoTime()}"

            try {
                val complete = CompletableDeferred<Unit>()
                engine.setOnUtteranceProgressListener(
                    onDone = { complete.complete(Unit) },
                    onError = {
                        complete.completeExceptionally(
                            VoiceModelError.Protocol(
                                VoiceErrorCategory.SYSTEM_UNAVAILABLE, "System text-to-speech synthesis failed",
                            ),
                        )
                    },
                )
                if (engine.synthesizeToFile(request.text, file, utteranceId) != TextToSpeech.SUCCESS) {
                    throw VoiceModelError.Protocol(
                        VoiceErrorCategory.SYSTEM_UNAVAILABLE, "System text-to-speech synthesis failed",
                    )
                }
                // When the engine dies midway through synthesis the progress callback will not come any more
                withTimeoutOrNull(synthesisTimeoutMs) { complete.await() }
                    ?: throw VoiceModelError.Protocol(
                        VoiceErrorCategory.TIMEOUT, "System text-to-speech engine stopped responding",
                    )

                val bytes = runCatching { file.readBytes() }.getOrDefault(ByteArray(0))
                if (bytes.isEmpty()) {
                    throw VoiceModelError.Protocol(
                        VoiceErrorCategory.PROTOCOL_ERROR, "System text-to-speech produced no audio",
                    )
                }
                TtsResponse(bytes, "audio/wav")
            } finally {
                runCatching { file.delete() }
            }
        } finally {
            runCatching { engine.stop() }
            runCatching { engine.shutdown() }
        }
    }

    companion object {
        const val INIT_TIMEOUT_MS = 10_000L
        const val SYNTHESIS_TIMEOUT_MS = 60_000L
    }
}

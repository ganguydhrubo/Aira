package com.ganguydhrubo.aira.voice

import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.voice.model.VoiceModelError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The recorder's minimal interface: [PcmRecorder] implements it, and tests substitute a fake. */
interface Recorder {
    val level: StateFlow<Float>
    fun start(): Boolean
    fun stop(): ShortArray
    fun cancel()
}

/**
 * The provider route: while held it records and sends only [SpeechEvent.Level]; after release it sends [SpeechEvent.Converting],
 * hands the whole recording to [transcribe] (WAV in, text out, throwing [ModelError] on failure), and gives Final or Failed(Provider).
 * Recording starts at construction; a recording shorter than [MIN_MS] counts as not understood and the provider is not called.
 * Transcription waits at most [timeoutMs] (default [TRANSCRIBE_TIMEOUT_MS]); on timeout it counts as the network being down and gives Failed(Network), so the UI does not spin forever.
 */
class ProviderSpeech(
    private val recorder: Recorder,
    private val transcribe: suspend (wav: ByteArray) -> String,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val timeoutMs: Long = TRANSCRIBE_TIMEOUT_MS,
) : SpeechSession {
    private val out = SessionEvents()
    override val events: Flow<SpeechEvent> = out.flow
    override val live = false

    private var levels: Job? = null
    private var work: Job? = null
    private var released = false

    init {
        if (!recorder.start()) {
            out.finish(SpeechEvent.Failed(SpeechFailure.MicUnavailable))
        } else {
            levels = scope.launch { recorder.level.collect { out.send(SpeechEvent.Level(it)) } }
        }
    }

    @Synchronized
    override fun release() {
        if (released || out.finished || out.cancelled) return
        released = true
        levels?.cancel()
        // stop waits for the read loop to exit (a brief block), so it is put on a background thread to avoid stalling the main thread
        work = scope.launch {
            val pcm = recorder.stop()
            if (pcm.size < Wav.RATE * MIN_MS / 1000) {
                out.finish(SpeechEvent.Final(""))
                return@launch
            }
            out.send(SpeechEvent.Converting)
            val wav = Wav.encode(pcm)
            // The connection never replies (the client has only a very long read timeout and no overall timeout): at the deadline it stops waiting.
            // An error inside the timeout block is caught here and handed out as it is (it does not cross a coroutine boundary, so it is not replaced by a copy)
            val result = withTimeoutOrNull(timeoutMs) {
                try {
                    SpeechEvent.Final(transcribe(wav))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ModelError) {
                    SpeechEvent.Failed(SpeechFailure.Provider(e))
                } catch (e: VoiceModelError) {
                    // The speech layer's own classification (local voice pack not installed, local recognition failed...) is handed to the UI as it is, and is not wrapped as "reply could not be parsed"
                    SpeechEvent.Failed(SpeechFailure.Provider(e))
                } catch (e: Exception) {
                    SpeechEvent.Failed(SpeechFailure.Provider(ModelError.BadResponse(e.message.orEmpty(), e)))
                }
            } ?: SpeechEvent.Failed(SpeechFailure.Network)
            out.finish(result)
        }
    }

    @Synchronized
    override fun cancel() {
        if (!out.cancel()) return
        levels?.cancel()
        work?.cancel()
        recorder.cancel()
    }

    companion object {
        /** A recording shorter than this is mostly an accidental touch, and is treated as not understood directly. */
        const val MIN_MS = 500

        /** The upper limit for waiting for the provider's transcription after release; a recording of at most 60 seconds is normally converted within a few seconds. */
        const val TRANSCRIBE_TIMEOUT_MS = 30_000L
    }
}

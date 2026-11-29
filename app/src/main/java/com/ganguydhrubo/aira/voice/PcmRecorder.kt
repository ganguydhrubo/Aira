package com.ganguydhrubo.aira.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.IOException
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel

/**
 * Records 16k mono 16-bit PCM. After start, about every [chunkMs] milliseconds [level] is updated (0..1, normalised by each block's RMS),
 * and each block reads [android.media.AudioRecordingConfiguration.isClientSilenced] once to update [silenced] (true when the system mutes the microphone, for example when another component has it);
 * stop returns all the PCM so far; recording stops automatically when [maxMs] is full, and a later stop still returns what was recorded.
 * The recording permission is checked by the caller first, and here, if the microphone cannot be obtained, false is returned. stop blocks briefly (waiting for the read loop to exit), so do not call it on the main thread.
 */
class PcmRecorder(
    private val maxMs: Int = 60_000,
    private val streaming: Boolean = false,
    /** When streaming, no whole recording is kept and recording can go on as long as you like (no [maxMs] buffer reserved, and no automatic stop at the limit); [stop] returns empty. Used for sessions with no cap. */
    private val unbounded: Boolean = false,
    internal val inputSource: Int = MediaRecorder.AudioSource.MIC,
    chunkMs: Int = 50,
) : StreamingRecorder {
    internal val chunkSamples: Int = Wav.RATE * chunkMs / 1000
    // At most five seconds while a connection is opening. Never silently drop a sample.
    private val audio = Channel<ShortArray>(100)
    override val chunks: ReceiveChannel<ShortArray> = audio
    private val _level = MutableStateFlow(0f)
    override val level: StateFlow<Float> = _level
    private val _silenced = MutableStateFlow(false)
    val silenced: StateFlow<Boolean> = _silenced

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var record: AudioRecord? = null
    private var job: Job? = null
    private var pcm = ShortArray(0)
    private var size = 0

    @SuppressLint("MissingPermission") // The permission is checked by the caller before start
    override fun start(): Boolean {
        synchronized(lock) {
            if (record != null) return false
            val minBuf = AudioRecord.getMinBufferSize(Wav.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) return false
            val chunk = chunkSamples
            val rec = try {
                AudioRecord(
                    inputSource, Wav.RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, chunk * 2 * 4),
                )
            } catch (_: SecurityException) {
                return false
            } catch (_: IllegalArgumentException) {
                return false
            }
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                return false
            }
            try {
                rec.startRecording()
            } catch (_: IllegalStateException) {
                rec.release()
                return false
            }
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                rec.release()
                return false
            }
            pcm = ShortArray(if (unbounded && streaming) 0 else Wav.RATE * maxMs / 1000)
            size = 0
            _level.value = 0f
            record = rec
            job = scope.launch { readLoop(rec, chunk) }
            return true
        }
    }

    private fun readLoop(rec: AudioRecord, chunk: Int) {
        val buf = ShortArray(chunk)
        while (scope.isActive) {
            val n = rec.read(buf, 0, chunk)
            if (n <= 0) {
                synchronized(lock) {
                    if (streaming && record === rec) audio.close(IOException("Audio capture failed"))
                }
                break // Read failed or already stopped
            }
            var sum = 0.0
            for (i in 0 until n) sum += buf[i].toDouble() * buf[i]
            val lvl = (sqrt(sum / n) / 8000.0).coerceIn(0.0, 1.0).toFloat()
            val full = synchronized(lock) {
                if (record !== rec) return // Already stopped / cancelled
                // Write only inside the lock and after confirming it has not been stopped, so a cancel that just zeroed it is not overwritten by this block's volume
                _level.value = lvl
                // From API 29; when the configuration occasionally cannot be obtained, the last value is kept
                rec.activeRecordingConfiguration?.let { _silenced.value = it.isClientSilenced }
                val take = if (unbounded && streaming) n else minOf(n, pcm.size - size)
                if (!(unbounded && streaming)) {
                    System.arraycopy(buf, 0, pcm, size, take)
                    size += take
                }
                if (streaming && audio.trySend(buf.copyOf(take)).isFailure) {
                    audio.close(IOException("Audio stream buffer exceeded"))
                    return@synchronized true
                }
                !(unbounded && streaming) && size >= pcm.size
            }
            if (full) break
        }
        // Stop automatically when full: release the microphone, and keep what was recorded for a later stop to take
        synchronized(lock) {
            if (record === rec) {
                release(rec)
                record = null
                _level.value = 0f // No longer recording, so the waveform does not stay at the last block's volume
            }
        }
        if (streaming) audio.close()
    }

    /** Stops and returns all the PCM recorded so far; also safe when not recording (including already stopped automatically). */
    override fun stop(): ShortArray {
        val (rec, j) = synchronized(lock) {
            val r = record
            record = null
            if (r != null) release(r)
            r to job.also { job = null }
        }
        // Wait for the read loop to exit, so the PCM obtained afterwards no longer changes
        if (rec != null) runBlocking { j?.join() }
        if (streaming) audio.close()
        return synchronized(lock) {
            val out = pcm.copyOf(size)
            pcm = ShortArray(0)
            size = 0
            _level.value = 0f
            out
        }
    }

    /** Abandons this recording and drops what was recorded; can be called repeatedly. */
    override fun cancel() {
        synchronized(lock) {
            record?.let { release(it) }
            record = null
            job?.cancel()
            job = null
            pcm = ShortArray(0)
            size = 0
            _level.value = 0f
            audio.cancel()
        }
    }

    private fun release(rec: AudioRecord) {
        try { rec.stop() } catch (_: IllegalStateException) {}
        rec.release()
    }
}

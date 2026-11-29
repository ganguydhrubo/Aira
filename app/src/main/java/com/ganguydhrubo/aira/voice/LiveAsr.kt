package com.ganguydhrubo.aira.voice

import com.ganguydhrubo.aira.core.model.ModelError
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/**
 * Streaming recognition with text control frames + binary PCM audio (self-hosted Fun-ASR, Bailian real-time recognition).
 * Each provider differs only in [LiveAsrProtocol]: what to send at the opening, what to send at the end, and how to read the server's messages; connecting, uploading and waiting for the final result are all here.
 */
internal interface LiveAsrProtocol {
    /** The text messages sent first after connecting; after sending, wait for [LiveAsrUpdate.Started] before starting to send audio. */
    fun opening(): List<String>

    /** The text message sent after recording ends and the last audio packet is sent; after it, wait for [LiveAsrUpdate.Ended]. */
    fun closing(): List<String>

    /** The minimum milliseconds between two audio packets; 0 means send as much as arrives (audio gathered before connecting catches up as fast as possible). */
    val packetGapMs: Long get() = 0

    /** Reads one server message (a binary message is read as UTF-8 text). Throws [LiveAsrError] when the server reports an error. */
    fun read(message: String): LiveAsrUpdate
}

internal sealed interface LiveAsrUpdate {
    /** The server is ready to receive audio. */
    data object Started : LiveAsrUpdate

    /** The full text up to now: [stable] is the settled sentences, and [tail] is the sentence still changing. Each one is a whole replacement, not an increment. */
    data class Text(val stable: String, val tail: String) : LiveAsrUpdate

    /** This recognition ended; when [text] is null the full text of the last [Text] is used. */
    data class Ended(val text: String? = null) : LiveAsrUpdate

    /** Heartbeat, acknowledgement and the like, not changing the text. */
    data object None : LiveAsrUpdate
}

/** An error the server reported: carries only the error code, not the server's original words (which may echo credentials or what was said). [auth] is authentication, quota and the like, and the UI points to settings. */
internal class LiveAsrError(val code: String, val auth: Boolean = false) : IOException("ASR error $code")

internal interface LiveAsrSocket {
    /** The server's messages; closed when the connection drops (with the reason when it dropped abnormally). */
    val incoming: ReceiveChannel<String>
    fun sendText(text: String)
    fun sendAudio(pcm: ByteArray)
    fun close()
}

/** A standalone OkHttp WebSocket: it does not follow redirects (credentials are sent only to the address filled in), and the read has no timeout (there may be no result for a long time while speaking). */
internal class LiveAsrTransport(private val client: OkHttpClient = http) {
    suspend fun connect(url: String, headers: Map<String, String> = emptyMap()): LiveAsrSocket {
        val ready = CompletableDeferred<Unit>()
        val messages = Channel<String>(64)
        val request = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { ready.complete(Unit) }
            override fun onMessage(webSocket: WebSocket, text: String) { offer(webSocket, text) }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) { offer(webSocket, bytes.utf8()) }
            private fun offer(webSocket: WebSocket, text: String) {
                if (text.length > MAX_MESSAGE || messages.trySend(text).isFailure) {
                    messages.close(IOException("ASR response buffer exceeded")); webSocket.cancel()
                }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                messages.close(); webSocket.close(code, null)
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { messages.close() }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val error = when (response?.code) {
                    401, 403 -> ModelError.Auth()
                    429 -> ModelError.RateLimited(null)
                    else -> ModelError.Network()
                }
                response?.close()
                ready.completeExceptionally(error)
                messages.close(error)
            }
        })
        try { ready.await() } catch (e: Throwable) { socket.cancel(); messages.cancel(); throw e }
        return object : LiveAsrSocket {
            override val incoming = messages
            override fun sendText(text: String) { if (!socket.send(text)) throw IOException("ASR send failed") }
            override fun sendAudio(pcm: ByteArray) {
                if (socket.queueSize() > MAX_QUEUE || !socket.send(pcm.toByteString())) throw IOException("ASR send failed")
            }
            override fun close() { socket.cancel(); messages.cancel() }
        }
    }

    companion object {
        private const val MAX_MESSAGE = 1024 * 1024
        private const val MAX_QUEUE = 256 * 1024L
        private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).build()
    }
}

/**
 * Tells the service which language is being spoken while live transcription runs; [Auto] sends nothing and lets the service decide.
 * What is stored is [code] (also the language code Bailian uses for `language_hints`); entries may only be appended.
 * The self-hosted Fun-ASR service is told the language by its English name, which is [funAsrName].
 * Whether a service can recognise a language depends on the model it runs.
 */
enum class AsrLanguage(val code: String, val funAsrName: String) {
    Auto("", ""),
    English("en", "English"),
    Japanese("ja", "Japanese"),
    Korean("ko", "Korean"),
    ;

    companion object {
        /** Anything unreadable or unknown becomes [Auto], so one bad value never invalidates the whole choice. */
        fun of(code: String?): AsrLanguage = entries.firstOrNull { it.code == code } ?: Auto
    }
}

/**
 * Joins text: when both sides are Latin letters or digits a space is added in between, and also after Latin sentence
 * punctuation (". ", "? "...) before a Latin word; CJK text is joined directly.
 */
internal fun joinAsr(parts: List<String>): String = parts.filter(String::isNotEmpty).fold("") { acc, s ->
    val nextLatin = s.first().isLetterOrDigit() && s.first().code < 128
    val prevLatin = acc.isNotEmpty() && acc.last().isLetterOrDigit() && acc.last().code < 128
    val prevStop = acc.isNotEmpty() && acc.last() in ".!?,;:"
    if (nextLatin && (prevLatin || prevStop)) "$acc $s" else acc + s
}

/** Little-endian PCM16. */
internal fun pcmBytes(pcm: ShortArray, size: Int = pcm.size): ByteArray {
    val data = ByteBuffer.allocate(size * 2).order(ByteOrder.LITTLE_ENDIAN)
    for (i in 0 until size) data.putShort(pcm[i])
    return data.array()
}

/**
 * One hold-to-talk: recording and uploading and receiving results go on at the same time; after release the remaining audio and the closing message are sent, and Final is given only after the server says it ended.
 * A disconnect or timeout counts as failure, and an unfinished intermediate result is not handed out as the final text (handed-out words would be sent on to the model).
 * Held for as long as you like ([unlimited]): only connecting, waiting for the start and waiting for the final result each have a time limit, and the whole session has no cap.
 */
internal class LiveSpeech(
    private val recorder: StreamingRecorder,
    private val protocol: LiveAsrProtocol,
    private val connect: suspend () -> LiveAsrSocket,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val connectTimeoutMs: Long = 10_000,
    private val finalTimeoutMs: Long = 10_000,
    private val packetSamples: Int = PACKET_SAMPLES,
) : SpeechSession {
    private val out = SessionEvents()
    override val events: Flow<SpeechEvent> = out.flow
    override val live = true
    // Uploaded as it is spoken, with no whole recording gathered: held for as long as you like
    override val unlimited = true
    private var work: Job? = null
    private var levels: Job? = null
    private var stopping: Job? = null
    private var released = false

    init {
        if (!recorder.start()) out.finish(SpeechEvent.Failed(SpeechFailure.MicUnavailable))
        else {
            levels = scope.launch { recorder.level.collect { out.send(SpeechEvent.Level(it)) } }
            work = scope.launch { runSession() }
        }
    }

    private suspend fun runSession() {
        var socket: LiveAsrSocket? = null
        try {
            run {
                val connection = withTimeout(connectTimeoutMs) { connect() }
                socket = connection
                protocol.opening().forEach(connection::sendText)
                var text = LiveAsrUpdate.Text("", "")
                // No audio is sent before the server confirms; recording during this time stays in the recorder's queue
                withTimeout(connectTimeoutMs) {
                    while (true) {
                        when (val u = protocol.read(connection.incoming.receive())) {
                            LiveAsrUpdate.Started -> break
                            is LiveAsrUpdate.Text -> text = u
                            is LiveAsrUpdate.Ended -> throw IOException("ASR ended before start")
                            LiveAsrUpdate.None -> Unit
                        }
                    }
                }
                coroutineScope {
                    val result = async {
                        for (message in connection.incoming) {
                            when (val u = protocol.read(message)) {
                                is LiveAsrUpdate.Text -> if (u != text) {
                                    text = u
                                    if (u.stable.isNotEmpty() || u.tail.isNotEmpty()) out.send(SpeechEvent.Partial(u.stable, u.tail))
                                }
                                is LiveAsrUpdate.Ended -> return@async (u.text ?: joinAsr(listOf(text.stable, text.tail))).trim()
                                LiveAsrUpdate.Started, LiveAsrUpdate.None -> Unit
                            }
                        }
                        throw IOException("ASR closed before final result")
                    }
                    val audioEnded = CompletableDeferred<Unit>()
                    val sender = launch {
                        val buffer = ShortArray(packetSamples)
                        var size = 0
                        var next = 0L
                        suspend fun send(count: Int) {
                            val wait = next - System.nanoTime()
                            if (wait > 0) delay((wait + 999_999) / 1_000_000)
                            connection.sendAudio(pcmBytes(buffer, count))
                            next = System.nanoTime() + protocol.packetGapMs * 1_000_000
                        }
                        for (chunk in recorder.chunks) {
                            var offset = 0
                            while (offset < chunk.size) {
                                val count = minOf(buffer.size - size, chunk.size - offset)
                                chunk.copyInto(buffer, size, offset, offset + count)
                                size += count; offset += count
                                if (size == buffer.size) { send(size); size = 0 }
                            }
                        }
                        if (size > 0) send(size)
                        protocol.closing().forEach(connection::sendText)
                        audioEnded.complete(Unit)
                    }
                    try {
                        val finalText = select<String> {
                            result.onAwait { it }
                            audioEnded.onAwait { withTimeout(finalTimeoutMs) { result.await() } }
                        }
                        out.finish(SpeechEvent.Final(finalText))
                    } finally { sender.cancelAndJoin() }
                }
            }
        } catch (e: TimeoutCancellationException) {
            out.finish(SpeechEvent.Failed(SpeechFailure.Network))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: LiveAsrError) {
            out.finish(SpeechEvent.Failed(SpeechFailure.Provider(if (e.auth) ModelError.Auth() else ModelError.BadResponse("ASR error ${e.code}"))))
        } catch (e: ModelError) {
            out.finish(SpeechEvent.Failed(SpeechFailure.Provider(e)))
        } catch (e: IOException) {
            out.finish(SpeechEvent.Failed(SpeechFailure.Network))
        } catch (_: Exception) {
            out.finish(SpeechEvent.Failed(SpeechFailure.Provider(ModelError.BadResponse("Invalid ASR response"))))
        } finally {
            socket?.close()
            levels?.cancel()
            recorder.cancel()
        }
    }

    @Synchronized override fun release() {
        if (released || out.finished || out.cancelled) return
        released = true
        out.send(SpeechEvent.Converting)
        levels?.cancel()
        stopping = scope.launch { recorder.stop() }
    }

    @Synchronized override fun cancel() {
        if (!out.cancel()) return
        work?.cancel(); levels?.cancel(); stopping?.cancel()
        recorder.cancel()
    }

    companion object {
        /** 100 ms per packet (16 kHz mono). */
        const val PACKET_SAMPLES = 1600
    }
}

/**
 * Speak nothing and run only the opening: if it connects and the server replies "started" (the address, authentication and model are all recognised) it counts as working, then the closing message is sent and it disconnects.
 * Used before saving on the settings page, sending no audio and producing no recognition duration; it does not wait for the server's closing reply to an empty recognition (how each provider ends a recognition with no audio is not certain).
 * On failure it throws [LiveAsrError], [ModelError] or IOException.
 */
internal suspend fun probeLiveAsr(protocol: LiveAsrProtocol, connect: suspend () -> LiveAsrSocket, timeoutMs: Long = 8_000) {
    withTimeout(timeoutMs) {
        val socket = connect()
        try {
            protocol.opening().forEach(socket::sendText)
            for (message in socket.incoming) {
                when (protocol.read(message)) {
                    LiveAsrUpdate.Started -> {
                        runCatching { protocol.closing().forEach(socket::sendText) }
                        return@withTimeout
                    }
                    is LiveAsrUpdate.Ended -> throw IOException("ASR ended before start")
                    else -> Unit
                }
            }
            throw IOException("ASR closed during probe")
        } finally { socket.close() }
    }
}

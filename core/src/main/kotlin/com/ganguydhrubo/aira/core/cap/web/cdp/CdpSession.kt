package com.ganguydhrubo.aira.core.cap.web.cdp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Protocol event. A non-empty [sessionId] means it comes from a child session of flattened attach (`Target.setAutoAttach` with `flatten=true`). */
data class CdpEvent(val method: String, val params: JsonObject, val sessionId: String? = null)

/** The peer replied to a call with an error object. */
class CdpException(val code: Int, val errorMessage: String, val method: String, val data: String? = null) :
    RuntimeException("$method failed ($code): $errorMessage" + (data?.let { " — $it" } ?: ""))

class CdpTimeoutException(val method: String, val timeoutMs: Long) : IOException("$method timed out after ${timeoutMs}ms")

/** The connection has dropped or closed; calls not yet answered when it drops fail with it. */
class CdpConnectionClosedException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * A JSON-RPC session on one DevTools WebSocket. One reader coroutine receives packets: responses are handed back by id and the rest are emitted as events;
 * sending is on the IO thread, with frame writes serialised. One connection can carry several flattened child sessions, told apart by sessionId.
 *
 * The event flow does not replay, and with no subscriber events are dropped at once; [eventBuffer] entries are buffered, and when a subscriber cannot keep up the oldest are dropped,
 * and the reader coroutine is never blocked by events (otherwise responses would be stuck too). A subscriber that needs the complete event sequence must consume promptly,
 * and start subscribing before sending the command that triggers the event.
 */
class CdpSession(
    private val ws: WebSocketConnection,
    eventBuffer: Int = DEFAULT_EVENT_BUFFER,
) : Closeable {
    private class Pending(val method: String, val result: CompletableDeferred<JsonObject>)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = ConcurrentHashMap<Int, Pending>()
    private val nextId = AtomicInteger(1)
    @Volatile private var closeError: CdpConnectionClosedException? = null

    private val _events = MutableSharedFlow<CdpEvent>(extraBufferCapacity = eventBuffer, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<CdpEvent> = _events.asSharedFlow()

    /**
     * The ratio of Input domain (mouse, drag and drop) coordinates to CSS pixels: the coordinates sent = CSS pixels x it.
     * Normally 1; when viewport emulation scales (a desktop-width page shrunk into a phone view) Input interprets by the pre-scale view coordinates, and the side that sets the emulation changes it.
     */
    @Volatile var inputScale: Double = 1.0

    /** Where the last mouse event landed (CSS pixels); null if none was sent. The next move goes from here along a path. */
    @Volatile var pointer: Pair<Double, Double>? = null

    private val _closed = MutableStateFlow(false)
    val closed: StateFlow<Boolean> = _closed.asStateFlow()

    private val reader = scope.launch { readLoop() }

    suspend fun send(
        method: String,
        params: JsonObject = EMPTY,
        sessionId: String? = null,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): JsonObject {
        closeError?.let { throw CdpConnectionClosedException(it.message ?: "closed", it.cause) }
        val id = nextId.getAndIncrement()
        val p = Pending(method, CompletableDeferred())
        pending[id] = p
        // The reader coroutine sets closeError first and then clears pending: checking once more after putting in here means nothing is missed
        closeError?.let {
            pending.remove(id)
            throw CdpConnectionClosedException(it.message ?: "closed", it.cause)
        }
        val msg = buildJsonObject {
            put("id", JsonPrimitive(id))
            put("method", JsonPrimitive(method))
            put("params", params)
            if (sessionId != null) put("sessionId", JsonPrimitive(sessionId))
        }.toString()
        try {
            // Writes have a limit too: when the peer does not read and the buffer is full, the connection is dropped at the limit, so the caller is not stuck on a write forever
            withStreamDeadline(timeoutMs, method, open = { Closeable { ws.abort() } }, closeOnCancel = false) { ws.sendText(msg) }
        } catch (e: IOException) {
            pending.remove(id)
            ws.abort()
            throw CdpConnectionClosedException("CDP connection lost while sending $method", e)
        }
        try {
            return withTimeoutOrNull(timeoutMs) { p.result.await() } ?: throw CdpTimeoutException(method, timeoutMs)
        } finally {
            pending.remove(id)
        }
    }

    /** Sends a close frame and disconnects; calls not yet finished fail at once. */
    override fun close() {
        if (closeError != null) return
        shutdown(CdpConnectionClosedException("CDP session closed"))
        runCatching { ws.sendClose() }
        // Give the peer a little time to return the close frame, then hard disconnect
        scope.launch {
            withTimeoutOrNull(CLOSE_GRACE_MS) { reader.join() }
            ws.abort()
            scope.cancel()
        }
    }

    private fun readLoop() {
        var cause: Throwable? = null
        try {
            while (true) {
                val text = ws.receive() ?: break
                val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: continue
                val id = (obj["id"] as? JsonPrimitive)?.intOrNull
                if (id != null) {
                    val p = pending[id] ?: continue
                    val error = obj["error"] as? JsonObject
                    if (error != null) {
                        p.result.completeExceptionally(
                            CdpException(
                                code = error["code"]?.jsonPrimitive?.intOrNull ?: 0,
                                errorMessage = error["message"]?.jsonPrimitive?.contentOrNull ?: "",
                                method = p.method,
                                data = error["data"]?.let { (it as? JsonPrimitive)?.contentOrNull ?: it.toString() },
                            ),
                        )
                    } else {
                        p.result.complete(obj["result"] as? JsonObject ?: EMPTY)
                    }
                    continue
                }
                val method = (obj["method"] as? JsonPrimitive)?.contentOrNull ?: continue
                _events.tryEmit(
                    CdpEvent(method, obj["params"] as? JsonObject ?: EMPTY, (obj["sessionId"] as? JsonPrimitive)?.contentOrNull),
                )
            }
        } catch (t: Throwable) {
            cause = t
        }
        val reason = when {
            closeError != null -> null
            ws.closeCode != null -> "CDP connection closed by peer (${ws.closeCode}${ws.closeReason.takeIf { it.isNotEmpty() }?.let { " $it" } ?: ""})"
            else -> "CDP connection lost: ${cause?.message ?: "end of stream"}"
        }
        if (reason != null) shutdown(CdpConnectionClosedException(reason, cause))
        ws.abort()
    }

    private fun shutdown(error: CdpConnectionClosedException) {
        synchronized(this) {
            if (closeError != null) return
            closeError = error
            // First let callers see it is closed, then wake the calls in flight; the caller can recover by the closed state right after catching the exception.
            _closed.value = true
        }
        for (id in pending.keys.toList()) {
            pending.remove(id)?.result?.completeExceptionally(
                CdpConnectionClosedException(error.message ?: "closed", error.cause),
            )
        }
        _closed.value = true
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 30_000L
        const val DEFAULT_EVENT_BUFFER = 1024
        private const val CLOSE_GRACE_MS = 1_000L
        private val EMPTY = JsonObject(emptyMap())
        private val json = Json { ignoreUnknownKeys = true }

        /** Opens the transport, does the WebSocket handshake, returns the session. [path] comes from the target's webSocketDebuggerUrl. Throws [CdpTimeoutException] on timeout. */
        suspend fun connect(
            transport: CdpTransport,
            endpoint: String,
            path: String,
            host: String = CdpDiscovery.DEFAULT_HOST,
            maxMessageBytes: Int = WebSocketConnection.DEFAULT_MAX_MESSAGE_BYTES,
            eventBuffer: Int = DEFAULT_EVENT_BUFFER,
            handshakeTimeoutMs: Long = CdpDiscovery.DEFAULT_TIMEOUT_MS,
        ): CdpSession {
            // The handshake takes at most [handshakeTimeoutMs]: at the limit the stream is closed, and a stuck handshake fails with it
            val ws = withStreamDeadline(handshakeTimeoutMs, "WebSocket handshake $path", open = { transport.open(endpoint) }) { s ->
                WebSocketConnection.connect(s, path, host, maxMessageBytes)
            }
            return CdpSession(ws, eventBuffer)
        }
    }
}

package com.ganguydhrubo.aira.cap.sandbox

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import java.io.Closeable
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import java.util.Collections
import kotlin.concurrent.thread

private const val NAME_CHARS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
private const val MAX_CONNECTIONS = 4
/** A client that connects and says nothing, or stops halfway through, is disconnected after 30 seconds. */
private const val CLIENT_TIMEOUT_MS = 30_000
private const val WAKE_DEADLINE_MS = 1_000L
private const val WAKE_RETRY_MS = 50L
private const val TAG = "SandboxBridge"

/**
 * The bridge that sandbox commands call back to Aira with: each run opens a Unix socket in the abstract namespace (with a random name) and a one-time token, handed to the command through environment variables,
 * and it closes when the command ends (timeout, killed, cancelled included). The network cut-off filter only blocks AF_INET/AF_INET6, so the bridge still works when offline.
 * Only connections with the same identity (uid) as Aira are accepted; for the protocol see [BridgeProtocol].
 */
class SandboxBridge(
    private val onProgress: (String) -> Unit,
    private val onShare: suspend (sandboxPath: String, name: String?) -> String,
    private val info: () -> JsonObject = { JsonObject(emptyMap()) },
    private val onPhone: (suspend (String, JsonObject) -> JsonObject)? = null,
) {
    fun open(): Session {
        val rnd = SecureRandom()
        val name = "aira-bridge-" + String(CharArray(16) { NAME_CHARS[rnd.nextInt(NAME_CHARS.length)] })
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(rnd::nextBytes))
        return Session(name, token, LocalServerSocket(name), onProgress, onShare, info, onPhone)
    }

    class Session internal constructor(
        val name: String, val token: String,
        private val server: LocalServerSocket,
        private val onProgress: (String) -> Unit,
        private val onShare: suspend (String, String?) -> String,
        private val info: () -> JsonObject,
        private val onPhone: (suspend (String, JsonObject) -> JsonObject)?,
    ) : Closeable {
        @Volatile private var closed = false
        private val clients = Collections.synchronizedSet(mutableSetOf<LocalSocket>())
        private val gate = ProgressGate()
        /** Exports in progress are all here; when the session closes they are cancelled together and no longer write. */
        private val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        /** The tool context belongs to the same task, and phone requests coming from several CLI connections are executed in order. */
        private val phoneLock = Mutex()
        private val acceptor = thread(isDaemon = true, name = "aira-bridge-accept") { acceptLoop() }

        private fun acceptLoop() {
            while (!closed) {
                val s = try { server.accept() } catch (e: IOException) { break }
                if (closed) { runCatching { s.close() }; break }
                // Only the same identity is accepted; too many connections are refused (one command has no use for many)
                val uid = runCatching { s.peerCredentials.uid }.getOrNull()
                if (uid != Process.myUid() || clients.size >= MAX_CONNECTIONS) { runCatching { s.close() }; continue }
                runCatching { s.soTimeout = CLIENT_TIMEOUT_MS }
                clients += s
                thread(isDaemon = true, name = "aira-bridge-conn") { serve(s) }
            }
        }

        private fun serve(s: LocalSocket) {
            try {
                val input = s.inputStream.buffered()
                val output = s.outputStream
                while (!closed) {
                    val reply = when (val line = BridgeProtocol.readLine(input)) {
                        BridgeProtocol.Line.End -> break
                        BridgeProtocol.Line.TooLarge -> BridgeReply("""{"ok":false,"error":"too_large"}""", close = true)
                        is BridgeProtocol.Line.Text -> runBlocking {
                            BridgeProtocol.handle(line.text, token, ::progress, ::share, info, ::phone) { Log.w(TAG, "bridge request failed", it) }
                        }
                    }
                    output.write((reply.json + "\n").toByteArray(Charsets.UTF_8))
                    output.flush()
                    if (reply.close) break
                }
            } catch (_: IOException) {
                // The peer disconnected or the session closed
            } catch (_: CancellationException) {
                // When the session closed the exports in progress were cancelled
            } finally {
                clients -= s
                runCatching { s.close() }
            }
        }

        private suspend fun share(path: String, name: String?): String {
            if (closed) throw CancellationException("bridge session closed")
            return work.async { onShare(path, name) }.await()
        }

        private suspend fun phone(tool: String, args: JsonObject): JsonObject {
            if (closed) throw CancellationException("bridge session closed")
            val handler = onPhone ?: return kotlinx.serialization.json.buildJsonObject {
                put("ok", false); put("error", "phone_unavailable")
            }
            return work.async { phoneLock.withLock { handler(tool, args) } }.await()
        }

        private fun progress(text: String): Boolean {
            if (closed || !gate.offer()) return false
            onProgress(text)
            return true
        }

        override fun close() {
            if (closed) return
            closed = true
            work.cancel()
            // accept() does not necessarily return because of close: connect to it ourselves to wake it up (retry if it cannot connect), until the deadline; then close
            val deadline = System.currentTimeMillis() + WAKE_DEADLINE_MS
            while (acceptor.isAlive && System.currentTimeMillis() < deadline) {
                runCatching { LocalSocket().use { it.connect(LocalSocketAddress(name)) } }
                acceptor.join(WAKE_RETRY_MS)
            }
            runCatching { server.close() }
            synchronized(clients) { clients.toList() }.forEach { c ->
                runCatching { c.shutdownInput() }
                runCatching { c.close() }
            }
        }
    }
}

package com.ganguydhrubo.aira.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.Base64

/**
 * Settings for the computer connection (MCP): the switch and port are stored in a small JSON file (if unreadable, treated as off);
 * the access token, like provider keys, is stored in a separate file encrypted with [KeyCipher], and generated the first time it is needed.
 * Default off.
 */
class McpSettings(private val dir: File, private val cipher: KeyCipher, private val random: SecureRandom = SecureRandom()) {
    private val file = File(dir, "mcp.json")
    private val tokenFile = File(dir, "mcp-token.bin")
    private val _enabled: MutableStateFlow<Boolean>
    private val _historyEnabled: MutableStateFlow<Boolean>
    @Volatile private var cachedToken: String? = null

    /** The listening port; if the file does not say, [DEFAULT_PORT] is used. */
    val port: Int get() = portValue

    @Volatile private var portValue: Int

    init {
        val o = runCatching { Json.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull()
        _enabled = MutableStateFlow((o?.get("enabled") as? JsonPrimitive)?.booleanOrNull ?: false)
        _historyEnabled = MutableStateFlow((o?.get("historyEnabled") as? JsonPrimitive)?.booleanOrNull ?: false)
        portValue = (o?.get("port") as? JsonPrimitive)?.intOrNull?.takeIf { it in PORT_RANGE } ?: DEFAULT_PORT
    }

    /** Changes the listening port (when the computer connection is on, the caller rebinds and rewrites the connection info); [port] must be within [PORT_RANGE]. */
    @Synchronized fun setPort(port: Int) {
        require(port in PORT_RANGE) { "port must be in $PORT_RANGE" }
        if (port == portValue) return
        portValue = port
        save()
    }

    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    val historyEnabled: StateFlow<Boolean> = _historyEnabled.asStateFlow()

    /** Applies to authenticated USB and private-network clients; older settings grant no history access. */
    @Synchronized fun setHistoryEnabled(on: Boolean) {
        _historyEnabled.value = on
        save()
    }

    @Synchronized fun setEnabled(on: Boolean) {
        _enabled.value = on
        save()
    }

    /** The current access token; if there is none yet (or it cannot be read), one is generated and saved. */
    @Synchronized fun token(): String {
        cachedToken?.let { return it }
        val stored = runCatching { if (tokenFile.isFile) String(cipher.decrypt(tokenFile.readBytes()), Charsets.UTF_8) else null }.getOrNull()
        return stored?.takeIf { it.length >= MIN_TOKEN }?.also { cachedToken = it } ?: regenerate()
    }

    /** Switches to a new token: the old one is invalidated on the spot, and connected computers must switch to the new one before they can use it again. */
    @Synchronized fun regenerate(): String {
        val bytes = ByteArray(32).also(random::nextBytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        dir.mkdirs()
        val tmp = File(dir, tokenFile.name + ".tmp")
        tmp.writeBytes(cipher.encrypt(token.toByteArray(Charsets.UTF_8)))
        Files.move(tmp.toPath(), tokenFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        cachedToken = token
        return token
    }

    @Synchronized private fun save() {
        dir.mkdirs()
        val tmp = File(dir, file.name + ".tmp")
        tmp.writeText(buildJsonObject {
            put("enabled", _enabled.value); put("port", port); put("historyEnabled", _historyEnabled.value)
        }.toString())
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        const val DEFAULT_PORT = 8765
        /** The allowed range for the port; reading and writing use the same one. */
        val PORT_RANGE = 1024..65535
        private const val MIN_TOKEN = 32
    }
}

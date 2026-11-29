package com.ganguydhrubo.aira.settings

import com.ganguydhrubo.aira.core.mcp.McpUsb
import com.ganguydhrubo.aira.core.remote.RemoteOwnership
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.Base64

/**
 * The switch and token for the computer connection over USB (the kind the computer opens with adb). It is separate from the LAN one ([McpSettings]); each has its own token.
 *
 * - When turned on, a new token is generated; if it is already on and turned on again, the existing one is kept (when the computer reruns the command, what is already set up does not stop working).
 * - Once listening starts, [publish] writes the connection info to [infoFile] (in the external files directory; since Android 11 only Aira and the shell can read it).
 * - When turned off, the token is forgotten (a new one next time) and the connection info file is deleted.
 * - It does not survive reboots: the switch remembers which boot ([bootId]) turned it on, and a different boot counts as off, and the files left over from last time are cleaned up along the way.
 *
 * The token is also written in plain text in the connection info file (the computer has to read it), so the app's own private directory also stores it in plain text, with no extra encryption.
 */
class McpUsbSettings(
    private val dir: File,
    private val bootId: () -> String,
    private val infoFile: () -> File?,
    private val random: SecureRandom = SecureRandom(),
    migrateTaskOwner: (String) -> Unit = {},
) {
    private val file = File(dir, "mcp-usb.json")
    private val _enabled = MutableStateFlow(false)
    @Volatile private var token: String? = null

    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    init {
        val o = runCatching { Json.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull()
        val boot = (o?.get("boot") as? JsonPrimitive)?.content
        val t = (o?.get("token") as? JsonPrimitive)?.content?.takeIf { it.length >= MIN_TOKEN }
        // The old version used the token digest as the owner; migrate its tasks before clearing last boot's token.
        if (t != null) migrateTaskOwner(RemoteOwnership.of(t))
        if (boot != null && boot == bootId() && t != null) {
            token = t
            _enabled.value = true
        } else {
            file.delete()
            runCatching { infoFile()?.delete() }
        }
    }

    /** The token while on; null while off. */
    fun token(): String? = token

    /** Turns on; if already on, keeps the existing token. Returns the current token. */
    @Synchronized fun enable(): String {
        token?.let { return it }
        val t = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        dir.mkdirs()
        val tmp = File(dir, file.name + ".tmp")
        tmp.writeText(buildJsonObject { put("boot", bootId()); put("token", t) }.toString())
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        token = t
        _enabled.value = true
        return t
    }

    /** Turns off: the token is invalidated on the spot and the connection info file is deleted. */
    @Synchronized fun disable() {
        token = null
        _enabled.value = false
        file.delete()
        unpublish()
    }

    /** Listening has started: writes the connection info for the computer (write a temporary file first, then rename, so the computer never reads half of it while reading). Does nothing while off. */
    @Synchronized fun publish(port: Int) {
        val t = token ?: return
        val f = infoFile() ?: return
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(McpUsb.info(port, t, bootId()))
        if (!tmp.renameTo(f)) {
            f.delete()
            check(tmp.renameTo(f)) { "rename failed" }
        }
    }

    /** Not listening (did not start, or turned off): deletes the connection info file, so the script on the computer knows it did not come up. */
    @Synchronized fun unpublish() {
        runCatching { infoFile()?.delete() }
    }

    private companion object {
        const val MIN_TOKEN = 32
    }
}

package com.ganguydhrubo.aira.settings

import android.content.Context
import com.ganguydhrubo.aira.cap.web.WebProxy
import com.ganguydhrubo.aira.core.net.NetProxy
import com.ganguydhrubo.aira.core.net.ProxyAddress
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Settings > Network proxy, in the form `http://[user:password@]host:port`; an empty string means not used, connect directly.
 * The address may carry a username and password, so like provider keys it is encrypted with [KeyCipher] and stored in a separate file, not in plain-text preferences, and never written to logs.
 *
 * Who uses it: Aira's own connections (calling models, listing models, account sign-in token exchange, downloading updates, the built-in browser) go through [NetProxy], with local and LAN addresses connecting directly;
 * commands in files and the compute environment get it through environment variables when networking is allowed (see `AndroidSandbox`).
 *
 * Earlier it was only for the container and stored in `container-proxy.bin` (a different key): on the first read it is decrypted with [legacyCipher], saved in the new way, and the old file is deleted.
 */
class NetProxyStore(
    private val dir: File,
    private val cipher: KeyCipher,
    private val legacyCipher: KeyCipher? = null,
    /** Called after a new value is saved (so connections already built reconnect with the new setting). */
    private val onChange: () -> Unit = {},
) {
    private val file = File(dir, FILE)
    private val legacy = File(dir, LEGACY_FILE)
    @Volatile private var cached: String? = null

    /** The stored proxy; an empty string if there is none, or it cannot be decrypted (changed device, key gone). */
    @Synchronized fun get(): String {
        cached?.let { return it }
        migrate()
        val stored = runCatching { if (file.isFile) String(cipher.decrypt(file.readBytes()), Charsets.UTF_8) else "" }.getOrDefault("")
        return stored.also { cached = it }
    }

    /** Saves [proxy] (trimmed at both ends); if empty, deletes the file. The caller has already checked it with [valid]. */
    fun set(proxy: String) {
        synchronized(this) {
            val v = proxy.trim()
            require(valid(v)) { "not a proxy address" }
            if (v.isEmpty()) file.delete() else write(v)
            legacy.delete()
            cached = v
        }
        onChange()
    }

    /** The copy stored when it was only for the container: if it can be decrypted, it is saved in the new way; if the new one already exists or it cannot be decrypted, leave it alone, and it is deleted together when a new value is saved later. */
    private fun migrate() {
        val old = legacyCipher ?: return
        if (file.isFile || !legacy.isFile) return
        val v = runCatching { String(old.decrypt(legacy.readBytes()), Charsets.UTF_8) }.getOrNull() ?: return
        runCatching {
            if (v.isNotBlank()) write(v.trim())
            legacy.delete()
        }
    }

    private fun write(v: String) {
        dir.mkdirs()
        val tmp = File(dir, "$FILE.tmp")
        tmp.writeBytes(cipher.encrypt(v.toByteArray(Charsets.UTF_8)))
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        private const val FILE = "net-proxy.bin"
        private const val LEGACY_FILE = "container-proxy.bin"
        private const val KEY_ALIAS = "aira-net-proxy"
        private const val LEGACY_KEY_ALIAS = "aira-container-proxy"

        /** An empty string (not used), or a proxy address with protocol, host and port (http, https, socks5, socks5h), with no path after it. */
        fun valid(proxy: String): Boolean = ProxyAddress.valid(proxy)

        /** The human-readable form: without username and password (that line can be seen on the settings page at any time). */
        fun display(proxy: String): String = ProxyAddress.parse(proxy)?.display.orEmpty()

        @Volatile private var instance: NetProxyStore? = null

        /** The one in the product; on the first fetch, [NetProxy.shared] is wired to it. */
        fun get(context: Context): NetProxyStore = instance ?: synchronized(this) {
            instance ?: NetProxyStore(
                File(context.applicationContext.filesDir, "settings"), KeystoreKeyCipher(KEY_ALIAS), KeystoreKeyCipher(LEGACY_KEY_ALIAS),
                onChange = { NetProxy.shared.changed(); WebProxy.apply(context.applicationContext) },
            ).also { store ->
                instance = store
                NetProxy.sharedSource = store::get
            }
        }
    }
}

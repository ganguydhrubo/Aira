package com.ganguydhrubo.aira.cap.phone.shell.adb

import android.content.Context
import android.net.ssl.SSLSockets
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.ganguydhrubo.aira.core.device.adb.AdbIdentity
import com.ganguydhrubo.aira.core.device.adb.AdbIdentitySource
import com.ganguydhrubo.aira.core.device.adb.AdbKeyStore
import com.ganguydhrubo.aira.core.device.adb.AdbTls
import com.ganguydhrubo.aira.core.device.adb.KeyingMaterialExporter
import com.ganguydhrubo.aira.core.device.adb.WrappedKeyFile
import java.io.File
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.net.ssl.SSLException

/** The adb identity and TLS on Android: the key is wrapped with an AES key in the Keystore and stored in the app's private directory; exporting key material goes through the platform TLS. */
object AndroidAdb {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val WRAP_ALIAS = "aira_adb_key_wrap"
    private const val TAG = "AiraAdbKey"

    // The device side exports without a context; in TLS 1.3 an empty context and no context give the same result (RFC 8446 section 7.5)
    // The platform export interface needs Android 12; the built-in shell itself is also enabled only from 12
    val exporter = KeyingMaterialExporter { socket, label, length ->
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) throw SSLException("keying material export needs Android 12")
        SSLSockets.exportKeyingMaterial(socket, label, ByteArray(0), length) ?: throw SSLException("keying material export failed")
    }

    @Volatile private var source: AdbIdentitySource? = null

    /** The one source of identity in this process: pairing and connecting both take from here, getting the same key. */
    fun identities(context: Context): AdbIdentitySource = source ?: synchronized(this) {
        source ?: AdbIdentitySource(keyStore(context), { "aira@${Build.MODEL}" }) { msg, e -> Log.w(TAG, msg, e) }.also { source = it }
    }

    /** The identity used for connecting; when the stored key cannot be read it throws [com.ganguydhrubo.aira.core.device.adb.AdbKeyUnreadableException]. */
    fun identity(context: Context): AdbIdentity = identities(context).forConnect()

    /** The identity used for pairing: when the stored key cannot be read a new one is used (see [AdbIdentitySource.forPairing]). */
    fun pairingIdentity(context: Context): AdbIdentity = identities(context).forPairing()

    fun tls(identity: AdbIdentity) = AdbTls(identity, exporter)

    /** Deletes the key and the cache in this process (used by "unpair"); the authorisation record on the device side must be revoked by the user in system settings. */
    fun forget(context: Context) = identities(context).forget()

    /** The key file + the Keystore key that wraps it: both are deleted together when cleared. */
    private fun keyStore(context: Context): AdbKeyStore {
        val file = WrappedKeyFile(File(context.applicationContext.noBackupFilesDir, "adb/adbkey.bin")) { wrappingKey() }
        return object : AdbKeyStore by file {
            override fun clear() {
                file.clear()
                runCatching { KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(WRAP_ALIAS) }
            }
        }
    }

    private fun wrappingKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(WRAP_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(WRAP_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }
}

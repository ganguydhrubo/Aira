package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.core.proactive.DigestData
import com.ganguydhrubo.aira.settings.KeyCipher
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Sentences collected by the daily message digest (see [com.ganguydhrubo.aira.core.proactive.DigestPool]), encrypted as a whole into `proactive/digest.bin`
 * (AES-GCM, in production `KeystoreKeyCipher("aira-proactive-digest")`). The sentences are written by the model from notifications and talk about things others sent:
 * like the notification journal, a really corrupt file is simply deleted, not renamed aside; unreadable for now (keystore busy, key fetch error) is thrown as usual and the file is left alone --
 * what counts as corrupt: see [StoreCodec].
 */
class DigestFile(dir: File, private val cipher: KeyCipher) : DigestStore {
    private val poolDir = File(dir, "proactive")
    private val file = File(poolDir, FILE)
    private val tmp = File(poolDir, "$FILE.tmp")

    @Synchronized
    override fun load(): DigestData {
        if (!file.exists()) return DigestData()
        val bytes = file.readBytes() // unreadable is an IO failure, thrown as usual
        return StoreCodec.read(bytes, cipher, DigestData.serializer(), VERSION) ?: run {
            wipe()
            DigestData()
        }
    }

    @Synchronized
    override fun save(data: DigestData) {
        poolDir.mkdirs()
        val bytes = cipher.encrypt(StoreCodec.write(DigestData.serializer(), data, VERSION))
        FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    @Synchronized
    override fun wipe() {
        for (f in listOf(file, tmp)) if (f.exists() && !f.delete()) throw IOException("could not delete ${f.name}")
    }

    companion object {
        /** Which version of the on-disk format this is; a newer one is left untouched (see [StoreCodec]). Add one when a format change would make old code fail or lose data. */
        const val VERSION = 1
        const val FILE = "digest.bin"
        const val KEY_ALIAS = "aira-proactive-digest"
    }
}

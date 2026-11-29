package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.core.proactive.ContactPoolData
import com.ganguydhrubo.aira.settings.KeyCipher
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Learned contacts, encrypted as a whole into `proactive/contacts.bin` (AES-GCM, in production `KeystoreKeyCipher("aira-proactive-contacts")`),
 * kept apart from the topic pool ([TopicPoolFile]) with its own key. It holds other people's display names (notification titles), votes for type and relation, days, linked topic ids,
 * and the identity ids of deleted contacts that are "not recorded any more"; no message text. Follows [com.ganguydhrubo.aira.memory.EncryptedMemoryFile]:
 * write a temp file then atomic rename; a really corrupt file is renamed aside and we start empty; unreadable for now (keystore busy, key fetch error) is thrown as usual and the file is left alone (what counts as corrupt: see [StoreCodec]).
 * Like the one from [TopicPoolFile], the renamed old file is deleted together with everything else when the user deletes data.
 */
class ContactPoolFile(dir: File, private val cipher: KeyCipher, private val clock: () -> Long = System::currentTimeMillis) : ContactPoolStore {
    private val poolDir = File(dir, "proactive")
    private val file = File(poolDir, FILE)
    private val tmp = File(poolDir, "$FILE.tmp")

    /** Reads it; empty if there is no file. A corrupt file is renamed aside and also yields empty. */
    @Synchronized
    override fun load(): ContactPoolData {
        if (!file.exists()) return ContactPoolData()
        val bytes = file.readBytes() // unreadable is an IO failure, thrown as usual
        return StoreCodec.read(bytes, cipher, ContactPoolData.serializer(), VERSION) ?: run {
            moveAside()
            ContactPoolData()
        }
    }

    @Synchronized
    override fun save(data: ContactPoolData) {
        poolDir.mkdirs()
        val bytes = cipher.encrypt(StoreCodec.write(ContactPoolData.serializer(), data, VERSION))
        FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** Deletes the renamed-aside old files (`$FILE.broken-...`). */
    @Synchronized
    override fun dropBroken() {
        poolDir.listFiles { f -> f.name.startsWith("$FILE.broken-") }.orEmpty().forEach(::delete)
    }

    /** Deletes everything: the file, the temp file and the renamed-aside old files. */
    @Synchronized
    override fun wipe() {
        delete(file)
        delete(tmp)
        dropBroken()
    }

    private fun delete(f: File) {
        if (f.exists() && !f.delete()) throw IOException("could not delete ${f.name}")
    }

    private fun moveAside() {
        val stamp = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(clock())
        var target = File(poolDir, "$FILE.broken-$stamp")
        var n = 1
        while (target.exists()) target = File(poolDir, "$FILE.broken-$stamp-${n++}")
        Files.move(file.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        /** Which version of the on-disk format this is; a newer one is left untouched (see [StoreCodec]). Add one when a format change would make old code fail or lose data. */
        const val VERSION = 1
        const val FILE = "contacts.bin"
        const val KEY_ALIAS = "aira-proactive-contacts"
    }
}

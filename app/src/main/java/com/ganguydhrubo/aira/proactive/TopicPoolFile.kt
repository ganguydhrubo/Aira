package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.core.proactive.TopicPoolData
import com.ganguydhrubo.aira.settings.KeyCipher
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * The learned topic pool, encrypted as a whole into `proactive/topics.bin` (AES-GCM, in production `KeystoreKeyCipher("aira-proactive-topics")`).
 * It holds only topic names, kinds, counts and times, no raw notification text. Follows [com.ganguydhrubo.aira.memory.EncryptedMemoryFile]:
 * write a temp file then atomic rename; a really corrupt file is renamed aside and we start empty; unreadable for now (keystore busy, key fetch error) is thrown as usual and the file is left alone (what counts as corrupt: see [StoreCodec]).
 * The renamed old file cannot be seen in the UI or read back, it is only kept as a fallback: deleted together with anything the user deletes ([dropBroken]), and deleted whole on "clear all" ([wipe]).
 */
class TopicPoolFile(dir: File, private val cipher: KeyCipher, private val clock: () -> Long = System::currentTimeMillis) : TopicPoolStore {
    private val poolDir = File(dir, "proactive")
    private val file = File(poolDir, FILE)
    private val tmp = File(poolDir, "$FILE.tmp")

    /** Reads it; an empty pool if there is no file. A corrupt file is renamed aside and also yields an empty pool. */
    @Synchronized
    override fun load(): TopicPoolData {
        if (!file.exists()) return TopicPoolData()
        val bytes = file.readBytes() // unreadable is an IO failure, thrown as usual
        return StoreCodec.read(bytes, cipher, TopicPoolData.serializer(), VERSION) ?: run {
            moveAside()
            TopicPoolData()
        }
    }

    @Synchronized
    override fun save(data: TopicPoolData) {
        poolDir.mkdirs()
        val bytes = cipher.encrypt(StoreCodec.write(TopicPoolData.serializer(), data, versionOf(data)))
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
        /**
         * Which version of the on-disk format this is; a newer one is left untouched (see [StoreCodec]). Add one when a format change would make old code fail or lose data.
         * Version 2: added merged-away topic names ([TopicPoolData.merged]). Code that knows only version 1 can read it, but the next save would drop them,
         * and the merged-away names would be started again as a new topic.
         */
        const val VERSION = 2

        /** Which version this content is written as: with no merged-away names it is exactly what version 1 writes, so it still writes 1 (switching back to an older version still reads it). */
        fun versionOf(data: TopicPoolData): Int = if (data.merged.isEmpty()) 1 else VERSION
        const val FILE = "topics.bin"
        const val KEY_ALIAS = "aira-proactive-topics"
    }
}

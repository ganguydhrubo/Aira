package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.core.proactive.NoticeJournal
import com.ganguydhrubo.aira.core.proactive.NoticeJournalData
import com.ganguydhrubo.aira.settings.KeyCipher
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The notification journal (raw notification text used by the daily message digest, see [com.ganguydhrubo.aira.core.proactive.NoticeJournal]) is encrypted as a whole into
 * `proactive/journal.bin` (AES-GCM, in production `KeystoreKeyCipher("aira-proactive-journal")`), with its own key apart from the topic pool and contacts.
 * It holds notification titles and bodies, kept at most two days. Written to a temp file then atomically renamed.
 *
 * One difference from the topic pool: a really corrupt file is **deleted outright**, not renamed aside -- this is raw text sent by others, and we do not keep an unseen copy that cannot be deleted.
 * Unreadable for now (keystore busy, key fetch error) is thrown as usual and the file is left alone (what counts as corrupt: see [StoreCodec]); one that stays unreadable and has not been written for two days is deleted.
 */
class NoticeJournalFile(dir: File, private val cipher: KeyCipher, private val clock: () -> Long = System::currentTimeMillis) : NoticeJournalStore {
    private val poolDir = File(dir, "proactive")
    private val file = File(poolDir, FILE)
    private val tmp = File(poolDir, "$FILE.tmp")

    /** Reads it; null when there is no file or the file is corrupt (already deleted). */
    @Synchronized
    override fun load(): NoticeJournalData? {
        if (!file.exists()) return null
        val data = try {
            StoreCodec.read(file.readBytes(), cipher, NoticeJournalData.serializer(), VERSION)
        } catch (e: Exception) {
            // Unreadable for now: leave the file, throw as usual. But raw text should only be kept two days -- if this file has not been written for two days it is all expired,
            // and it must not lie there just because it stays unreadable: delete it
            if (clock() - file.lastModified() > NoticeJournal.KEEP_MS) wipe()
            throw e
        }
        if (data == null) wipe()
        return data
    }

    @Synchronized
    override fun save(data: NoticeJournalData) {
        poolDir.mkdirs()
        val bytes = cipher.encrypt(StoreCodec.write(NoticeJournalData.serializer(), data, VERSION))
        FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** Delete everything (the file and the temp file); also works when it cannot be read. */
    @Synchronized
    override fun wipe() {
        for (f in listOf(file, tmp)) if (f.exists() && !f.delete()) throw IOException("could not delete ${f.name}")
    }

    companion object {
        /** Which version of the on-disk format this is; a newer one is left untouched (see [StoreCodec]). Add one when a format change would make old code fail or lose data. */
        const val VERSION = 1
        const val FILE = "journal.bin"
        const val KEY_ALIAS = "aira-proactive-journal"
    }
}

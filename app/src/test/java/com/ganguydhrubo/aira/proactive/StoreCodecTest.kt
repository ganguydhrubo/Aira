package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.core.proactive.NoticeJournal
import com.ganguydhrubo.aira.settings.KeyCipher
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** When one of the four encrypted stores cannot be read: delete (or set aside) it only with proof that it is corrupt; leave the file alone for any other error (see [StoreCodec]). */
class StoreCodecTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dir get() = File(tmp.root, "proactive")

    private class Failing(val error: () -> Exception) : KeyCipher {
        override fun encrypt(plain: ByteArray) = plain
        override fun decrypt(data: ByteArray): ByteArray = throw error()
    }
    private val identity = object : KeyCipher {
        override fun encrypt(plain: ByteArray) = plain
        override fun decrypt(data: ByteArray) = data
    }

    /** The four stores: file name, and reading it with a cipher. */
    private val stores: List<Pair<String, (KeyCipher) -> Any?>> = listOf(
        DigestFile.FILE to { c -> DigestFile(tmp.root, c).load() },
        NoticeJournalFile.FILE to { c -> NoticeJournalFile(tmp.root, c).load() },
        TopicPoolFile.FILE to { c -> TopicPoolFile(tmp.root, c).load() },
        ContactPoolFile.FILE to { c -> ContactPoolFile(tmp.root, c).load() },
    )

    private fun seed(name: String, text: String = "encrypted bytes that are perfectly fine") =
        File(dir, name).apply { parentFile.mkdirs(); writeText(text) }

    // Errors from fetching the key or decrypting, other than "authentication failed" and "too short to be ciphertext", do not show the ciphertext is corrupt: rethrow as usual and leave the file as it is
    @Test fun troubleWhileDecryptingLeavesEveryStoreAlone() {
        val troubles: List<() -> Exception> = listOf(
            { IOException("transient keystore load failure") },
            { java.security.KeyStoreException("busy") },
            { java.security.ProviderException("keystore daemon died") },
            { java.security.InvalidKeyException("user not authenticated") },
            { javax.crypto.IllegalBlockSizeException("keystore operation failed") },
            { javax.crypto.BadPaddingException("not a tag failure") },
            { IllegalStateException("cipher not initialised") },
        )
        for ((name, load) in stores) for (trouble in troubles) {
            tmp.root.listFiles()?.forEach { it.deleteRecursively() }
            val f = seed(name)
            val what = "$name / ${trouble().javaClass.simpleName}"
            try {
                load(Failing(trouble))
                fail(what)
            } catch (e: Exception) {
                assertEquals(what, trouble().javaClass, e.javaClass)
            }
            assertTrue(what, f.exists())
            assertEquals(what, listOf(name), dir.list()!!.toList())
        }
    }

    // Decrypted (authentication passed) but unreadable: Aira wrote it, probably in another version's format - rethrow as usual, leave the file alone
    @Test fun contentThatDecryptsButCannotBeReadIsKept() {
        for ((name, load) in stores) for (text in listOf("{broken", """{"topics":"not a list","days":7,"entries":3,"contacts":1,"notes":2}""")) {
            tmp.root.listFiles()?.forEach { it.deleteRecursively() }
            val f = seed(name, text)
            try {
                load(identity)
                fail("$name / $text")
            } catch (e: kotlinx.serialization.SerializationException) {}
            assertEquals("$name / $text", listOf(name), dir.list()!!.toList())
            assertEquals(text, f.readText())
        }
    }

    // Only with proof is it corrupt: authentication failed, or too short to be ciphertext. Raw notices and digests are deleted; topics and contacts are set aside as a copy and start empty
    @Test fun provenCorruptionIsHandledPerStore() {
        val proofs: List<Pair<String, KeyCipher>> = listOf(
            "tag" to Failing { javax.crypto.AEADBadTagException("mac check failed") },
            "short" to Failing { IllegalArgumentException("ciphertext too short") },
        )
        for ((name, load) in stores) for ((why, cipher) in proofs) {
            tmp.root.listFiles()?.forEach { it.deleteRecursively() }
            val f = seed(name, "{broken")
            val what = "$name / $why"
            val loaded = load(cipher)
            assertFalse(what, f.exists())
            val left = dir.list()!!.toList()
            if (name == TopicPoolFile.FILE || name == ContactPoolFile.FILE) {
                assertEquals(what, 1, left.size)
                assertTrue(what, left.single().startsWith("$name.broken-"))
            } else {
                assertEquals(what, emptyList<String>(), left)
            }
            if (name == NoticeJournalFile.FILE) assertNull(what, loaded)
        }
    }

    // Raw notices should be kept only two days: if it stays unreadable and the file has not been written for two days (all of it expired), delete it; leave a fresh one alone
    @Test fun anUnreadableJournalDoesNotOutliveItsRetention() {
        var now = 1_800_000_000_000L
        val f = seed(NoticeJournalFile.FILE)
        f.setLastModified(now)
        val busy = Failing { java.security.KeyStoreException("busy") }
        fun load() = try {
            NoticeJournalFile(tmp.root, busy) { now }.load()
            fail()
        } catch (e: java.security.KeyStoreException) {}
        now += NoticeJournal.KEEP_MS
        load()
        assertTrue(f.exists())
        now += 1
        load()
        assertFalse(f.exists())
        // Digests are kept long; never delete them however long they stay unreadable
        val d = seed(DigestFile.FILE)
        d.setLastModified(1L)
        try {
            DigestFile(tmp.root, busy).load()
            fail()
        } catch (e: java.security.KeyStoreException) {}
        assertTrue(d.exists())
    }

    // ---- version number ----

    private val plainJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    private val topics = com.ganguydhrubo.aira.core.proactive.TopicPoolData(
        topics = listOf(com.ganguydhrubo.aira.core.proactive.ObservedTopic("k1", com.ganguydhrubo.aira.core.proactive.TopicKind.Interest, "hiking", 1L, 2L)))
    private val contacts = com.ganguydhrubo.aira.core.proactive.ContactPoolData(
        contacts = listOf(com.ganguydhrubo.aira.core.proactive.ObservedContact("c1", "com.chat", "Alex", 1L, 2L)))
    private val journal = com.ganguydhrubo.aira.core.proactive.NoticeJournalData(
        sinceMs = 5L, entries = listOf(com.ganguydhrubo.aira.core.proactive.NoticeEntry("com.chat", 6L, "t", text = "x")))
    private val digest = com.ganguydhrubo.aira.core.proactive.DigestData(
        days = listOf(com.ganguydhrubo.aira.core.proactive.DayDigest(20_000, 1L, listOf(com.ganguydhrubo.aira.core.proactive.DigestLine("A line", apps = listOf("com.chat"))))))

    /** Each store: file name, content written the way it was before the version check (no version), a save, and a read. */
    private class Case(val name: String, val old: String, val save: () -> Unit, val load: () -> Any?, val data: Any, val known: Int = 1)
    private fun cases() = listOf(
        Case(TopicPoolFile.FILE, plainJson.encodeToString(com.ganguydhrubo.aira.core.proactive.TopicPoolData.serializer(), topics),
            { TopicPoolFile(tmp.root, identity).save(topics) }, { TopicPoolFile(tmp.root, identity).load() }, topics, known = TopicPoolFile.VERSION),
        Case(ContactPoolFile.FILE, plainJson.encodeToString(com.ganguydhrubo.aira.core.proactive.ContactPoolData.serializer(), contacts),
            { ContactPoolFile(tmp.root, identity).save(contacts) }, { ContactPoolFile(tmp.root, identity).load() }, contacts),
        Case(NoticeJournalFile.FILE, plainJson.encodeToString(com.ganguydhrubo.aira.core.proactive.NoticeJournalData.serializer(), journal),
            { NoticeJournalFile(tmp.root, identity).save(journal) }, { NoticeJournalFile(tmp.root, identity).load() }, journal),
        Case(DigestFile.FILE, plainJson.encodeToString(com.ganguydhrubo.aira.core.proactive.DigestData.serializer(), digest),
            { DigestFile(tmp.root, identity).save(digest) }, { DigestFile(tmp.root, identity).load() }, digest),
    )
    private fun root(name: String) = kotlinx.serialization.json.Json.parseToJsonElement(File(dir, name).readText()) as kotlinx.serialization.json.JsonObject

    // Files already on phones were saved before the version check and have no version: all four still read fine, with the same content
    @Test fun filesWrittenBeforeTheVersionCheckStillLoad() {
        for (c in cases()) {
            tmp.root.listFiles()?.forEach { it.deleteRecursively() }
            assertFalse(c.name, "\"version\"" in c.old)
            seed(c.name, c.old)
            assertEquals(c.name, c.data, c.load())
            assertEquals(c.name, c.old, File(dir, c.name).readText())
        }
    }

    // When saving, the outermost level always carries the version number (default values in the data class are omitted on serialisation, so do not rely on that); saving then reading gives the same content
    @Test fun everyStoreWritesItsVersion() {
        for (c in cases()) {
            tmp.root.listFiles()?.forEach { it.deleteRecursively() }
            c.save()
            assertEquals(c.name, kotlinx.serialization.json.JsonPrimitive(1), root(c.name)["version"])
            assertEquals(c.name, c.data, c.load())
        }
    }

    // A file written by a newer version: this reader does not know its format, so it does not load, change, set aside or delete it - even if it could still be read with the current format
    // (loading and saving it again would rewrite it in the old format, losing what the newer version added).
    // Deletions the user asked for still happen: "clear all", unreadable raw notices when one app is cleared, raw notices when the switch is turned off, and the rule that raw notices not written for two days are deleted
    @Test fun aNewerVersionIsRefusedAndLeftUntouched() {
        for (c in cases()) {
            tmp.root.listFiles()?.forEach { it.deleteRecursively() }
            val body = (kotlinx.serialization.json.Json.parseToJsonElement(c.old) as kotlinx.serialization.json.JsonObject)
            val newer = kotlinx.serialization.json.JsonObject(
                body + ("version" to kotlinx.serialization.json.JsonPrimitive(c.known + 1)) + ("newRequiredMeaning" to kotlinx.serialization.json.JsonPrimitive("preserve me")),
            ).toString()
            seed(c.name, newer)
            try {
                c.load()
                fail(c.name)
            } catch (e: NewerStoreVersion) {
                assertEquals(c.name, c.known + 1, e.found)
                assertEquals(c.name, c.known, e.known)
            }
            assertEquals(c.name, listOf(c.name), dir.list()!!.toList())
            assertEquals(c.name, newer, File(dir, c.name).readText())
        }
    }

    // A malformed version number counts as unreadable (file untouched); a version not newer than the current one is read as usual
    @Test fun oddVersionValues() {
        val c = cases().first()
        val body = (kotlinx.serialization.json.Json.parseToJsonElement(c.old) as kotlinx.serialization.json.JsonObject)
        fun with(version: kotlinx.serialization.json.JsonElement) = kotlinx.serialization.json.JsonObject(body + ("version" to version)).toString()
        for (bad in listOf(kotlinx.serialization.json.JsonPrimitive("2"), kotlinx.serialization.json.JsonPrimitive(1.5), kotlinx.serialization.json.JsonArray(emptyList()))) {
            tmp.root.listFiles()?.forEach { it.deleteRecursively() }
            val f = seed(c.name, with(bad))
            try {
                c.load()
                fail(bad.toString())
            } catch (e: kotlinx.serialization.SerializationException) {}
            assertTrue(bad.toString(), f.exists())
        }
        for (fine in listOf(0, 1)) {
            tmp.root.listFiles()?.forEach { it.deleteRecursively() }
            seed(c.name, with(kotlinx.serialization.json.JsonPrimitive(fine)))
            assertEquals(topics.topics, (c.load() as com.ganguydhrubo.aira.core.proactive.TopicPoolData).topics)
        }
    }
}

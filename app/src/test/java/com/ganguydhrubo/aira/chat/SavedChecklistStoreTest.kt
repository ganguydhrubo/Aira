package com.ganguydhrubo.aira.chat

import com.ganguydhrubo.aira.settings.AesGcmKeyCipher
import com.ganguydhrubo.aira.settings.KeyCipher
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator

class SavedChecklistStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val file get() = File(tmp.root, "lists.bin")
    private val cipher = AesGcmKeyCipher { key }
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun store(c: KeyCipher = cipher) = SavedChecklistStore(file, c) { 1000L }

    @Test fun encryptedRevisionsAndSourcesSurviveReloadAndDeletion() {
        val store = store()
        val source = ChecklistSource("chat", "answer-1", "Quantity: 20\nDelivery: to be confirmed")
        assertNull(store.save("id", 0, "Purchase request", source.text, source))
        assertNull(store.save("id", 1, "Purchase request", "Quantity: 30\nDelivery: Friday"))
        val reopened = store()
        assertTrue(reopened.load())
        assertEquals(store.items.value, reopened.items.value)
        val item = reopened.items.value.single()
        assertEquals(source, item.revisions[1].source)
        assertEquals(2, item.current.version)
        assertNull(item.current.source)
        assertFalse(file.readBytes().toString(Charsets.UTF_8).contains("Purchase request"))
        assertNull(reopened.delete("id", 2))
        assertTrue(store().also { assertTrue(it.load()) }.items.value.isEmpty())
    }

    @Test fun failedEncryptionLeavesMemoryAndDiskUntouchedThenCanRetry() {
        var fail = false
        val storage = store(object : KeyCipher {
            override fun encrypt(plain: ByteArray) = if (fail) error("unavailable") else cipher.encrypt(plain)
            override fun decrypt(data: ByteArray) = cipher.decrypt(data)
        })
        assertNull(storage.save("id", 0, "Original list", "Original content"))
        val before = file.readBytes()
        fail = true
        assertEquals(ChecklistError.SaveFailed, storage.save("id", 1, "Update", "New content"))
        assertEquals(ChecklistError.SaveFailed, storage.delete("id", 1))
        assertArrayEquals(before, file.readBytes())
        assertEquals("Original content", storage.items.value.single().current.body)
        fail = false
        assertNull(storage.save("id", 1, "Update", "New content"))
        assertEquals(2, storage.items.value.single().current.version)
    }

    @Test fun corruptStorageCannotBeOverwrittenAndCanBeReadAfterRecovery() {
        assertNull(store().save("id", 0, "Original list", "Original content"))
        val good = file.readBytes()
        file.writeBytes(byteArrayOf(1, 2, 3))
        val store = store()
        assertFalse(store.load())
        assertEquals(ChecklistError.ReadFailed, store.save("new", 0, "New list", "New content"))
        assertArrayEquals(byteArrayOf(1, 2, 3), file.readBytes())
        file.writeBytes(good)
        assertTrue(store.load())
        assertEquals("Original list", store.items.value.single().current.title)
    }

    @Test fun staleEditorsAndDeletesCannotOverwriteNewerRevisions() {
        val store = store()
        assertNull(store.save("id", 0, "List", "First version"))
        assertNull(store.save("id", 1, "List", "Second version"))
        assertEquals(ChecklistError.Changed, store.save("id", 1, "Stale edit", "Old content"))
        assertEquals(ChecklistError.Changed, store.delete("id", 1))
        assertEquals(ChecklistError.Changed, store.save("id", 0, "Duplicate ID", "Old content"))
        assertEquals("Second version", store.items.value.single().current.body)
        assertNull(store.delete("id", 2))
        assertEquals(ChecklistError.Missing, store.save("id", 2, "After deletion", "Old content"))
    }

    @Test fun boundsAndHistoryLimitKeepTheNewestVersions() {
        val store = store()
        assertEquals(ChecklistError.Blank, store.save("id", 0, " ", "Content"))
        assertEquals(ChecklistError.TooLong, store.save("id", 0, "Title", "x".repeat(SavedChecklistStore.CONTENT_MAX + 1)))
        repeat(12) { assertNull(store.save("id", it, "List", "Version ${it + 1}")) }
        assertEquals((12 downTo 3).toList(), store.items.value.single().revisions.map { it.version })
        assertNull(store.save("id", 12, "List", "Version 12"))
        assertEquals(12, store.items.value.single().current.version)
        repeat(SavedChecklistStore.MAX_LISTS - 1) { assertNull(store.save("other-$it", 0, "Other", "Content")) }
        assertEquals(ChecklistError.Full, store.save("extra", 0, "Other", "Content"))
    }

    @Test fun lineChangesPreserveDuplicatesAndDistinguishReordering() {
        assertEquals(ChecklistChanges(listOf("Quantity: 30"), listOf("Quantity: 20"), false),
            checklistChanges("Quantity: 20\nDelivery: to be confirmed", "Quantity: 30\nDelivery: to be confirmed"))
        assertEquals(listOf("Same"), checklistChanges("Same\nSame", "Same").removed)
        assertTrue(checklistChanges("A\nB", "B\nA").reordered)
        assertEquals(ChecklistChanges(emptyList(), emptyList(), false), checklistChanges("A", "A"))
    }
}

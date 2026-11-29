package com.ganguydhrubo.aira.memory

import com.ganguydhrubo.aira.core.learn.memory.MemoryItem
import com.ganguydhrubo.aira.core.learn.memory.MemoryKind
import com.ganguydhrubo.aira.core.learn.memory.MemorySource
import com.ganguydhrubo.aira.core.learn.memory.MemoryStatus
import com.ganguydhrubo.aira.settings.AesGcmKeyCipher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import javax.crypto.KeyGenerator

class EncryptedMemoryFileTest {
    @get:Rule val tmp = TemporaryFolder()

    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val now = 1_761_200_000_000L
    private fun file(k: javax.crypto.SecretKey = key) = EncryptedMemoryFile(tmp.root, AesGcmKeyCipher { k }) { now }
    private val bin get() = File(tmp.root, "memory/memory.bin")
    private fun memDir() = File(tmp.root, "memory")

    private val items = listOf(
        MemoryItem(
            id = "a", kind = MemoryKind.preference, content = "No coriander in takeout", keywords = listOf("takeout"),
            source = MemorySource(type = "user_said", quote = "From now on no coriander in takeout", conversationId = "c1", atMs = 5L),
            status = MemoryStatus.active, pinned = true, createdAt = 1L, updatedAt = 2L, lastUsedAt = 3L, useCount = 4,
            replaces = "Less coriander in takeout",
        ),
        MemoryItem(
            id = "b", kind = MemoryKind.procedure, content = "Compare prices before ordering takeout", keywords = emptyList(),
            source = MemorySource(type = "manual", atMs = 6L), status = MemoryStatus.pending, createdAt = 7L, updatedAt = 7L,
        ),
    )

    private fun brokenFiles() = memDir().listFiles { f -> f.name.startsWith("memory.bin.broken-") }.orEmpty().toList()

    @Test fun roundTrip() {
        assertEquals(emptyList<MemoryItem>(), file().load()) // No file = empty, not counted as broken
        file().save(items)
        val f = file()
        assertEquals(items, f.load())
        assertNull(f.brokenNotice.value)
    }

    @Test fun fileHasNoPlaintext() {
        file().save(items)
        val bytes = bin.readBytes()
        val needle = "coriander".toByteArray(Charsets.UTF_8)
        assertFalse(bytes.indices.any { i -> i + needle.size <= bytes.size && needle.indices.all { bytes[i + it] == needle[it] } })
    }

    @Test fun undecryptableMovedAsideNotOverwritten() {
        file().save(items)
        val original = bin.readBytes()
        val other = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val f = file(other)
        assertEquals(emptyList<MemoryItem>(), f.load())
        val broken = brokenFiles().single()
        val stamp = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(now)
        assertEquals("memory.bin.broken-$stamp", broken.name)
        assertArrayEquals(original, broken.readBytes())
        assertFalse(bin.exists())
        assertEquals(broken.name, f.brokenNotice.value)
        // Later writes do not touch the file kept aside
        f.save(items.take(1))
        assertArrayEquals(original, broken.readBytes())
        assertEquals(items.take(1), file(other).load())
    }

    @Test fun transientKeystoreErrorRethrownFileKept() {
        file().save(items)
        val original = bin.readBytes()
        val busy = object : com.ganguydhrubo.aira.settings.KeyCipher {
            override fun encrypt(plain: ByteArray) = throw java.security.KeyStoreException("busy")
            override fun decrypt(data: ByteArray) = throw java.security.KeyStoreException("busy")
        }
        val f = EncryptedMemoryFile(tmp.root, busy) { now }
        assertTrue(runCatching { f.load() }.exceptionOrNull() is java.security.KeyStoreException)
        assertTrue(brokenFiles().isEmpty())
        assertArrayEquals(original, bin.readBytes())
        assertNull(f.brokenNotice.value)
        assertEquals(items, file().load())
    }

    @Test fun corruptJsonMovedAside() {
        memDir().mkdirs()
        val garbage = AesGcmKeyCipher { key }.encrypt("{not json".toByteArray())
        bin.writeBytes(garbage)
        val f = file()
        assertEquals(emptyList<MemoryItem>(), f.load())
        assertNotNull(f.brokenNotice.value)
        assertArrayEquals(garbage, brokenFiles().single().readBytes())
    }

    @Test fun atomicWriteLeavesNoTmp() {
        val f = file()
        f.save(items)
        f.save(items.take(1))
        assertEquals(listOf("memory.bin"), memDir().list()!!.toList())
        assertEquals(items.take(1), file().load())
    }

    @Test fun wipeRemovesFile() {
        file().save(items)
        file(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()).load() // Produces one kept aside
        file().save(items)
        val f = file()
        f.wipe()
        assertTrue(memDir().list().orEmpty().isEmpty())
        assertNull(f.brokenNotice.value)
        assertEquals(emptyList<MemoryItem>(), file().load())
    }
}

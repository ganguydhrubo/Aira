package com.ganguydhrubo.aira.memory

import com.ganguydhrubo.aira.core.learn.memory.TaskMemory
import com.ganguydhrubo.aira.core.learn.memory.TaskMemoryStep
import com.ganguydhrubo.aira.settings.AesGcmKeyCipher
import com.ganguydhrubo.aira.settings.KeyCipher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator

class TaskMemoryFileTest {
    @get:Rule val tmp = TemporaryFolder()

    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val now = 1_761_200_000_000L
    private fun file(k: javax.crypto.SecretKey = key) = TaskMemoryFile(tmp.root, AesGcmKeyCipher { k }) { now }
    private val bin get() = File(tmp.root, "task_memory/task_memory.bin")
    private fun memDir() = File(tmp.root, "task_memory")

    private val items = listOf(
        TaskMemory("a", "Buy medicine for Mum", "Order placed", listOf("com.taobao"), listOf("example.com"), 1L, listOf(TaskMemoryStep(2L, "Open", "Pharmacy home page"))),
        TaskMemory("b", "Book a hotel", "Not done", emptyList(), emptyList(), 3L, emptyList()),
    )

    private fun brokenFiles() = memDir().listFiles { f -> f.name.startsWith("task_memory.bin.broken-") }.orEmpty().toList()

    @Test fun roundTrip() {
        assertEquals(emptyList<TaskMemory>(), file().load()) // No file = empty, not counted as broken
        file().save(items)
        assertEquals(items, file().load())
    }

    @Test fun fileHasNoPlaintext() {
        file().save(items)
        val bytes = bin.readBytes()
        val needle = "medicine".toByteArray(Charsets.UTF_8)
        assertFalse(bytes.indices.any { i -> i + needle.size <= bytes.size && needle.indices.all { bytes[i + it] == needle[it] } })
    }

    @Test fun undecryptableMovedAsideNotOverwritten() {
        file().save(items)
        val original = bin.readBytes()
        val other = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val f = file(other)
        assertEquals(emptyList<TaskMemory>(), f.load())
        val broken = brokenFiles().single()
        val stamp = java.text.SimpleDateFormat("yyyyMMddHHmmss", java.util.Locale.US).format(now)
        assertEquals("task_memory.bin.broken-$stamp", broken.name)
        assertArrayEquals(original, broken.readBytes())
        assertFalse(bin.exists())
        // Later writes do not touch the file kept aside
        f.save(items.take(1))
        assertArrayEquals(original, broken.readBytes())
        assertEquals(items.take(1), file(other).load())
    }

    @Test fun transientKeystoreErrorRethrownFileKept() {
        file().save(items)
        val original = bin.readBytes()
        val busy = object : KeyCipher {
            override fun encrypt(plain: ByteArray) = throw java.security.KeyStoreException("busy")
            override fun decrypt(data: ByteArray) = throw java.security.KeyStoreException("busy")
        }
        val f = TaskMemoryFile(tmp.root, busy) { now }
        assertTrue(runCatching { f.load() }.exceptionOrNull() is java.security.KeyStoreException)
        assertTrue(brokenFiles().isEmpty())
        assertArrayEquals(original, bin.readBytes())
        assertEquals(items, file().load())
    }

    @Test fun wipeRemovesFiles() {
        file().save(items)
        file(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()).load() // Produces one kept aside
        file().save(items)
        val f = file()
        f.wipe()
        assertTrue(memDir().list().orEmpty().isEmpty())
        assertEquals(emptyList<TaskMemory>(), file().load())
    }
}

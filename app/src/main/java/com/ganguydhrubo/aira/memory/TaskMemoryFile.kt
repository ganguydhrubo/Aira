package com.ganguydhrubo.aira.memory

import android.security.keystore.UserNotAuthenticatedException
import com.ganguydhrubo.aira.core.learn.memory.TaskMemory
import com.ganguydhrubo.aira.core.learn.memory.TaskMemoryPersistence
import com.ganguydhrubo.aira.settings.KeyCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStoreException
import java.security.ProviderException
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * The cross-session task summary is encrypted into `task_memory/task_memory.bin` (AES-GCM, the key is given by the caller, in production `KeystoreKeyCipher("aira-memory")`).
 * Same approach as the memory file: write a temporary file then rename atomically; if it cannot be decrypted (key lost) or the content is broken, do not overwrite, rename and keep it aside, and start from empty.
 * This is an experience cache written by the machine; when broken it silently starts from empty, with no hint shown.
 */
class TaskMemoryFile(
    dir: File,
    private val cipher: KeyCipher,
    private val clock: () -> Long,
) : TaskMemoryPersistence {
    private val memDir = File(dir, "task_memory")
    private val file = File(memDir, FILE)
    private val tmp = File(memDir, "$FILE.tmp")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(TaskMemory.serializer())

    @Synchronized
    override fun load(): List<TaskMemory> {
        if (!file.exists()) return emptyList()
        val bytes = file.readBytes()
        return try {
            json.decodeFromString(serializer, cipher.decrypt(bytes).toString(Charsets.UTF_8))
        } catch (e: Exception) {
            // The keystore being briefly unavailable does not mean the file is broken: throw, read again next time, and never keep it aside
            if (e is UserNotAuthenticatedException || e is KeyStoreException || e is ProviderException) throw e
            moveAside()
            emptyList()
        }
    }

    @Synchronized
    override fun save(items: List<TaskMemory>) {
        memDir.mkdirs()
        val bytes = cipher.encrypt(json.encodeToString(serializer, items).toByteArray(Charsets.UTF_8))
        FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** "Clear all": delete the task summary file (including the broken file kept aside). Recreating the key is done by the caller after deleting the alias. */
    @Synchronized
    fun wipe() {
        memDir.listFiles()?.forEach { it.delete() }
    }

    private fun moveAside() {
        val stamp = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(clock())
        var target = File(memDir, "$FILE.broken-$stamp")
        var n = 1
        while (target.exists()) target = File(memDir, "$FILE.broken-$stamp-${n++}")
        Files.move(file.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        const val FILE = "task_memory.bin"
    }
}

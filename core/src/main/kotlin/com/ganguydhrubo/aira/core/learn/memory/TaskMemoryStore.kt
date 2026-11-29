package com.ganguydhrubo.aira.core.learn.memory

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Whole-file read/write; encrypted persistence is implemented by the app layer. */
interface TaskMemoryPersistence {
    fun load(): List<TaskMemory>
    fun save(items: List<TaskMemory>)
}

/**
 * The only write entry for cross-session task summaries. Like [MemoryStore]: all write methods share one lock and writes from parallel tasks are serialised;
 * the disk is read and decrypted before writing, and nothing is written when it cannot be read (keystore temporarily unavailable), so the real file is not overwritten with an empty list; the oldest is dropped over the limit.
 * These summaries are an experience cache written by machine, without the sensitive filter, pending approval and undo that real memories have.
 */
class TaskMemoryStore(
    private val persistence: TaskMemoryPersistence,
    val clock: () -> Long,
    private val ids: () -> String,
    val limit: Int = 200,
) {
    private val lock = Any()
    @Volatile private var loaded = false
    private val _items = MutableStateFlow(tryLoad() ?: emptyList())
    val items: StateFlow<List<TaskMemory>> = _items.asStateFlow()

    /** Whether the file was read this time; when false all writes are rejected, try again next time. */
    val available: Boolean get() = loaded

    fun reloadIfNeeded(): Boolean = synchronized(lock) {
        if (loaded) return true
        val got = tryLoad() ?: return false
        _items.value = got
        true
    }

    private fun tryLoad(): List<TaskMemory>? = try {
        persistence.load().also { loaded = true }
    } catch (e: Exception) {
        null
    }

    /** Writes one summary; returns false when unreadable, on a duplicate id or when the disk write fails (callers do not depend on it succeeding). */
    fun add(task: TaskMemory): Boolean = synchronized(lock) {
        if (!reloadIfNeeded()) return false
        if (_items.value.any { it.id == task.id }) return false
        commit((_items.value + task).sortedBy { it.createdAt }.takeLast(limit))
        true
    }

    fun forget(id: String): Boolean = synchronized(lock) {
        if (!reloadIfNeeded()) return false
        if (_items.value.none { it.id == id }) return false
        commit(_items.value.filter { it.id != id })
        true
    }

    /** The user wants everything cleared: an unreadable original file is also overwritten with an empty list. */
    fun clearAll(): Unit = synchronized(lock) {
        loaded = true
        commit(emptyList())
    }

    private fun commit(next: List<TaskMemory>) {
        check(loaded) { "task memory not loaded" }
        persistence.save(next)
        _items.value = next
    }
}

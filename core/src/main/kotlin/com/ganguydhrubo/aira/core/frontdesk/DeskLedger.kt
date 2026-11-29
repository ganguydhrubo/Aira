package com.ganguydhrubo.aira.core.frontdesk

/** A task the front desk dispatched: [words] is the user's original words when it was dispatched, [at] is the time of dispatch. */
data class DeskTaskEntry(val taskId: String, val title: String, val words: String, val at: Long)

/** The tasks the front desk dispatched in this conversation, in order of dispatch; it is consulted to prevent duplicate dispatch and to check task ids. Thread-safe. */
class DeskLedger {
    /** Each one with its dedup key (which one the front desk means; by default the original words). */
    private val entries = mutableListOf<Pair<DeskTaskEntry, String>>()

    @Synchronized
    fun add(entry: DeskTaskEntry, asked: String = entry.words) {
        entries += entry to asked.trim()
    }

    @Synchronized
    fun all(): List<DeskTaskEntry> = entries.map { it.first }

    @Synchronized
    fun get(taskId: String): DeskTaskEntry? = entries.firstOrNull { it.first.taskId == taskId }?.first

    /** The latest one dispatched at or after [since] with the same dedup key (ignoring leading and trailing whitespace); null if none. */
    @Synchronized
    fun find(asked: String, since: Long): DeskTaskEntry? {
        val key = asked.trim()
        return entries.lastOrNull { (entry, k) -> entry.at >= since && k == key }?.first
    }
}

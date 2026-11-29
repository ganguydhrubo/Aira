package com.ganguydhrubo.aira.core.run

/** Minimal persisted record of run state. After a run is interrupted it only tells the user and allows a rerun; it does not resume from mid-screen. */
data class StoredRun(
    val id: RunId,
    val threadId: String,
    val goal: String,
    val phase: RunPhase,
    val reply: String? = null,
    val deliveryId: String? = null,
    val roundInProgress: Boolean = false,
    val triggerWindowKey: String? = null,
    val runSucceeded: Boolean? = null,
    /** Reply address and inbound id of a non-local task; old records without it are still restored as local tasks. */
    val channelPeer: ChannelPeer? = null,
    val channelMessageId: String? = null,
    /** The words as given, shown to people and recorded in the conversation; for a condition-check run [goal] is the generated check goal, and this stores the user's original condition text. */
    val userText: String? = null,
    /** Id of the persistent queue item; used on restore to prevent a run already registered from being queued and executed again. */
    val followUpId: String? = null,
    /** Id of the detailed run record; after a process interruption it is only read to produce the explanation, not used to replay tool calls. */
    val recordId: String? = null,
)

interface RunStore {
    fun save(record: StoredRun)
    fun get(id: RunId): StoredRun?
    fun all(): List<StoredRun>

    /** On restart, mark each as interrupted; tool calls must not silently be run again. [live] holds runs still running now; leave them alone. */
    fun interruptUnfinished(live: Set<RunId> = emptySet()): List<StoredRun> {
        val interrupted = all().filter { it.phase != RunPhase.Ended && it.phase != RunPhase.Interrupted && it.id !in live }
        interrupted.forEach { save(it.copy(phase = RunPhase.Interrupted)) }
        return interrupted
    }
}

class MemoryRunStore : RunStore {
    private val records = linkedMapOf<RunId, StoredRun>()
    @Synchronized override fun save(record: StoredRun) { records[record.id] = record }
    @Synchronized override fun get(id: RunId): StoredRun? = records[id]
    @Synchronized override fun all(): List<StoredRun> = records.values.toList()
}

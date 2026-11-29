package com.ganguydhrubo.aira.chat

/**
 * Auto-archive: conversations with no new messages for too long are moved into the archive (like manual archiving, they can be restored from the archive view at any time).
 * Off by default; the number of days is chosen under Settings > My data > Auto-archive conversations.
 */
object AutoArchive {
    /** The selectable "archive after this many days without new messages" values; 0 means off. */
    val DAYS = listOf(0, 7, 30, 90, 180)

    /** How long without new messages counts as "too long": counted from the moment [days] days ago. */
    fun cutoff(days: Int, now: Long): Long = now - days * DAY_MS

    /**
     * Picks from [all] the ones to archive this time: not yet archived, not pinned, last changed before [cutoff],
     * and not recently un-archived by hand (a conversation restored by hand counts as quiet again only if it was restored before [cutoff]).
     * Ones in [keep] are left alone (running tasks, the conversation the user is looking at right now).
     */
    fun candidates(all: List<ConversationSummary>, cutoff: Long, keep: Set<String> = emptySet()): List<String> =
        all.asSequence()
            .filter { it.archivedAt == null && it.pinnedAt == null }
            .filter { it.updatedAt < cutoff }
            .filter { it.restoredAt == null || it.restoredAt < cutoff }
            .filter { it.id !in keep }
            .map { it.id }
            .toList()

    /**
     * Runs once according to settings and returns how many were archived. Judged by message time; old records without a time fall back to file time;
     * if a new turn is written in later, it is un-archived automatically, as with manual archiving (see [ConversationStore.append]).
     */
    fun run(
        store: ConversationStore,
        days: Int,
        running: Collection<String> = emptyList(),
        currentId: String? = null,
        now: Long = System.currentTimeMillis(),
        isRunning: (String) -> Boolean = { false },
    ): Int {
        if (days <= 0) return 0
        val keep = running.toSet() + listOfNotNull(currentId)
        val cutoff = cutoff(days, now)
        return store.autoArchiveCandidates().asSequence()
            .filter { it.id !in keep }
            .count { store.archiveIfStillEligible(it, cutoff, at = now, isRunning = isRunning) }
    }

    private const val DAY_MS = 24L * 60 * 60 * 1000
}

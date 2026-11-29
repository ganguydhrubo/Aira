package com.ganguydhrubo.aira.core.learn.memory

import com.ganguydhrubo.aira.core.agent.TokenEstimate

/** [message] is null when there is no memory to include this time; [usedIds] are the entries actually listed in the block, in list order. */
data class MemoryBlock(val message: String?, val usedIds: List<String>)

/**
 * The memory block for each task: placed as a user message after the conversation context and before the task text.
 *
 * Two ways to supply it:
 * - [Mode.Relevant]: pinned entries + search results above the threshold (approved procedures listed separately and capped); total length is bounded by [MAX_TOKENS]. The old way for large memories.
 * - [Mode.Full]: every entry, none dropped (procedures still bounded by [MAX_PROCEDURES]); total length is bounded by [FULL_MAX_TOKENS].
 *
 * The product default is [Mode.Auto]: if all memories together stay within [FULL_MAX_TOKENS] they are injected in full (procedures too); only above that does it fall back to search.
 * Memories are few to begin with (dozens of entries, a few thousand characters) while today's models have contexts of hundreds of thousands of tokens; full injection misses nothing,
 * and its prefix stays fixed, so with a context-cache hit it is cheaper than a different search result every time.
 * But once memories grow to tens of thousands of characters, stuffing them all in would use up the context, so search stays as a fallback.
 */
object MemoryContext {
    const val MAX_TOKENS = 800
    /** Total cap for full injection; above it, fall back to search (see [Mode.Auto]). */
    const val FULL_MAX_TOKENS = 4_000
    const val MAX_PINNED = 5
    const val MAX_RELEVANT = 8
    const val MAX_PROCEDURES = 3
    const val MIN_SCORE = 0.5

    /** [Relevant]: only pinned and retrieved entries; [Full]: everything (oldest dropped when over budget); [Auto]: full when it fits, otherwise fall back to [Relevant]. */
    enum class Mode { Relevant, Full, Auto }

    private const val FACTS_HEADER = "Memories about the user (things the user told you; may be out of date; when they conflict with what the user says now, follow what they say now):"
    const val INFERRED = "inferred"
    private const val INFERRED_MARK = " (your own earlier inference, saved at the user's request; the user did not say this)"
    private const val PROCEDURES_HEADER = "Ways of doing things the user approved (when they conflict with what the user says now, follow what they say now):"

    /**
     * [rewrite]: replaces old tool names mentioned in procedures with the current ones (see LegacyNames.rewrite); unchanged by default.
     * [mode] defaults to the old search behaviour; the product path (AgentLoop) passes [Mode.Auto] explicitly.
     */
    fun build(
        items: List<MemoryItem>,
        goal: String,
        lastUserTurn: String?,
        rewrite: (String) -> String = { it },
        mode: Mode = Mode.Relevant,
    ): MemoryBlock {
        val active = items.filter { it.status == MemoryStatus.active }
        if (active.isEmpty()) return MemoryBlock(null, emptyList())
        if (mode == Mode.Full) full(active, rewrite)?.let { return it }
        // Auto: if everything fits, give every entry; if not (memories already many), fall back to search rather than forcing tens of thousands of characters into the context
        if (mode == Mode.Auto) fullIfFits(active, rewrite)?.let { return it }

        val query = listOfNotNull(goal, lastUserTurn).joinToString("\n")
        val ranked = MemoryIndex(active).search(query, limit = active.size)
        val score = ranked.associate { it.first.id to it.second }

        // The procedure cap counts pinned ones too
        var procedures = 0
        fun procedureFits(m: MemoryItem) = m.kind != MemoryKind.procedure || procedures < MAX_PROCEDURES

        val pinned = mutableListOf<MemoryItem>()
        for (m in active.filter { it.pinned }
            .sortedWith(compareByDescending<MemoryItem> { score[it.id] ?: 0.0 }.thenByDescending { it.updatedAt })) {
            if (pinned.size == MAX_PINNED) break
            if (!procedureFits(m)) continue
            if (m.kind == MemoryKind.procedure) procedures++
            pinned += m
        }
        val relevant = mutableListOf<MemoryItem>()
        for ((item, s) in ranked) {
            if (s < MIN_SCORE || relevant.size == MAX_RELEVANT) break
            if (item.pinned || !procedureFits(item)) continue
            if (item.kind == MemoryKind.procedure) procedures++
            relevant += item
        }

        // Retention priority from high to low: pinned (by score) first, then relevant (by score); when too long, drop from the end
        val keep = (pinned + relevant).toMutableList()
        while (keep.isNotEmpty()) {
            val (message, ids) = render(keep, rewrite)
            if (TokenEstimate.of(message) <= MAX_TOKENS) return MemoryBlock(message, ids)
            keep.removeAt(keep.lastIndex)
        }
        return MemoryBlock(null, emptyList())
    }

    /**
     * Full: pinned first, the rest by update time descending; at most [MAX_PROCEDURES] procedures.
     * Over [FULL_MAX_TOKENS], the oldest ordinary entries are dropped first, then procedures; if everything is dropped and it is still over, returns null (handed to search).
     */
    private fun full(active: List<MemoryItem>, rewrite: (String) -> String): MemoryBlock? {
        val (allFacts, allProcedures) = ordered(active)
        val facts = allFacts.toMutableList()
        val procedures = allProcedures.toMutableList()
        while (facts.isNotEmpty() || procedures.isNotEmpty()) {
            val (message, ids) = render(facts + procedures, rewrite)
            if (TokenEstimate.of(message) <= FULL_MAX_TOKENS) return MemoryBlock(message, ids)
            if (facts.isNotEmpty()) facts.removeAt(facts.lastIndex) else procedures.removeAt(procedures.lastIndex)
        }
        return null
    }

    /**
     * Only goes full if it fits; if not, returns null and the caller falls back to search.
     * Procedures are not dropped either: cutting to the latest few by update time would lose the one relevant to this task (truncation is done only in search, by relevance).
     */
    private fun fullIfFits(active: List<MemoryItem>, rewrite: (String) -> String): MemoryBlock? {
        val (facts, procedures) = ordered(active, maxProcedures = Int.MAX_VALUE)
        val (message, ids) = render(facts + procedures, rewrite)
        return if (TokenEstimate.of(message) <= FULL_MAX_TOKENS) MemoryBlock(message, ids) else null
    }

    private fun ordered(active: List<MemoryItem>, maxProcedures: Int = MAX_PROCEDURES): Pair<List<MemoryItem>, List<MemoryItem>> {
        val sorted = active.sortedWith(compareByDescending<MemoryItem> { it.pinned }.thenByDescending { it.updatedAt })
        return sorted.filter { it.kind != MemoryKind.procedure } to
            sorted.filter { it.kind == MemoryKind.procedure }.take(maxProcedures)
    }

    private fun render(items: List<MemoryItem>, rewrite: (String) -> String): Pair<String, List<String>> {
        val (procedures, facts) = items.partition { it.kind == MemoryKind.procedure }
        val sections = listOf(FACTS_HEADER to facts, PROCEDURES_HEADER to procedures).filter { it.second.isNotEmpty() }
        val message = sections.joinToString("\n\n") { (header, list) ->
            header + "\n" + list.withIndex().joinToString("\n") { (i, m) ->
                "${i + 1}. ${if (m.kind == MemoryKind.procedure) rewrite(m.content) else m.content}" +
                // The entries Aira inferred itself were not said by the user: this section's heading says "what the user told you", so mark them one by one
                    if (m.source.type == INFERRED) INFERRED_MARK else ""
            }
        }
        return message to (facts + procedures).map { it.id }
    }
}

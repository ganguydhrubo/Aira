package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role

/**
 * A deterministic fallback after compaction: the user's original words (including interjections) and the fixed knowledge/skill rules must not lose a single entry.
 * Comparison ignores the runtime state (folding removes it, and the message still counts as present); one that is really gone is put back in its position in the full history, not appended at the end.
 */
internal object ContextRecovery {
    fun ensure(full: List<Message>, compressed: List<Message>): List<Message> {
        val userCounts = compressed.filter { it.author == Author.User }.groupingBy(::userKey).eachCount().toMutableMap()
        val ruleCounts = compressed.mapNotNull(::ruleKey).groupingBy { it }.eachCount().toMutableMap()
        fun <K> MutableMap<K, Int>.take(key: K): Boolean {
            val left = this[key] ?: 0
            if (left > 0) this[key] = left - 1
            return left > 0
        }
        val missing = full.indices.filter { i ->
            val m = full[i]
            if (m.author == Author.User) !userCounts.take(userKey(m)) else ruleKey(m)?.let { !ruleCounts.take(it) } ?: false
        }
        if (missing.isEmpty()) return compressed
        val origins = origins(full, compressed)
        val out = compressed.toMutableList()
        val at = origins.toMutableList<Int?>()
        for (i in missing) {
            // Put before the first message that comes from it; not wedged between a call and its result
            var pos = at.indexOfFirst { it != null && it > i }.let { if (it < 0) out.size else it }
            while (pos < out.size && out[pos].role == Role.Tool) pos++
            out.add(pos, ContextBuilder.withoutRuntimeState(full[i]))
            at.add(pos, i)
        }
        return out
    }

    /** Which message in the full history each message after compaction comes from (recognised by call id or as it is; newly written ones such as the summary are null). */
    private fun origins(full: List<Message>, compressed: List<Message>): List<Int?> {
        val byId = HashMap<String, Int>()
        val byKey = HashMap<Message, ArrayDeque<Int>>()
        full.forEachIndexed { i, m ->
            ids(m).forEach { byId.putIfAbsent(it, i) }
            byKey.getOrPut(userKey(m)) { ArrayDeque() }.addLast(i)
        }
        return compressed.map { m -> ids(m).firstNotNullOfOrNull(byId::get) ?: byKey[userKey(m)]?.removeFirstOrNull() }
    }

    private fun ids(m: Message): List<String> = m.parts.mapNotNull {
        when (it) {
            is Part.ToolCall -> it.id
            is Part.ToolResult -> it.callId
            else -> null
        }
    }

    private fun userKey(m: Message): Message = ContextBuilder.withoutRuntimeState(m)

    private fun ruleKey(message: Message): Pair<ContextKind, String?>? =
        ContextBuilder.kindOf(message)?.takeIf { it.pinned }?.let { it to ContextBuilder.sourceOf(message) }
}

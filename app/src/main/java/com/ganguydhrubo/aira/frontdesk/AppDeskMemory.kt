package com.ganguydhrubo.aira.frontdesk

import com.ganguydhrubo.aira.core.learn.memory.MemoryIndex
import com.ganguydhrubo.aira.core.learn.memory.MemoryItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

/** At most this many characters of related memory in total go into the front desk's context. */
const val DESK_MEMORY_MAX_CHARS = 1_500

/** At most this many related memories are taken for each utterance. */
private const val DESK_MEMORY_ITEMS = 5

/** One memory lookup waits at most this long; if reading the memory file hangs, only this part is missing and the front desk keeps talking as usual. */
const val DESK_MEMORY_TIMEOUT_MS = 3_000L

/**
 * Related memory for each of the user's utterances at the front desk: when the master memory switch ([enabled]) is on, it is retrieved by this utterance, one entry per line, total length at most [DESK_MEMORY_MAX_CHARS];
 * null when the switch is off, nothing was found, or it was not read within [timeoutMs]. Reads only this device's memory and does not use the network.
 */
class AppDeskMemory(
    private val enabled: () -> Boolean,
    private val items: () -> List<MemoryItem>,
    private val timeoutMs: Long = DESK_MEMORY_TIMEOUT_MS,
) {
    suspend fun recall(text: String): String? {
        if (!enabled()) return null
        return withTimeoutOrNull(timeoutMs) {
            runInterruptible(Dispatchers.IO) { render(MemoryIndex(items()).search(text, DESK_MEMORY_ITEMS).map { it.first }) }
        }
    }

    private fun render(found: List<MemoryItem>): String? {
        val out = StringBuilder()
        for (item in found) {
            val line = "- " + item.content
            val next = if (out.isEmpty()) line else "\n$line"
            if (out.length + next.length > DESK_MEMORY_MAX_CHARS) {
                // If the first one is already too long it is shortened and put in; the others are left out if they do not fit.
                if (out.isEmpty()) out.append(line.takeWhole(DESK_MEMORY_MAX_CHARS))
                break
            }
            out.append(next)
        }
        return out.toString().ifBlank { null }
    }
}

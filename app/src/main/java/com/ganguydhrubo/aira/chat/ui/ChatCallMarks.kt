package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.chat.ConversationCall

/**
 * The few lines of small light text for voice calls on the chat page: what is said in the call is laid out turn by turn in the conversation as usual, with one line before and one after, "Voice call · 9:41" and "Call ended · 3:12";
 * a call where nothing was said takes only one line, "Voice call · 0:05 · No one spoke", placed in the conversation by connect time.
 */
internal sealed interface CallMark {
    val call: ConversationCall
    /** The line before the first turn spoken in the call; a call still in progress, or one where nothing was said but has not hung up yet, also gets this line. */
    data class Start(override val call: ConversationCall) : CallMark
    /** The line after the last turn spoken in the call. */
    data class End(override val call: ConversationCall) : CallMark
    /** Hung up without anything being said: only this one line. */
    data class Silent(override val call: ConversationCall) : CallMark
}

/** The key of this line in the list. The start line (and the no-speech line) uses [callStartKey], and jumping over from the call history jumps to it. */
internal val CallMark.key: String
    get() = when (this) {
        is CallMark.End -> "call-end-${call.id}"
        else -> callStartKey(call.id)
    }

internal fun callStartKey(callId: String) = "call-$callId"

/** The call lines to insert before each turn ([before], by turn index), and the ones placed after all turns ([tail]). */
internal class CallMarks(private val before: Map<Int, List<CallMark>>, val tail: List<CallMark>) {
    fun before(index: Int): List<CallMark> = before[index].orEmpty()
    fun isEmpty() = before.isEmpty() && tail.isEmpty()

    companion object {
        val None = CallMarks(emptyMap(), emptyList())
    }
}

/**
 * Lays out call lines from the saved turns ([Exchange.callId], [Exchange.atMs]) and the call records.
 * - A call with turns: a start line before the first turn and an end line after the last (no end is drawn if it has not hung up); even if the call record is lost the start is still drawn, with the time taken from the first turn.
 * - A call with no turns: placed before the first turn saved after it connected; if no turn is saved after it, it goes last.
 */
internal fun callMarks(exchanges: List<Exchange>, calls: List<ConversationCall>): CallMarks {
    if (calls.isEmpty() && exchanges.none { it.callId != null }) return CallMarks.None
    val byId = calls.associateBy { it.id }
    // (which turn it goes before, sort time, line); an index equal to the number of turns means it goes last
    val placed = mutableListOf<Triple<Int, Long, CallMark>>()
    val segments = exchanges.withIndex().filter { it.value.callId != null }.groupBy { it.value.callId!! }
    segments.forEach { (id, rows) ->
        val first = rows.first().index
        val last = rows.last().index
        val call = byId[id] ?: ConversationCall(id, rows.first().value.atMs ?: 0L)
        placed += Triple(first, call.startMs, CallMark.Start(call))
        call.endMs?.let { placed += Triple(last + 1, it, CallMark.End(call)) }
    }
    calls.filter { it.id !in segments }.forEach { call ->
        val at = exchanges.indexOfFirst { ex -> ex.atMs.let { it == null || it > call.startMs } }.let { if (it < 0) exchanges.size else it }
        placed += Triple(at, call.startMs, if (call.endMs == null) CallMark.Start(call) else CallMark.Silent(call))
    }
    val sorted = placed.sortedWith(compareBy({ it.first }, { it.second }))
    val before = sorted.filter { it.first < exchanges.size }.groupBy({ it.first }, { it.third })
    return CallMarks(before, sorted.filter { it.first >= exchanges.size }.map { it.third })
}

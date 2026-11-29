package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.chat.ConversationCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatCallMarksTest {
    private fun turn(at: Long, callId: String? = null) =
        Exchange("Q $at", emptyList(), ExchangeStatus.Done("A $at", null), live = false, callId = callId, atMs = at)

    private fun List<CallMark>.keys() = map { it.key }

    @Test
    fun `the turns of a call get a start line before and an end line after`() {
        val call = ConversationCall("a", 150L, 400L, ConversationCall.END_HANGUP, spoke = true)
        val list = listOf(turn(100), turn(200, "a"), turn(300, "a"), turn(500))
        val marks = callMarks(list, listOf(call))
        assertEquals(listOf("call-a"), marks.before(1).keys())
        assertTrue(marks.before(2).isEmpty())
        assertEquals("The end line goes after the last turn of the call", listOf("call-end-a"), marks.before(3).keys())
        assertTrue(marks.tail.isEmpty())
    }

    @Test
    fun `an ongoing call draws no end, and when the call is last the end line is at the tail`() {
        val list = listOf(turn(100), turn(200, "a"))
        val live = callMarks(list, listOf(ConversationCall("a", 150L)))
        assertEquals(listOf("call-a"), live.before(1).keys())
        assertTrue(live.tail.isEmpty())
        val ended = callMarks(list, listOf(ConversationCall("a", 150L, 300L, spoke = true)))
        assertEquals(listOf("call-end-a"), ended.tail.keys())
    }

    @Test
    fun `a call with no speech is placed in the conversation by connect time, and goes last if no turns follow`() {
        val list = listOf(turn(100), turn(300))
        val silent = ConversationCall("s", 200L, 205L)
        val marks = callMarks(list, listOf(silent))
        assertEquals(listOf(CallMark.Silent(silent)), marks.before(1))
        val late = ConversationCall("t", 400L, 405L)
        assertEquals(listOf(CallMark.Silent(late)), callMarks(list, listOf(late)).tail)
        val ongoing = ConversationCall("u", 400L)
        assertEquals("An empty call not hung up yet is drawn as a start", listOf(CallMark.Start(ongoing)), callMarks(list, listOf(ongoing)).tail)
    }

    @Test
    fun `a lost call record still draws a start, with the time taken from the first turn`() {
        val marks = callMarks(listOf(turn(100), turn(200, "x")), emptyList())
        val start = marks.before(1).single()
        assertTrue(start is CallMark.Start)
        assertEquals(200L, start.call.startMs)
    }

    @Test
    fun `nothing is drawn when there are no calls`() {
        assertTrue(callMarks(listOf(turn(100)), emptyList()).isEmpty())
    }

    @Test
    fun `call lines enter the list keys, and jumping to a call lands on the start line`() {
        val call = ConversationCall("a", 150L, 400L, spoke = true)
        val list = listOf(turn(100), turn(200, "a"))
        val marks = callMarks(list, listOf(call))
        val keys = chatItemKeys(list, kept = null, phoneSetupRow = null, hasBlocked = false, calls = marks)
        val start = keys.indexOf("call-a")
        assertTrue(start > keys.indexOf("u0") && start < keys.indexOf("u1"))
        assertEquals("call-end-a", keys.last())
        assertEquals("call-a", chatTargetKey(list, ChatTarget.Call("a")))
        assertEquals(keys.size, chatItemCount(list, kept = null, phoneSetupRow = null, hasBlocked = false, calls = marks))
    }

    @Test
    fun `only one call with no speech does not show an empty conversation`() {
        val marks = callMarks(emptyList(), listOf(ConversationCall("s", 1L, 5L)))
        val keys = chatItemKeys(emptyList(), kept = null, phoneSetupRow = null, hasBlocked = false, calls = marks)
        assertEquals(listOf("call-s"), keys)
    }
}

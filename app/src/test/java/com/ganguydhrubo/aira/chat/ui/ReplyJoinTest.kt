package com.ganguydhrubo.aira.chat.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyJoinTest {
    private val noCalls = CallMarks(emptyMap(), emptyList())

    private fun desk(goal: String, reply: String) =
        Exchange(goal, emptyList(), ExchangeStatus.Done(reply, null), live = false, deskReply = reply)

    @Test
    fun followUpReplyWithoutUserWordsJoinsThePreviousOne() {
        val list = listOf(desk("Q", "First"), desk("", "Second"), desk("", "Third"))
        assertFalse(replyJoinsAbove(list, 0, noCalls))
        assertTrue(replyJoinsAbove(list, 1, noCalls))
        assertTrue(replyJoinsAbove(list, 2, noCalls))
        assertFalse(replyJoinsAbove(list, 3, noCalls))
    }

    @Test
    fun userWordsBreakTheGroup() {
        val list = listOf(desk("Q", "A"), desk("Q again", "A again"), desk("", "And then"))
        assertFalse(replyJoinsAbove(list, 1, noCalls))
        assertTrue(replyJoinsAbove(list, 2, noCalls))
    }
}

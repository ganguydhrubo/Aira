package com.ganguydhrubo.aira.calls

import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.frontdesk.DeskNotifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnerQuestionsTest {
    private val written = mutableListOf<Pair<String, Turn>>()
    private val questions = OwnerQuestions(
        write = { id, turn -> written += id to turn },
        askedLine = { question, notified -> "Asked: $question" + if (notified) "" else " (notifications off)" },
        answeredLine = { "Passed on" },
        withdrawnLine = { "Withdrawn" },
    )

    @Test fun theQuestionLandsInTheOwnersConversation() {
        questions.open("chat-1", "can it move to Sunday", notified = true) {}
        val (id, turn) = written.single()
        assertEquals("chat-1", id)
        assertEquals("", turn.userText)
        assertEquals("Asked: can it move to Sunday", turn.outcome)
        assertEquals(DeskNotifier.STATUS, turn.status)
    }

    @Test fun theNextMessageInThatConversationAnswersAndTheNotificationReplyIsThenIgnored() {
        val answers = mutableListOf<String>()
        val handle = questions.open("chat-1", "what time arriving", notified = true) { answers += it }
        assertFalse(questions.answerIn("chat-2", "six"))
        assertTrue(questions.answerIn("chat-1", "six"))
        assertEquals(listOf("six"), answers)
        assertEquals("six", written.last().second.userText)
        assertEquals("Passed on", written.last().second.outcome)
        // Whichever comes first counts, and the question is already cleared
        assertFalse(questions.answer(handle.token, "eight"))
        assertFalse(questions.answerIn("chat-1", "nine"))
        assertNull(questions.question(handle.token))
        assertEquals(listOf("six"), answers)
    }

    @Test fun aNotificationReplyWinsAndIsRecordedInTheConversationToo() {
        val answers = mutableListOf<String>()
        val handle = questions.open("chat-1", "want a private room", notified = true) { answers += it }
        assertTrue(questions.answer(handle.token, "no"))
        assertEquals(listOf("no"), answers)
        assertEquals("no", written.last().second.userText)
        assertFalse(questions.answerIn("chat-1", "yes"))
    }

    @Test fun aCallWithoutAnOwnerConversationOnlyAnswersThroughTheNotification() {
        val answers = mutableListOf<String>()
        val handle = questions.open(null, "how many people", notified = true) { answers += it }
        assertTrue(written.isEmpty())
        assertEquals("how many people", questions.question(handle.token))
        assertTrue(questions.answer(handle.token, "four"))
        assertEquals(listOf("four"), answers)
        assertTrue(written.isEmpty())
    }

    @Test fun aQuietQuestionSaysSoInTheConversation() {
        questions.open("chat-1", "what time arriving", notified = false) {}
        assertEquals("Asked: what time arriving (notifications off)", written.single().second.outcome)
    }

    @Test fun cancelledQuestionsTakeNoAnswer() {
        val handle = questions.open("chat-1", "what time arriving", notified = true) { error("no answer after cancel") }
        questions.cancel(handle.token)
        assertFalse(questions.answerIn("chat-1", "six"))
        assertFalse(questions.answer(handle.token, "six"))
        assertEquals(1, written.size)
    }

    @Test fun blankAnswersDoNotCount() {
        val handle = questions.open("chat-1", "what time arriving", notified = true) { error("blank is not an answer") }
        assertFalse(questions.answerIn("chat-1", "  "))
        assertFalse(questions.answer(handle.token, ""))
        assertEquals("what time arriving", questions.question(handle.token))
    }

    // The call hung up and the question is not yet answered: a "Withdrawn" line is added in the conversation, and what is typed here afterwards is handed to the front desk as usual and no longer taken as an answer
    @Test fun aQuestionLeftOpenAtHangupIsWithdrawnInTheConversation() {
        val handle = questions.open("chat-1", "add chili?", notified = true) { error("no answer after hangup") }
        questions.withdraw(handle.token)
        assertEquals(listOf("Asked: add chili?", "Withdrawn"), written.map { it.second.outcome })
        assertEquals("", written.last().second.userText)
        assertEquals(DeskNotifier.STATUS, written.last().second.status)
        assertFalse(questions.answerIn("chat-1", "yes"))
        // One already answered or withdrawn is not written again when withdrawn once more
        questions.withdraw(handle.token)
        val answered = questions.open("chat-1", "what time arriving", notified = true) {}
        assertTrue(questions.answerIn("chat-1", "six"))
        questions.withdraw(answered.token)
        assertEquals(4, written.size)
        // A call with no owning conversation has nowhere to write
        questions.withdraw(questions.open(null, "how many people", notified = true) {}.token)
        assertEquals(4, written.size)
    }
}

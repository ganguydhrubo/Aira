package com.ganguydhrubo.aira.core.proactive

import com.ganguydhrubo.aira.core.general.NOTICES_READ
import com.ganguydhrubo.aira.core.learn.memory.TaskMemory
import com.ganguydhrubo.aira.core.learn.memory.TaskMemoryRecorder
import com.ganguydhrubo.aira.core.run.record.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeRunsTest {
    private val private = "Mum says she has a follow-up at the hospital on Friday"

    private fun act(step: Int, kind: String, label: String, target: String? = null) =
        RunEvent.Activity(step * 100L, step, kind, label, target = target)

    private fun recorded(events: List<RunEvent>): TaskMemory =
        TaskMemoryRecorder.record("Anything important in my messages today", events, now = 9_000L, id = "r1")!!

    private fun everyWord(m: TaskMemory) = listOf(m.goal, m.conclusion) + m.steps.flatMap { listOf(it.label, it.detail) }

    @Test fun aRunThatCalledTheNoticeToolKeepsOnlyTheOutcomeWord() {
        val events: List<RunEvent> = listOf(
            act(1, "observe", NOTICES_READ), act(2, "observe", NOTICES_READ),
            RunEvent.TaskEnded(500L, "succeeded", "One important one: $private"),
        )
        val before = recorded(events)
        assertTrue("before processing, the answer is in the summary", before.conclusion.contains(private))
        val m = NoticeRuns.summary(before, events, noticeTurnInContext = false)
        assertEquals(TaskMemoryRecorder.outcome(events), m.conclusion)
        assertFalse(everyWord(m).any { it.contains(private) })
        // everything else is kept: the goal is the user's own words, the steps are only tool names
        assertEquals(before.goal, m.goal)
        assertEquals(before.steps, m.steps)
        assertEquals(before.id, m.id)
    }

    @Test fun theJudgedReasonGoesTooNotJustTheAnswer() {
        val events: List<RunEvent> = listOf(
            act(1, "observe", NOTICES_READ), act(2, "act", "tap", target = "com.example.chat"),
            RunEvent.TaskEnded(400L, "succeeded", "Replied: $private"),
            RunEvent.OutcomeJudged(500L, "done", "The answer mentioned $private"),
        )
        val m = NoticeRuns.summary(recorded(events), events, noticeTurnInContext = false)
        assertEquals(TaskMemoryRecorder.outcome(events), m.conclusion)
        assertFalse(everyWord(m).any { it.contains(private) })
    }

    @Test fun aRunInAReminderConversationCountsAsHavingReadThem() {
        // the notice-reading tool was not called, but the reminder turn (the original notice text) is in the context
        val events: List<RunEvent> = listOf(
            act(1, "act", "launch_app", target = "com.example.chat"), act(2, "act", "tap", target = "com.example.chat"),
            RunEvent.TaskEnded(500L, "failed", "Could not find the \"$private\" one"),
        )
        assertTrue(NoticeRuns.readNotices(events, noticeTurnInContext = true))
        assertEquals(TaskMemoryRecorder.outcome(events), NoticeRuns.summary(recorded(events), events, noticeTurnInContext = true).conclusion)
    }

    @Test fun carryingTheDigestBlockAloneDoesNotCount() {
        // the run started with the "from notifications" digest block but did not read the original notice text: recorded as usual. Otherwise almost every task summary would lose its answer outside the conservative level
        val events: List<RunEvent> = listOf(
            RunEvent.State(10L, ObservedContext.RUN_STATE, "420"),
            act(1, "act", "launch_app", target = "com.example.shop"), act(2, "act", "tap", target = "com.example.shop"),
            RunEvent.TaskEnded(500L, "succeeded", "Ordered one americano"),
        )
        assertFalse(NoticeRuns.readNotices(events, noticeTurnInContext = false))
        val before = recorded(events)
        assertTrue(before.conclusion, before.conclusion.startsWith(TaskMemoryRecorder.outcome(events)) && before.conclusion.endsWith("Ordered one americano"))
        assertEquals(before, NoticeRuns.summary(before, events, noticeTurnInContext = false))
    }

    @Test fun anOrdinaryRunIsLeftAsItWas() {
        val events: List<RunEvent> = listOf(
            act(1, "observe", "list_elements", target = "com.example.shop"), act(2, "act", "tap", target = "com.example.shop"),
            RunEvent.OutcomeJudged(500L, "partial", "Only added it to the cart"),
        )
        val before = recorded(events)
        assertTrue(before.conclusion, before.conclusion.startsWith(TaskMemoryRecorder.outcome(events)) && before.conclusion.endsWith("Only added it to the cart"))
        assertEquals(before, NoticeRuns.summary(before, events, noticeTurnInContext = false))
    }

    @Test fun outcomeAloneCoversEveryEndingAndAnEmptyOne() {
        fun ended(outcome: String) = TaskMemoryRecorder.outcome(listOf(RunEvent.TaskEnded(1L, outcome, private)))
        val words = listOf("succeeded", "unverified", "failed", "cancelled", "error").map(::ended)
        assertTrue(words.toString(), words.all { it.isNotEmpty() } && words.toSet().size == words.size)
        assertEquals("", ended("something_else"))
        assertEquals("", TaskMemoryRecorder.outcome(emptyList()))
        assertTrue(TaskMemoryRecorder.outcome(listOf(RunEvent.OutcomeJudged(1L, "not_possible", private))).let { it.isNotEmpty() && private !in it })
    }
}

package com.ganguydhrubo.aira.core.frontdesk

import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.GateReason
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.safety.gate.ConfirmationRequest
import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeskEventTest {
    private fun running(narration: String?) = TaskState.Running(step = 1, note = "tap", narration = narration)

    private fun classify(previous: TaskState?, next: TaskState) = DeskEvents.classify("t1", previous, next)

    @Test
    fun idleToRunningIsStarted() {
        assertEquals(DeskEvent.Started("t1"), classify(TaskState.Idle, running("Open settings")))
    }

    @Test
    fun firstSeenRunningIsStarted() {
        assertEquals(DeskEvent.Started("t1"), classify(null, running("Open settings")))
    }

    @Test
    fun queuedToRunningIsStarted() {
        assertEquals(DeskEvent.Started("t1"), classify(TaskState.Held(GateReason.queued("1 ahead")), running(null)))
    }

    @Test
    fun narrationChangeIsCleanedProgress() {
        val event = classify(running("Open settings"), running("Tapped \"Alex's birthday\" [120,340] that row"))
        assertEquals(DeskEvent.Progress("t1", "Tapped that row"), event)
    }

    @Test
    fun progressLineIsCappedAtLineLimit() {
        val event = classify(running("a"), running("x".repeat(DESK_LINE_MAX_CHARS + 10))) as DeskEvent.Progress
        assertEquals(DESK_LINE_MAX_CHARS, event.line.length)
    }

    @Test
    fun narrationUnchangedAfterCleaningIsNull() {
        assertNull(classify(running("Tap [1,2]"), running("Tap [3,4]")))
    }

    @Test
    fun narrationBlankAfterCleaningIsNull() {
        assertNull(classify(running("Open settings"), running("\"Only a quote\"")))
        assertNull(classify(running("Open settings"), running(null)))
    }

    @Test
    fun otherRunningFieldsChangingIsNull() {
        assertNull(classify(running("Open settings"), TaskState.Running(step = 2, note = "swipe", narration = "Open settings")))
    }

    @Test
    fun waitingInputIsNeedsAnswer() {
        assertEquals(
            DeskEvent.NeedsAnswer("t1", "Which shop?", listOf("A", "B")),
            classify(running("Finding a shop"), TaskState.WaitingInput("Which shop?", listOf("A", "B"))),
        )
    }

    @Test
    fun waitingConfirmationIsConfirmAction() {
        val next = TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.send, target = "Alex", content = "Arrived", amount = null, app = "chat"))
        assertEquals(DeskEvent.NeedsAction("t1", ActionKind.Confirm), classify(running("Sending a message"), next))
    }

    @Test
    fun waitingTakeoverIsTakeoverAction() {
        assertEquals(
            DeskEvent.NeedsAction("t1", ActionKind.Takeover),
            classify(running("Logging in"), TaskState.WaitingTakeover("login", "Please log in")),
        )
    }

    @Test
    fun heldNeedingYouIsPrerequisiteAction() {
        val held = TaskState.Held(GateReason("unlock", needsYou = true))
        assertEquals(DeskEvent.NeedsAction("t1", ActionKind.Prerequisite), classify(running("Opening"), held))
    }

    @Test
    fun heldNotNeedingYouIsNull() {
        assertNull(classify(running("Opening"), TaskState.Held(GateReason("network"))))
    }

    @Test
    fun terminalStatesMapToTerminalEvents() {
        assertEquals(DeskEvent.Succeeded("t1", "Booked"), classify(running("Ordering"), TaskState.Succeeded("Booked")))
        assertEquals(
            DeskEvent.Failed("t1", "Not found"),
            classify(running("Searching"), TaskState.Failed("Not found", FailKind.GaveUp)),
        )
        assertEquals(DeskEvent.Cancelled("t1"), classify(running("Searching"), TaskState.Cancelled))
    }

    @Test
    fun succeededAnswerKeepsTheWholeResult() {
        val event = classify(running("Reading"), TaskState.Succeeded("x".repeat(DESK_RESULT_MAX_CHARS + 5))) as DeskEvent.Succeeded
        assertEquals(DESK_RESULT_MAX_CHARS + 5, event.answer.length)
    }

    @Test
    fun unchangedStateIsNull() {
        val waiting = TaskState.WaitingInput("Which shop?", listOf("A", "B"))
        assertNull(classify(waiting, waiting))
        assertNull(classify(TaskState.Cancelled, TaskState.Cancelled))
        assertNull(classify(running("Open settings"), running("Open settings")))
    }

    @Test
    fun idleIsNull() {
        assertNull(classify(null, TaskState.Idle))
    }

    @Test
    fun stripDetailsRemovesCoordinatesAndQuotedSegments() {
        assertEquals("Tap then tap", stripDetails("Tap [1, 2] (3,4) “Title” \"x\" then tap"))
    }
}

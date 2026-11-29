package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.core.agent.GateReason
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.task.TaskGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The main chat's question card draws buttons from the current state of the task being handled: take-over and "do something first" are drawn, while queued, screen locked and running are not. */
class DeskNeedStatusTest {
    @Test fun takeoverKeepsReasonMessageAndPaymentLines() {
        val status = ChatReduce.needStatus(TaskState.WaitingTakeover("payment", "Confirm payment", "Movie ticket", "USD 45", "Cinema"), { it })
        assertEquals(ExchangeStatus.NeedsTakeover("payment", "Confirm payment", "Movie ticket", "USD 45", "Cinema"), status)
    }

    @Test fun heldThatNeedsYouIsAPausedCard() {
        val status = ChatReduce.needStatus(TaskState.Held(GateReason("x", "Turn on accessibility first", resumable = true, needsYou = true)), { it })
        assertEquals(ExchangeStatus.Paused("Turn on accessibility first", true), status)
    }

    @Test fun queuedLockedAndRunningDrawNothing() {
        assertNull(ChatReduce.needStatus(TaskState.Held(GateReason(GateReason.QUEUED, "2nd in line")), { it }))
        assertNull(ChatReduce.needStatus(TaskState.Held(TaskGate.LOCKED), { it }))
        assertNull(ChatReduce.needStatus(TaskState.Idle, { it }))
    }
}

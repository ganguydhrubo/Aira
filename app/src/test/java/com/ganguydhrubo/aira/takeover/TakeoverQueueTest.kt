package com.ganguydhrubo.aira.takeover

import com.ganguydhrubo.aira.core.agent.TaskState
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TakeoverQueueTest {
    // The main screen hands only one app at a time: the second task's takeover queues behind the first
    @Test fun secondWaitsForFirst() = runTest {
        val queue = TakeoverQueue()
        val portA = TakeoverControllerTest.FakePort()
        val portB = TakeoverControllerTest.FakePort()
        val a = Takeover(portA, backgroundScope, queue) { testScheduler.currentTime }
        val b = Takeover(portB, backgroundScope, queue) { testScheduler.currentTime }
        a.onState(TaskState.WaitingTakeover("login", "Please sign in"))
        b.onState(TaskState.WaitingTakeover("captcha", "Please drag the slider"))
        assertTrue(queue.isFirst(a))
        assertEquals(1, queue.behind(a))

        assertFalse(b.handOver())
        assertEquals(Takeover.Stage.Waiting, b.stage.value)
        assertTrue(portB.log.isEmpty())

        assertTrue(a.handOver())
        assertTrue(a.handBack())
        assertTrue(queue.isFirst(b))
        assertEquals(0, queue.behind(b))
        assertTrue(b.handOver())
        assertEquals(listOf("toMain:1", "unmute:a.app"), portB.log)
    }

    // A takeover behind does not remind; the reminder interval starts counting only when it reaches the front, and a reminder does not turn waiting into a timeout.
    @Test fun queuedTakeoverStartsRemindersAtTheFront() = runTest {
        val queue = TakeoverQueue()
        val portA = TakeoverControllerTest.FakePort()
        val portB = TakeoverControllerTest.FakePort()
        var reminders = 0
        val a = Takeover(portA, backgroundScope, queue) { testScheduler.currentTime }
        val b = Takeover(portB, backgroundScope, queue, now = { testScheduler.currentTime }, remind = { reminders++ })
        a.onState(TaskState.WaitingTakeover("login", "Please sign in"))
        b.onState(TaskState.WaitingTakeover("captcha", "Please drag the slider"))
        assertTrue(a.handOver())
        advanceTimeBy(Takeover.TAKEOVER_WAIT_TIMEOUT_MS + 1_000)
        runCurrent()
        assertEquals(Takeover.Stage.Waiting, b.stage.value)
        assertTrue(portB.results.isEmpty())
        assertEquals(0, reminders)

        assertTrue(a.handBack())
        runCurrent()
        advanceTimeBy(Takeover.TAKEOVER_WAIT_TIMEOUT_MS - 1_000)
        runCurrent()
        assertTrue(portB.results.isEmpty())
        assertEquals(0, reminders)
        advanceTimeBy(2_000)
        runCurrent()
        assertTrue(portB.results.isEmpty())
        assertEquals(Takeover.Stage.Waiting, b.stage.value)
        assertEquals(1, reminders)
    }
}

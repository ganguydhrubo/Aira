package com.ganguydhrubo.aira.frontdesk

import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.GateReason
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.frontdesk.DispatchOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class AppDeskTaskPortTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeRun(override val conversationId: String, initial: TaskState, override val key: String = "run-$conversationId") : DeskRun {
        val flow = MutableStateFlow(initial)
        override val state: StateFlow<TaskState> get() = flow
        val steered = mutableListOf<String>()
        val answered = mutableListOf<String>()
        var cancelled = false
        override fun steer(words: String): Boolean { steered += words; return true }
        override fun answer(words: String) { answered += words }
        override fun cancel() { cancelled = true }
    }

    private data class Start(val words: String, val conversationId: String, val brief: String?)

    private inner class Rig(scope: TestScope, limit: Int = 2, timeoutMs: Long = 60_000) {
        val store = ConversationStore(tmp.newFolder())
        val runs = MutableStateFlow<List<DeskRun>>(emptyList())
        val starts = mutableListOf<Start>()
        val port = AppDeskTaskPort(store, runs, { runs.value }, { w, c, b -> starts += Start(w, c, b) }, { limit },
            scope.backgroundScope, { "Not started" }, { "Interrupted" }, timeoutMs)
    }

    @Test fun dispatchCreatesLinkedChildAndStartsWithBrief() = runTest {
        val rig = Rig(this)
        val outcome = rig.port.dispatch("Book me a ticket for tomorrow morning", "The user prefers a window seat", "p")
        val child = (outcome as DispatchOutcome.Started).taskId
        assertEquals("p", rig.store.deskParent(child))
        assertEquals(listOf(Start("Book me a ticket for tomorrow morning", child, "The user prefers a window seat")), rig.starts)
        // Each job goes into a newly created empty child conversation, and does not land in an existing task's conversation to be treated as an interjection.
        val second = rig.port.dispatch("Check the weather", "", "p") as DispatchOutcome.Started
        assertTrue(second.taskId != child)
        assertNull(rig.starts.last().brief)
    }

    @Test fun noteIsCappedAtThisLayer() = runTest {
        val rig = Rig(this)
        rig.port.dispatch("Check the weather", "x".repeat(DESK_NOTE_MAX_CHARS + 50), "p")
        assertEquals(DESK_NOTE_MAX_CHARS, rig.starts.single().brief!!.length)
    }

    // Truncation does not split a character in half (an emoji takes two chars).
    @Test fun noteCapKeepsSurrogatePairsWhole() = runTest {
        val rig = Rig(this)
        rig.port.dispatch("Check the weather", "a" + "😀".repeat(DESK_NOTE_MAX_CHARS), "p")
        val brief = rig.starts.single().brief!!
        assertEquals(DESK_NOTE_MAX_CHARS - 1, brief.length)
        assertFalse(brief.last().isHighSurrogate())
    }

    @Test fun queuedWhenParallelLimitReached() = runTest {
        val rig = Rig(this, limit = 1)
        rig.runs.value = listOf(FakeRun("other", TaskState.Running(1, "Working")))
        val outcome = rig.port.dispatch("Check the weather", "", "p")
        assertEquals(DispatchOutcome.Queued((outcome as DispatchOutcome.Queued).taskId, 1), outcome)
        assertEquals(1, rig.port.queuePosition(outcome.taskId))
    }

    // One just dispatched and not yet registered by the service also takes a place, so two dispatched back to back are not both treated as started.
    @Test fun unregisteredDispatchCountsTowardLimit() = runTest {
        val rig = Rig(this, limit = 1)
        assertTrue(rig.port.dispatch("Check the weather", "", "p") is DispatchOutcome.Started)
        assertEquals(1, (rig.port.dispatch("Book a ticket", "", "p") as DispatchOutcome.Queued).position)
    }

    @Test fun stateFollowsRegisteredRunUntilTerminal() = runTest {
        val rig = Rig(this)
        val child = (rig.port.dispatch("Check the weather", "", "p") as DispatchOutcome.Started).taskId
        val state = rig.port.state(child)!!
        assertEquals(TaskState.Idle, state.value)
        val run = FakeRun(child, TaskState.Running(1, "Opening weather"))
        rig.runs.value = listOf(run)
        runCurrent()
        assertEquals(TaskState.Running(1, "Opening weather"), state.value)

        run.flow.value = TaskState.WaitingInput("Which city?")
        assertTrue(rig.port.answer(child, "Shanghai"))
        assertEquals(listOf("Shanghai"), run.answered)
        assertFalse(rig.port.steer(child, "Also check tomorrow"))

        run.flow.value = TaskState.Running(2, "Checking Shanghai")
        runCurrent()
        assertTrue(rig.port.steer(child, "Also check tomorrow"))
        assertTrue(rig.port.cancel(child))
        assertTrue(run.cancelled)

        run.flow.value = TaskState.Succeeded("Sunny")
        runCurrent()
        assertEquals(TaskState.Succeeded("Sunny"), state.value)
        rig.runs.value = emptyList()
        assertFalse(rig.port.cancel(child))
    }

    @Test fun queuePositionFollowsServiceQueue() = runTest {
        val rig = Rig(this, limit = 1)
        val child = (rig.port.dispatch("Check the weather", "", "p") as DispatchOutcome.Started).taskId
        val queued = TaskState.Held(GateReason.queued("Queued"))
        rig.runs.value = listOf(FakeRun("a", TaskState.Running(1, "x")), FakeRun("b", queued), FakeRun(child, queued))
        assertEquals(2, rig.port.queuePosition(child))
        assertNull(rig.port.queuePosition("a"))
    }

    @Test fun neverRegisteredBecomesFailed() = runTest {
        val rig = Rig(this, timeoutMs = 1_000)
        val child = (rig.port.dispatch("Check the weather", "", "p") as DispatchOutcome.Started).taskId
        val state = rig.port.state(child)!!
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(TaskState.Failed("Not started", FailKind.Environment), state.value)
    }

    @Test fun startFailureReportsFailedAndLeavesNoChild() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val port = AppDeskTaskPort(store, MutableStateFlow(emptyList()), { emptyList() }, { _, _, _ -> error("blocked") }, { 2 },
            backgroundScope, { "Not started" }, { "Interrupted" })
        assertEquals(DispatchOutcome.Failed("blocked"), port.dispatch("Check the weather", "", "p"))
    }

    // When a conversation is reopened and picked back up: an unknown id gives null; one attached under a front desk conversation whose task is gone gets a final state from the outcome recorded in the child conversation.
    @Test fun restoredChildUsesRecordedOutcome() = runTest {
        val rig = Rig(this)
        assertNull(rig.port.state("stranger"))
        rig.store.append("c1", Turn("Check the weather", "Sunny", "succeeded"))
        rig.store.setDeskParent("c1", "p")
        assertEquals(TaskState.Succeeded("Sunny"), rig.port.state("c1")!!.value)
        rig.store.append("c2", Turn("Book a ticket", "", "cancelled"))
        rig.store.setDeskParent("c2", "p")
        assertEquals(TaskState.Cancelled, rig.port.state("c2")!!.value)
    }

    // A child conversation whose process died midway: the task is not there and no outcome was recorded, so it gives the interrupted final state directly, without waiting for registration and without reporting "not started" a minute later.
    @Test fun adoptedChildWithoutRunOrRecordIsInterruptedAtOnce() = runTest {
        val rig = Rig(this, timeoutMs = 1_000)
        rig.store.setDeskParent("c3", "p")
        val state = rig.port.state("c3")!!
        assertEquals(TaskState.Failed("Interrupted", FailKind.Interrupted), state.value)
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(TaskState.Failed("Interrupted", FailKind.Interrupted), state.value)
    }

    // A picked-back-up child conversation does not count as a "just dispatched, not yet registered" placeholder: even with a limit of 1 a new one can still start.
    @Test fun adoptedChildDoesNotHoldASlot() = runTest {
        val rig = Rig(this, limit = 1)
        rig.store.setDeskParent("c3", "p")
        rig.port.state("c3")
        assertTrue(rig.port.dispatch("Check the weather", "", "p") is DispatchOutcome.Started)
    }

    // When picked back up and the task is still in the service: counted only by the service's copy, and not counted a second time as unregistered.
    // The port recognises only the run it follows: another one (another run) opened in the child conversation after finishing is not the one it follows.
    @Test fun followedTaskOfIsBoundToTheRunItMirrors() = runTest {
        val rig = Rig(this)
        val child = (rig.port.dispatch("Check the weather", "", "p") as DispatchOutcome.Started).taskId
        assertNull(rig.port.followedTaskOf("k1"))
        val first = FakeRun(child, TaskState.Running(1, "Opening weather"), key = "k1")
        rig.runs.value = listOf(first)
        runCurrent()
        assertEquals(child, rig.port.followedTaskOf("k1"))

        first.flow.value = TaskState.Succeeded("Sunny")
        runCurrent()
        rig.runs.value = listOf(FakeRun(child, TaskState.Running(1, "Checking again"), key = "k2"))
        runCurrent()
        assertNull(rig.port.followedTaskOf("k2"))
        assertNull(rig.port.followedTaskOf("nope"))
    }

    // Picked back up: a task still running follows that run; one already finished follows no run.
    @Test fun adoptedChildIsBoundOnlyWhileItsRunIsLive() = runTest {
        val rig = Rig(this)
        rig.runs.value = listOf(FakeRun("c5", TaskState.Running(1, "Working"), key = "k5"))
        rig.store.setDeskParent("c5", "p")
        rig.store.setDeskParent("c6", "p")
        rig.store.append("c6", Turn("Check the weather", "Sunny", "succeeded"))
        rig.port.state("c5")
        rig.port.state("c6")
        runCurrent()
        assertEquals("c5", rig.port.followedTaskOf("k5"))
        assertNull(rig.port.followedTaskOf("run-c6"))
    }

    @Test fun adoptedLiveChildIsCountedOnce() = runTest {
        val rig = Rig(this, limit = 2)
        rig.runs.value = listOf(FakeRun("c4", TaskState.Running(1, "Working")))
        rig.store.setDeskParent("c4", "p")
        assertEquals(TaskState.Running(1, "Working"), rig.port.state("c4")!!.value)
        assertTrue(rig.port.dispatch("Check the weather", "", "p") is DispatchOutcome.Started)
    }
    // Dispatch with files: first open the child conversation attached under the front desk conversation, start only after the files are placed, what is handed to the service is the original words given after placing, with no note
    @Test fun dispatchWithFilesOpensTheChildFirstAndStartsAfterPrepare() = runTest {
        val rig = Rig(this)
        var prepared: String? = null
        val outcome = rig.port.dispatchWithFiles("p") { child ->
            prepared = child
            assertEquals("p", rig.store.deskParent(child))
            assertTrue(rig.starts.isEmpty())
            "Review contract\nAttachment: /workspace/inbox/a.pdf(1 B)"
        }
        val child = (outcome as DispatchOutcome.Started).taskId
        assertEquals(prepared, child)
        assertEquals(listOf(Start("Review contract\nAttachment: /workspace/inbox/a.pdf(1 B)", child, null)), rig.starts)
        // It takes a parallel slot like other dispatches
        assertTrue(rig.port.dispatch("Check the weather", "", "p") is DispatchOutcome.Started)
        assertTrue(rig.port.dispatch("Book a ticket", "", "p") is DispatchOutcome.Queued)
    }

    // The files were not placed (or it failed): not handed to the service, and the child conversation is deleted
    @Test fun dispatchWithFilesThatFailToPrepareLeaveNoChild() = runTest {
        val rig = Rig(this)
        var child: String? = null
        val outcome = rig.port.dispatchWithFiles("p") { child = it; null }
        assertTrue(outcome is DispatchOutcome.Failed)
        assertTrue(rig.starts.isEmpty())
        assertNull(rig.store.deskParent(child!!))
        val thrown = rig.port.dispatchWithFiles("p") { error("disk full") }
        assertEquals(DispatchOutcome.Failed("disk full"), thrown)
        assertTrue(rig.starts.isEmpty())
    }
}

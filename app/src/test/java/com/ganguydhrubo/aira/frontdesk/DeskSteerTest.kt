package com.ganguydhrubo.aira.frontdesk

import com.ganguydhrubo.aira.task.SteerNote
import com.ganguydhrubo.aira.task.SteerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The front desk adds words to a child task through the local interjection ([com.ganguydhrubo.aira.task.TaskRun.steer]), not through remote append:
 * remote append requires the task to carry an MCP external id, which tasks the front desk dispatched do not have, so going that way can never add anything.
 * A real TaskRun can be built only by a running task service and a JVM test cannot build one, so here whether it was accepted is judged by where TaskRun.steer recorded it went.
 */
class DeskSteerTest {
    private class Steers(private val outcome: SteerState) {
        val notes = mutableListOf<SteerNote>()
        fun steer(text: String, id: String) { notes += SteerNote(id, text, outcome) }
    }

    @Test fun receivedByInboxIsAccepted() {
        val run = Steers(SteerState.Received)
        assertTrue(steerLocally("Also check tomorrow", run::steer) { run.notes })
        assertEquals("Also check tomorrow", run.notes.single().text)
    }

    @Test fun deferredToNextIsAccepted() {
        val run = Steers(SteerState.Next)
        assertTrue(steerLocally("Also check tomorrow", run::steer) { run.notes })
    }

    @Test fun cancelledBecauseStoppedIsRefused() {
        val run = Steers(SteerState.Cancelled)
        assertFalse(steerLocally("Also check tomorrow", run::steer) { run.notes })
    }

    @Test fun missingNoteIsRefused() {
        assertFalse(steerLocally("Also check tomorrow", { _, _ -> }) { emptyList() })
    }
}

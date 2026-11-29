package com.ganguydhrubo.aira.core.frontdesk

import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.TaskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportPolicyTest {
    private var now = 0L
    private val policy = ReportPolicy(clock = { now })

    @Test
    fun milestonesAlwaysReport() {
        val events = listOf(
            DeskEvent.Started("t1"),
            DeskEvent.Queued("t1", 1),
            DeskEvent.NeedsAnswer("t1", "Which shop?", listOf("A", "B")),
            DeskEvent.NeedsAction("t1", ActionKind.Confirm),
            DeskEvent.NeedsAction("t1", ActionKind.Takeover),
            DeskEvent.NeedsAction("t1", ActionKind.Prerequisite),
            DeskEvent.Succeeded("t1", "Done"),
            DeskEvent.Failed("t1", "Did not work"),
        )
        events.forEach { assertTrue(it.toString(), policy.shouldReport(it)) }
    }

    @Test
    fun cancelledIsNotReported() {
        assertFalse(policy.shouldReport(DeskEvent.Cancelled("t1")))
    }

    @Test
    fun progressIsQuietWithinWindowAfterLastReport() {
        assertTrue(policy.shouldReport(DeskEvent.Started("t1")))
        now = 89_999
        assertFalse(policy.shouldReport(DeskEvent.Progress("t1", "Searching")))
        now = 90_000
        assertTrue(policy.shouldReport(DeskEvent.Progress("t1", "Found it")))
        now = 120_000
        assertFalse(policy.shouldReport(DeskEvent.Progress("t1", "Comparing prices")))
    }

    @Test
    fun firstProgressWithoutEarlierReportIsReported() {
        assertTrue(policy.shouldReport(DeskEvent.Progress("t1", "Searching")))
    }

    @Test
    fun quietWindowIsPerTask() {
        assertTrue(policy.shouldReport(DeskEvent.Started("t1")))
        now = 10_000
        assertTrue(policy.shouldReport(DeskEvent.Progress("t2", "Searching")))
        assertFalse(policy.shouldReport(DeskEvent.Progress("t1", "Searching")))
    }

    @Test
    fun customQuietWindowIsHonored() {
        val short = ReportPolicy(clock = { now }, progressQuietMs = 1_000)
        assertTrue(short.shouldReport(DeskEvent.Started("t1")))
        now = 1_000
        assertTrue(short.shouldReport(DeskEvent.Progress("t1", "Searching")))
    }

    /** When nobody is watching: start, queue and progress send no notification; only finish and preconditions do. */
    @Test
    fun onlyEndingsAndPrerequisitesNotify() {
        // Answer, confirmation and takeover tasks send their own "needs your attention" notification with buttons, and the front-desk fallback only writes back into the conversation without sending a second one;
        // A precondition task sends no separate reminder, so the front desk sends this one.
        val quiet = listOf(
            DeskEvent.Started("t1"), DeskEvent.Queued("t1", 2), DeskEvent.Progress("t1", "Open settings"),
            DeskEvent.NeedsAnswer("t1", "Which shop?", null),
            DeskEvent.NeedsAction("t1", ActionKind.Confirm),
            DeskEvent.NeedsAction("t1", ActionKind.Takeover),
        )
        val loud = listOf(
            DeskEvent.NeedsAction("t1", ActionKind.Prerequisite),
            DeskEvent.Succeeded("t1", "Done"),
            DeskEvent.Failed("t1", "Did not work"),
            DeskEvent.Cancelled("t1"),
        )
        quiet.forEach { assertFalse(it.toString(), ReportPolicy.notifies(it)) }
        loud.forEach { assertTrue(it.toString(), ReportPolicy.notifies(it)) }
    }

    /** [ReportPolicy.saysEnding] and [ReportPolicy.shouldReport] agree on each kind of ending. */
    @Test
    fun saysEndingMatchesWhatTheDeskReports() {
        val ends = listOf(TaskState.Succeeded("Done"), TaskState.Failed("Did not work", FailKind.Environment), TaskState.Cancelled)
        for (end in ends) {
            val event = DeskEvents.classify("t1", running(), end)!!
            assertEquals(end.toString(), ReportPolicy(clock = { now }).shouldReport(event), ReportPolicy.saysEnding(end))
        }
        assertFalse(ReportPolicy.saysEnding(TaskState.Cancelled))
    }

    private fun running() = TaskState.Running(1, "Open settings")
}

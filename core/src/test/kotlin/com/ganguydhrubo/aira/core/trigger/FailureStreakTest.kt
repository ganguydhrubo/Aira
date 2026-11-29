package com.ganguydhrubo.aira.core.trigger

import com.ganguydhrubo.aira.core.trigger.TriggerWindowState.ActionDispatched
import com.ganguydhrubo.aira.core.trigger.TriggerWindowState.Delivered
import com.ganguydhrubo.aira.core.trigger.TriggerWindowState.Failed
import com.ganguydhrubo.aira.core.trigger.TriggerWindowState.Skipped
import com.ganguydhrubo.aira.core.trigger.TriggerWindowState.Unknown
import org.junit.Assert.assertEquals
import org.junit.Test

/** How many times in a row a scheduled task failed: counted back from this plan's own records, stopping at a delivered or unknown result; skipped runs are not counted. */
class FailureStreakTest {
    private fun w(due: Long, state: TriggerWindowState, plan: String = "plan") = TriggerWindow(plan, due, due, state = state)

    @Test fun countsFailuresRightBeforeThisOne() {
        val now = w(50, ActionDispatched)
        val windows = listOf(w(10, Delivered), w(20, Failed), w(30, Skipped), w(40, Failed), now)
        // 40 and 20 failed, 30 in between was skipped because the condition was not met and does not break the streak; 10 was delivered, stop
        assertEquals(2, failureStreakBefore(windows, now.key))
    }

    @Test fun successOrUnknownResultEndsTheStreak() {
        val now = w(40, ActionDispatched)
        assertEquals(0, failureStreakBefore(listOf(w(10, Failed), w(30, Delivered), now), now.key))
        assertEquals(1, failureStreakBefore(listOf(w(10, Failed), w(20, Unknown), w(30, Failed), now), now.key))
    }

    @Test fun onlyThisPlanAndOnlyEarlierRuns() {
        val now = w(30, ActionDispatched)
        val windows = listOf(w(10, Failed), w(20, Failed, plan = "other"), now, w(40, Failed))
        assertEquals(1, failureStreakBefore(windows, now.key))
        assertEquals(0, failureStreakBefore(windows, "missing:1"))
    }
}

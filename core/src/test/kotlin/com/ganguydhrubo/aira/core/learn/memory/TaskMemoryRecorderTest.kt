package com.ganguydhrubo.aira.core.learn.memory

import com.ganguydhrubo.aira.core.screen.observation.ObsKind
import com.ganguydhrubo.aira.core.screen.observation.Place
import com.ganguydhrubo.aira.core.run.record.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskMemoryRecorderTest {
    private fun act(step: Int, kind: String, label: String, target: String? = null, outward: Boolean = false, atMs: Long = step * 100L) =
        RunEvent.Activity(atMs, step, kind, label, target = target, outward = outward)

    private fun read(step: Int, text: String, place: Place? = null) =
        RunEvent.Observed(step * 100L, step, text, kind = ObsKind.Read.wire, place = place)

    @Test fun skipsFragmentsThatNeverActed() {
        // Only read one screen, did nothing: not recorded
        val events: List<RunEvent> = listOf(read(1, "one screen", Place.app("com.x")))
        assertNull(TaskMemoryRecorder.record("take a look", events, 0L, "id"))
    }

    @Test fun recordsGoalConclusionAppsSitesAndSteps() {
        val events: List<RunEvent> = listOf(
            read(1, "order page", Place.app("com.shopapp")),
            act(1, "observe", "list_elements", target = "com.shopapp"),
            read(2, "shipping address filled in", Place.site("example.com")),
            act(2, "click", "tap", target = "com.shopapp", outward = true),
            RunEvent.OutcomeJudged(500L, "done", "order placed"),
        )
        val m = TaskMemoryRecorder.record(
            "order on the shop app", events, now = 9_000L, id = "r1",
            label = { "tool:$it" }, appLabel = { "app:$it" },
        )!!
        assertEquals("r1", m.id)
        assertEquals("order on the shop app", m.goal)
        assertEquals("Done: order placed", m.conclusion)
        assertEquals(listOf("com.shopapp"), m.apps)
        assertEquals(listOf("example.com"), m.sites)
        assertEquals(9_000L, m.createdAt)
        assertEquals(2, m.steps.size)
        assertTrue(m.steps[0].label.contains("tool:list_elements"))
        assertTrue(m.steps[0].label.contains("app:com.shopapp"))
        assertEquals("order page", m.steps[0].detail)
        assertEquals("shipping address filled in", m.steps[1].detail)
    }

    @Test fun conclusionFallsBackToTaskEnded() {
        val events: List<RunEvent> = listOf(
            act(1, "click", "tap", target = "com.x"),
            RunEvent.TaskEnded(400L, "failed", "button not found"),
        )
        assertEquals("Failed: button not found", TaskMemoryRecorder.record("try it", events, 0L, "id")!!.conclusion)
    }

    @Test fun sitesFromSitePrefixedTargetsAndObservedPlace() {
        val events: List<RunEvent> = listOf(
            act(1, "observe", "browse", target = "Site example.org"),
            read(1, "page", Place.site("other.net")),
            act(2, "submit", "send", target = "Site example.org"),
        )
        val m = TaskMemoryRecorder.record("check the site", events, 0L, "id")!!
        assertEquals(listOf("example.org", "other.net"), m.sites)
    }

    @Test fun goalAndConclusionAreClipped() {
        val longGoal = "x".repeat(500)
        val events: List<RunEvent> = listOf(act(1, "click", "tap", target = "com.x"), RunEvent.OutcomeJudged(1L, "done", "ok"))
        val m = TaskMemoryRecorder.record(longGoal, events, 0L, "id")!!
        assertTrue(m.goal.length <= 121) // 120 + ellipsis
    }
}

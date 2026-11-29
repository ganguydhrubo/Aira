package com.ganguydhrubo.aira.core.action

import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import com.ganguydhrubo.aira.core.safety.guard.OperationGuards
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.record.RunSink
import com.ganguydhrubo.aira.core.tool.FakeScreen
import com.ganguydhrubo.aira.core.tool.execute
import com.ganguydhrubo.aira.core.screen.uistate.ActionResult
import com.ganguydhrubo.aira.core.screen.uistate.ScreenPort
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.UiElement
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Gap between outward actions: the first does not wait, none when enough time has passed, other sites count separately, the gap has bounds and grows with the count; the execution entry waits accordingly, and the time waited is recorded as waiting. */
class OutwardPacingTest {
    private val limits = OutwardPacing.Limits()

    @Test fun firstActionOnASiteDoesNotWait() {
        val p = OutwardPacing.human(Random(1))
        assertEquals(0, p.waitBefore("example.com", 0))
        p.noteDone("example.com", 0)
        assertEquals(0, p.waitBefore("other.com", 10))
        assertEquals(0, OutwardPacing.Off.also { it.noteDone("example.com", 0) }.waitBefore("example.com", 1))
    }

    @Test fun gapIsWithinTheFirstRangeAndCountsElapsedTime() {
        repeat(50) { seed ->
            val p = OutwardPacing.human(Random(seed))
            p.noteDone("example.com", 1_000)
            val gap = p.waitBefore("example.com", 1_000)
            assertTrue("$gap", gap in limits.firstGapMs)
            // The time spent reading pages and thinking about the next step counts within the gap
            assertEquals(gap - 3_000, p.waitBefore("example.com", 4_000))
            assertEquals(0, p.waitBefore("example.com", 1_000 + gap))
        }
    }

    @Test fun gapGrowsWithCountAndNeverPassesTheCap() {
        val p = OutwardPacing.human(Random(3))
        var t = 0L
        for (n in 1..40) {
            p.noteDone("example.com", t)
            val gap = p.waitBefore("example.com", t)
            val lo = (limits.firstGapMs.first + (n - 1) * limits.perActionMs.first).coerceAtMost(limits.maxGapMs)
            assertTrue("action $n: $gap", gap in lo..limits.maxGapMs)
            t += gap
        }
    }

    @Test fun oldActionsFallOutOfTheWindow() {
        val p = OutwardPacing.human(Random(5), OutwardPacing.Limits(windowMs = 60_000))
        p.noteDone("example.com", 0)
        assertEquals(0, p.waitBefore("example.com", 61_000))
    }

    @Test fun sitesAreRegistrableDomainsOnTheWebAndPackagesOnThePhone() {
        assertEquals("example.com", OutwardPacing.siteOf("www.example.com", web = true))
        assertEquals("example.com", OutwardPacing.siteOf("m.example.com", web = true))
        assertEquals("com.chat.app", OutwardPacing.siteOf("com.chat.app", web = false))
        assertEquals(null, OutwardPacing.siteOf(null, web = false))
    }

    /** One screen: one "Contact now" and one ordinary button; records what was tapped. */
    private class GreetPage : ScreenPort by FakeScreen() {
        val taps = mutableListOf<String>()
        private val shown = listOf(
            UiElement("@e1", "button", "Contact now", 900, 300, listOf(800, 100, 999, 160), null, true, false, false),
            UiElement("@e2", "button", "Next", 900, 1300, listOf(800, 500, 999, 560), null, true, false, false),
        )
        override suspend fun snapshot() = ScreenSnapshot("s1", "com.jobs", shown, 1080, 2400)
        override suspend fun peek() = snapshot()
        override suspend fun tapRef(ref: String, snapshotId: String) = ActionResult.Ok(changed = true).also { taps += ref }
    }

    // In autonomous execution the gap is still kept by the judgement: before the second "Contact now" wait the full gap, recorded as this call's wait and not counted in action time; ordinary taps do not wait
    @Test fun executorWaitsBetweenOutwardTapsAndRecordsTheWait() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val screen = GreetPage()
        val tools = toolDispatcher(screen)
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val pacing = OutwardPacing.human(Random(9))
        val executor = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = ActionRecorder(sink, { currentTime }), autonomous = true, pacing = pacing)
        suspend fun tap(id: String, ref: String) = executor.run(Part.ToolCall(id, "phone_tap", """{"ref":"$ref","snapshotId":"s1"}"""), Origin.Model(1))
        tap("c1", "@e1")
        val gap = pacing.waitBefore("com.jobs", currentTime)
        assertTrue("$gap", gap in limits.firstGapMs)
        val before = currentTime
        tap("c2", "@e2")
        val spent = currentTime - before
        tap("c3", "@e1")
        assertEquals(listOf("@e1", "@e2", "@e1"), screen.taps)
        val results = events.filterIsInstance<RunEvent.ToolResult>().associateBy { it.callId }
        assertEquals(0L, results.getValue("c1").waitMs)
        assertEquals(0L, results.getValue("c2").waitMs)
        // Time spent by an ordinary tap counts within the gap, and only the shortfall is made up
        assertEquals(gap - spent, results.getValue("c3").waitMs)
        assertTrue(results.getValue("c3").durationMs < results.getValue("c3").waitMs)
        // The activity marks which ones were outward actions: after a stop, it is used to count how many were sent when explaining what was done
        val outward = events.filterIsInstance<RunEvent.Activity>().associate { it.callId to it.outward }
        assertEquals(mapOf("c1" to true, "c2" to false, "c3" to true), outward)
    }
}

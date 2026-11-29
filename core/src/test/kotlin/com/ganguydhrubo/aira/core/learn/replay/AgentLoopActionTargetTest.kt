package com.ganguydhrubo.aira.core.learn.replay

import com.ganguydhrubo.aira.core.agent.AgentLoop
import com.ganguydhrubo.aira.core.agent.FakeModel
import com.ganguydhrubo.aira.core.agent.SpeedFlags
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.record.RunSink
import com.ganguydhrubo.aira.core.screen.uistate.ActionResult
import com.ganguydhrubo.aira.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.ganguydhrubo.aira.core.assembly.toolDispatcher

class AgentLoopActionTargetTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("a${++seq}", name, args)
    private fun reply(c: Part.ToolCall) = ModelReply(listOf(c), StopReason.ToolUse, null)

    private fun events(flags: SpeedFlags, result: ActionResult): List<RunEvent> {
        val screen = FakeScreen().also { it.result = result }
        val m = FakeModel(
            reply(call("phone_observe")),
            reply(call("phone_tap", """{"ref":"@e1","snapshotId":"snap1"}""")),
            com.ganguydhrubo.aira.core.testing.answerReply("Done"),
        )
        val got = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { got += e }; override fun media(mediaId: Int, png: ByteArray) {} }
        runBlocking { AgentLoop(m, toolDispatcher(screen), "BASE", sink = sink, confirmations = null, flags = flags).run("tap search") }
        return got
    }

    @Test fun emitsActionTargetAfterWriteWhenReplayOn() {
        val t = events(SpeedFlags(replay = true), ActionResult.Ok(changed = true)).filterIsInstance<RunEvent.ActionTarget>().single()
        assertEquals("phone_tap", t.tool); assertEquals(2, t.step); assertTrue(t.effective)
        assertEquals(Selector("button", "Search", "a:id/s", listOf(0, 0, 999, 100), 0, uniqueAtRecord = true), t.target)
        assertEquals("com.x", t.before.packageName)
        // Paired with the tool result of the same call by call id
        val all = events(SpeedFlags(replay = true), ActionResult.Ok(changed = true))
        val at = all.filterIsInstance<RunEvent.ActionTarget>().single()
        assertTrue(at.callId != null)
        assertEquals(at.callId, all.filterIsInstance<RunEvent.ToolResult>().single { it.tool == "phone_tap" }.callId)
    }

    @Test fun ineffectiveWriteMarked() {
        assertFalse(events(SpeedFlags(replay = true), ActionResult.Ok(changed = false)).filterIsInstance<RunEvent.ActionTarget>().single().effective)
    }

    @Test fun nothingWhenReplayOff() {
        assertTrue(events(SpeedFlags.OFF, ActionResult.Ok(changed = true)).none { it is RunEvent.ActionTarget })
    }

    @Test fun batchSubStepsEmitActionTargetsAndFrames() {
        val m = FakeModel(
            reply(call("phone_observe")),
            reply(Part.ToolCall("b", "do_steps", """{"steps":[{"tool":"phone_tap","args":{"ref":"@e1","snapshotId":"p1"}},{"tool":"phone_back","args":{}},{"tool":"wait","args":{"seconds":0.2}}]}""")),
            com.ganguydhrubo.aira.core.testing.answerReply("Done"),
        )
        val got = mutableListOf<RunEvent>()
        val shots = mutableListOf<Int>()
        val sink = object : RunSink { override fun event(e: RunEvent) { got += e }; override fun media(mediaId: Int, png: ByteArray) { shots += mediaId } }
        val screen = FakeScreen().also { it.result = ActionResult.Ok(changed = true) }
        runBlocking {
            AgentLoop(m, toolDispatcher(screen, recordFrames = true, inlineScreen = true), "BASE", sink = sink, confirmations = null,
                flags = SpeedFlags(replay = true, batchSteps = true, inlineScreen = true)).run("tap search")
        }
        val targets = got.filterIsInstance<RunEvent.ActionTarget>().filter { it.source == "batch" }
        assertEquals(listOf("phone_tap", "phone_back"), targets.map { it.tool })
        assertEquals(listOf("b.1", "b.2"), targets.map { it.callId })
        assertEquals("Search", targets[0].target!!.name)
        assertFalse(targets.any { it.incomplete })
        // Each sub-step that changed the screen stores a frame (wait has no screen), and the tool result carries the id
        val subResults = got.filterIsInstance<RunEvent.ToolResult>().filter { it.source == "batch" }
        assertEquals(2, subResults.count { it.screenshotId != null })
        assertTrue(shots.containsAll(subResults.mapNotNull { it.screenshotId }))
        assertEquals(subResults.mapNotNull { it.screenshotId }, got.filterIsInstance<RunEvent.Media>().map { it.mediaId }.filter { it in subResults.mapNotNull { r -> r.screenshotId } })
    }
}

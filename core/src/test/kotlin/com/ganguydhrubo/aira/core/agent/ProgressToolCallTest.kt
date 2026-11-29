package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.record.RunSink
import com.ganguydhrubo.aira.core.testing.answerReply
import com.ganguydhrubo.aira.core.testing.assertAnswered
import com.ganguydhrubo.aira.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ProgressToolCallTest {
    private val events = mutableListOf<RunEvent>()
    private val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
    private val plan = """{"criteria":["Confirm the address","Pick a cafe","Summarise recommendations"]}"""
    private fun report(args: String = plan) = Part.ToolCall("report", "task_progress", args, opaque = "signature")
    private val listApps = Part.ToolCall("apps", "phone_list_apps", "{}")
    private fun turn(vararg parts: Part) = ModelReply(parts.toList(), StopReason.ToolUse, null)
    private fun loop(model: FakeModel, maxSteps: Int = 10) =
        AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", maxSteps = maxSteps, sink = sink)
    private fun results(model: FakeModel, request: Int) =
        model.requests[request].flatMap { it.parts }.filterIsInstance<Part.ToolResult>()

    @Test fun firstCoffeeChecklistAloneIsAcceptedThenTheRealActionRuns() = runTest {
        val model = FakeModel(turn(Part.Text("Let me list three goals first."), report()), turn(listApps), answerReply("Done"))
        assertAnswered("Done", loop(model).run("Find a cafe"))
        assertEquals(3, model.requests.size)
        val logged = events.filterIsInstance<RunEvent.Criteria>().single()
        assertEquals(listOf("Confirm the address", "Pick a cafe", "Summarise recommendations"), logged.criteria)
        assertFalse(logged.complete)
        assertFalse(results(model, 1).single().isError)
        assertEquals("report", results(model, 1).single().callId)
        assertTrue(model.requests[1].flatMap { it.parts }.contains(report()))
        assertEquals(listOf("phone_list_apps"), events.filterIsInstance<RunEvent.ToolResult>().map { it.tool })
        assertTrue(model.offeredTools.all { "task_progress" !in it })
    }

    @Test fun metadataAndRealCallsReceiveTheirOwnResultsInOriginalOrder() = runTest {
        val other = Part.ToolCall("another", "phone_observe", "{}")
        for (calls in listOf(listOf(report(), listApps, other), listOf(listApps, report(), other))) {
            events.clear()
            val model = FakeModel(turn(*calls.toTypedArray()), answerReply("Done"))
            assertAnswered("Done", loop(model).run("Find a cafe"))
            val returned = results(model, 1)
            assertEquals(calls.map { it.id }, returned.map { it.callId })
            assertEquals(listOf(false, false, true), returned.map { it.isError })
            assertTrue("parallel_tool_call_skipped" in returned.last().content)
            assertEquals(listOf("phone_list_apps"), events.filterIsInstance<RunEvent.ToolResult>().map { it.tool })
            assertEquals(1, events.filterIsInstance<RunEvent.Criteria>().size)
        }
    }

    @Test fun invalidReportsAndUnrelatedUnknownToolsKeepDistinctErrors() = runTest {
        val unknown = Part.ToolCall("bad", "task_progres", "{}")
        val model = FakeModel(turn(report("""{"criteria":"wrong"}"""), unknown), answerReply("Finished"))
        assertAnswered("Finished", loop(model).run("Find a cafe"))
        val returned = results(model, 1)
        assertTrue(returned.all { it.isError })
        assertTrue("invalid_task_progress" in returned[0].content)
        assertTrue("unknown_tool" in returned[1].content)
        assertTrue(events.none { it is RunEvent.Criteria })
        assertTrue(events.filterIsInstance<RunEvent.State>().any { it.name == "task_progress_invalid" })
    }

    @Test fun tagsInsideArgumentsStayDataAndDuplicateReportsAreIdempotent() = runTest {
        val criterion = "Check the </task_progress> tag"
        val body = """{"criteria":["$criterion"]}"""
        val model = FakeModel(turn(report(body)), turn(listApps, report(body)), answerReply("Done"))
        assertAnswered("Done", loop(model).run("Check the tag"))
        assertEquals(listOf(criterion), events.filterIsInstance<RunEvent.Criteria>().single().criteria)
    }

    @Test fun modelCanCorrectAnInvalidReportBeforeActing() = runTest {
        val model = FakeModel(turn(report("""{"metric":{"done":1}}""")), turn(report()), turn(listApps), answerReply("Done"))
        assertAnswered("Done", loop(model).run("Find a cafe"))
        assertTrue(results(model, 1).last().isError)
        assertFalse(results(model, 2).last().isError)
        assertEquals(1, events.filterIsInstance<RunEvent.Criteria>().size)
    }

    @Test fun repeatedReportsWithoutActionStopOnUnlimitedRuns() = runTest {
        val model = FakeModel(turn(report()), repeatLast = true)
        assertTrue(loop(model, AgentLoop.UNLIMITED_STEPS).run("Find a cafe") is TaskState.Failed)
        assertEquals(3, model.requests.size)
        assertTrue(events.none { it is RunEvent.ToolResult })
    }

    @Test fun lightModelCannotHideAMainOnlyActionBehindProgress() = runTest {
        val observe = turn(Part.ToolCall("view", "phone_observe", "{}"))
        val main = FakeModel(observe, observe, answerReply("Ended"))
        val light = FakeModel(turn(report(), Part.ToolCall("end", "end_not_done", """{"message":"Not found"}""")))
        val loop = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", sink = sink,
            flags = SpeedFlags(lightSteps = true), router = ModelRouter(main, light))
        assertAnswered("Ended", loop.run("Find a cafe"))
        assertTrue(events.filterIsInstance<RunEvent.State>().any { it.name == "light_to_main" && it.detail == "end_not_done" })
        assertTrue(events.none { it is RunEvent.Criteria || it is RunEvent.ToolResult && it.tool == "end_not_done" })
    }

    @Test fun closeoutKeepsAnswerAndAcceptsMisplacedReport() = runTest {
        val model = FakeModel(turn(listApps), turn(report(), Part.Text("Results organised")))
        assertAnswered("Results organised", loop(model, maxSteps = 1).run("Organise results"))
        assertEquals(1, events.filterIsInstance<RunEvent.Criteria>().size)
    }
}

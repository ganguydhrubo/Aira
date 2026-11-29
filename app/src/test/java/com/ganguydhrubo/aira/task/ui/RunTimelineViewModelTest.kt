package com.ganguydhrubo.aira.task.ui

import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.core.safety.guard.GuardVerdict
import com.ganguydhrubo.aira.core.safety.guard.Severity
import com.ganguydhrubo.aira.core.run.record.Redactor
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.record.RunHandle
import com.ganguydhrubo.aira.record.RunStore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.ganguydhrubo.aira.core.assembly.knownTools
import com.ganguydhrubo.aira.core.tool.Verb
import com.ganguydhrubo.aira.ui.ToolLabels

class RunTimelineViewModelTest {
    @get:Rule val texts = PlainTexts()

    @get:Rule val tmp = TemporaryFolder()

    private var clock = 1_760_000_000_000L
    private val store by lazy { RunStore(tmp.root.resolve("files"), { null }, 30, { clock }) { it } }

    private fun run(goal: String, block: RunHandle.() -> Unit): String {
        val h = store.open(goal)
        h.block()
        h.close()
        return h.runId
    }

    private fun ready(runId: String) = RunTimelineViewModel(store, runId).load() as TimelineUi.Ready

    @Test fun recordedGoalsKeepTheirConfirmationsAfterTheTaskEnds() {
        val criteria = listOf("Confirm the address", "Confirm the shop name", "Give a recommendation")
        val id = run("Find a cafe") {
            event(RunEvent.Criteria(clock, criteria, emptyList(), confirmedIds = setOf(1)))
            event(RunEvent.Criteria(clock, criteria, emptyList(), complete = true, confirmedIds = setOf(1, 2, 3)))
            event(RunEvent.TaskEnded(clock, "succeeded", "Recommend a latte"))
        }
        assertEquals(criteria, ready(id).header.criteria)
        assertEquals(setOf(1, 2, 3), ready(id).header.confirmedIds)
        val old = run("Old task") { event(RunEvent.Criteria(clock, criteria, emptyList())) }
        assertNull(ready(old).header.confirmedIds)
    }

    /** While the task is still running and has no end event yet it counts as "in progress": the page rereads every second and stops once it finishes. */
    @Test fun anUnfinishedRunOfALiveTaskReadsAsRunning() {
        val h = store.open("Open settings")
        store.append(h.runId, RunEvent.ModelReply(clock + 1_000, 1, "", null, null, 500, 10, 0, 900, repliedAtMs = clock + 1_000))
        val live = RunTimelineViewModel(store, h.runId, alive = { it == h.runId }).load() as TimelineUi.Ready
        assertTrue("not ended counts as running", live.header.running)
        store.append(h.runId, RunEvent.TaskEnded(clock + 2_000, "succeeded", "Done"))
        val done = RunTimelineViewModel(store, h.runId, alive = { it == h.runId }).load() as TimelineUi.Ready
        assertFalse("no rereading after it ends", done.header.running)
    }

    /** No end record and the task is no longer there (process killed, record not fully written): counts as ended, and is not reread every second. */
    @Test fun anUnfinishedRunWhoseTaskIsGoneIsNotRunning() {
        val h = store.open("Open settings")
        store.append(h.runId, RunEvent.ModelReply(clock + 1_000, 1, "", null, null, 500, 10, 0, 900, repliedAtMs = clock + 1_000))
        val gone = RunTimelineViewModel(store, h.runId, alive = { false }).load() as TimelineUi.Ready
        assertFalse(gone.header.running)
        val other = RunTimelineViewModel(store, h.runId, alive = { it == "another-run" }).load() as TimelineUi.Ready
        assertFalse("another task running does not count for this one", other.header.running)
    }

    @Test fun usedMemoryAppearsInProcessHeader() {
        val id = run("Summary") { event(RunEvent.MemoryUsed(clock, listOf("m1", "m2"))) }
        val ui = RunTimelineViewModel(store, id, resolveMemory = { ids -> ids.map { "Memory $it" } }).load() as TimelineUi.Ready
        assertEquals(listOf("Memory m1", "Memory m2"), ui.header.usedMemory)
    }

    @Test fun headerCarriesRunMetrics() {
        val id = run("Check the weather") {
            event(RunEvent.TaskStarted(clock, "Check the weather", "m1"))
            event(RunEvent.ModelReply(clock + 3_000, 1, "", null, null, 1_000, 100, 0, 2_500, repliedAtMs = clock + 3_000))
            event(RunEvent.TaskEnded(clock + 4_000, "succeeded", "Sunny"))
        }
        val m = ready(id).header.metrics!!
        assertEquals(id, m.runId)
        assertEquals(4_000L, m.totalMs)
        assertEquals(3_000L, m.firstFeedbackMs)
        assertEquals(1, m.modelCalls)
    }

    @Test fun headerCarriesTheStepLimit() {
        val limited = run("Check the weather") {
            event(RunEvent.TaskStarted(clock, "Check the weather", "m1", stepLimit = 60))
            event(RunEvent.TaskEnded(clock + 1_000, "succeeded", "Sunny"))
        }
        assertEquals(60, ready(limited).header.stepLimit)
        val unlimited = run("Check the battery") {
            event(RunEvent.TaskStarted(clock, "Check the battery", "m1"))
            event(RunEvent.TaskEnded(clock + 1_000, "succeeded", "85%"))
        }
        assertNull(ready(unlimited).header.stepLimit)
    }

    @Test fun headerCarriesTheTokenBudgetAndUsesAllMeteredCallsWhenAvailable() {
        val id = run("Check the weather") {
            event(RunEvent.TaskStarted(clock, "Check the weather", "m1", tokenBudget = 500_000))
            event(RunEvent.ModelReply(clock + 1_000, 1, "", null, null, 100, 20, 0, 900, repliedAtMs = clock + 1_000))
            event(RunEvent.ModelCalls(clock + 2_000, calls = 3, unreported = 0,
                inputTokens = 300, outputTokens = 80, cachedTokens = 40, httpCalls = 3, httpUnreported = 0))
            event(RunEvent.TaskEnded(clock + 3_000, "succeeded", "Sunny"))
        }
        val header = ready(id).header
        assertEquals(500_000L, header.tokenBudget)
        assertEquals("main loop and side calls summed; cached input is not added again", 380L, header.tokensUsed)

        val legacy = run("Old record") {
            event(RunEvent.TaskStarted(clock, "Old record", "m1", tokenBudget = 100_000))
            event(RunEvent.ModelReply(clock + 1_000, 1, "", null, null, 100, 20, 0, 900, repliedAtMs = clock + 1_000))
            event(RunEvent.TaskEnded(clock + 2_000, "succeeded", "Done"))
        }
        assertEquals("an old record without a total event falls back to the main loop tokens", 120L, ready(legacy).header.tokensUsed)
        assertNull(ready(legacy).header.metrics!!.allInputTokens)
    }

    /** The wrap-up round after the steps run out is recorded as step limit plus one: it is not counted when showing how many steps were used, so "4 / 3" never appears. */
    @Test fun stepsUsedNeverExceedsTheLimit() {
        val id = run("Track a parcel") {
            event(RunEvent.TaskStarted(clock, "Track a parcel", "m1", stepLimit = 3))
            (1..4).forEach { step -> event(RunEvent.ModelReply(clock + step * 1_000L, step, "", null, null, 500, 10, 0, 900, repliedAtMs = clock + step * 1_000L)) }
            event(RunEvent.TaskEnded(clock + 5_000, "failed", "Reached the 3-step limit"))
        }
        assertEquals(3, ready(id).header.stepsUsed)
        val early = run("Check the battery") {
            event(RunEvent.TaskStarted(clock, "Check the battery", "m1", stepLimit = 30))
            event(RunEvent.ModelReply(clock + 1_000, 1, "", null, null, 500, 10, 0, 900, repliedAtMs = clock + 1_000))
            event(RunEvent.ModelReply(clock + 2_000, 2, "85%", null, null, 500, 10, 0, 900, repliedAtMs = clock + 2_000))
            event(RunEvent.TaskEnded(clock + 3_000, "succeeded", "85%"))
        }
        assertEquals(2, ready(early).header.stepsUsed)
    }

    @Test fun groupsEventsIntoSteps() {
        val long = "a".repeat(100)
        val id = run("Check the battery") {
            event(RunEvent.TaskStarted(clock, "Check the battery", "m1"))
            event(RunEvent.Criteria(clock, listOf("See the battery percentage"), emptyList()))
            event(RunEvent.ModelReply(clock, 1, long, "phone_launch_app", """{"package":"com.android.settings"}""", 10, 1, null))
            event(RunEvent.ToolResult(clock, 1, "phone_launch_app", """{"ok":true}""", true, null))
            event(RunEvent.ModelReply(clock, 2, "Take a look", "phone_observe", "{}", 10, 1, null))
            event(RunEvent.ToolResult(clock, 2, "phone_observe", """{"ok":true,"elements":[]}""", null, 1))
            media(1, byteArrayOf(1, 2, 3))
            event(RunEvent.Media(clock, 1, 2, "com.android.settings"))
            event(RunEvent.ModelReply(clock, 3, "", "phone_tap", """{"ref":"@e3"}""", 10, 1, null))
            event(RunEvent.ToolResult(clock, 3, "phone_tap", """{"ok":true}""", false, null))
            event(RunEvent.ModelReply(clock, 4, "", "phone_tap", """{"ref":"@e9"}""", 10, 1, null))
            event(RunEvent.ToolResult(clock, 4, "phone_tap", """{"ok":false,"error":"ref_expired","message":"x"}""", null, null))
            clock += 65_000
            event(RunEvent.TaskEnded(clock, "succeeded", "85%"))
        }
        val ui = ready(id)
        assertEquals(listOf(1, 2, 3, 4), ui.steps.map { it.step })
        val (launch, look, tap, stale) = ui.steps
        assertEquals(long, launch.said)
        assertEquals("Open app", launch.tool)
        assertEquals("com.android.settings", launch.detail)
        assertEquals("Worked", launch.result)
        assertEquals("Look at screen", look.tool)
        assertEquals(1, look.screenshotId)
        assertTrue(store.screen(id, 1)!!.isFile)
        assertEquals("No change", tap.result)
        assertEquals("Error: Screen changed; needs a fresh look", stale.result)
        assertNull(launch.screenshotId)

        val h = ui.header
        assertEquals("Check the battery", h.goal)
        assertEquals(listOf("See the battery percentage"), h.criteria)
        assertEquals("Done", h.outcome)
        assertEquals("1 min 5 s", h.duration)
        assertEquals(4, h.modelCalls)
        assertEquals("Not checked", h.verdict)
    }

    @Test fun rejectedLightReplyCountsAsCallButNotStep() {
        val id = run("Check the battery") {
            event(RunEvent.ModelReply(clock, 1, "", "phone_observe", "{}", 10, 1, null, model = "light", role = "light_rejected"))
            event(RunEvent.ModelReply(clock, 1, "", "phone_tap", """{"ref":"@e3"}""", 10, 1, null, model = "main", role = "main"))
            event(RunEvent.ToolResult(clock, 1, "phone_tap", """{"ok":true}""", true, null))
            event(RunEvent.TaskEnded(clock, "succeeded", "85%"))
        }
        val ui = ready(id)
        assertEquals(2, ui.header.modelCalls)
        // An observe that was reassigned does not enter the steps: this step shows the main model's tap
        assertEquals(ToolLabels(knownTools()).label("phone_tap"), ui.steps.single().tool)
    }

    @Test fun stepTimingIncludesModelRetryAndToolWithoutCountingBatchChildrenTwice() {
        val id = run("Repeated actions") {
            event(RunEvent.ModelReply(clock, 1, "", "phone_observe", "{}", null, null, null,
                latencyMs = 1_200, role = "light_rejected"))
            event(RunEvent.ModelReply(clock, 1, "", "do_steps", "{}", null, null, null,
                latencyMs = 2_300, retryWaitMs = 500))
            event(RunEvent.ToolResult(clock, 1, "phone_tap", """{"ok":true}""", true, null,
                durationMs = 700, source = "batch"))
            event(RunEvent.ToolResult(clock, 1, "phone_type_text", """{"ok":true}""", true, null,
                durationMs = 900, source = "batch"))
            event(RunEvent.ToolResult(clock, 1, "do_steps", """{"ok":true}""", true, null,
                durationMs = 2_000, source = "model"))
        }
        val timing = ready(id).steps.single().timing
        assertEquals(4_000L, timing.modelMs)
        assertEquals(2_000L, timing.toolMs)
        assertEquals(500L, timing.retryMs)
        assertEquals(6_000L, timing.totalMs)
        assertEquals("about 6.0 s · model 4.0 s · action 2.0 s · incl. retries 500 ms",
            RunTimelineViewModel.timingLabel(timing))
    }

    @Test fun replayTimingAndLegacyMissingTimingAreLabeledHonestly() {
        val replay = run("Replay") {
            event(RunEvent.ToolResult(clock, 1, "phone_tap", """{"ok":true}""", true, null,
                durationMs = 850, source = "replay"))
        }
        assertEquals("action 850 ms", RunTimelineViewModel.timingLabel(ready(replay).steps.single().timing))

        val legacy = run("Old record") {
            event(RunEvent.ModelReply(clock, 1, "", "phone_tap", "{}", null, null, null))
            event(RunEvent.ToolResult(clock, 1, "phone_tap", """{"ok":true}""", true, null))
        }
        assertEquals("Time not recorded", RunTimelineViewModel.timingLabel(ready(legacy).steps.single().timing))
        assertNull(ready(legacy).steps.single().timing.totalMs)
    }

    @Test fun activitiesMergeReadsAndKeepActionsSeparate() {
        val id = run("Check the page and act") {
            event(RunEvent.ModelReply(clock, 1, "", "do_steps", "{}", 10, 1, null))
            repeat(3) { i ->
                event(RunEvent.Activity(clock, 1, "observe", "web_read_page", "example.com", "completed", listOf(i + 1), callId = "r$i"))
            }
            event(RunEvent.Activity(clock, 1, "act", "web_tap", "example.com", "done", callId = "a1"))
            event(RunEvent.Activity(clock, 1, "act", "web_tap", "example.com", "no_effect", callId = "a2"))
        }
        val rows = ready(id).steps.single().activities
        assertEquals(3, rows.size)
        assertEquals(3, rows[0].count)
        assertEquals(listOf(1, 2, 3), rows[0].obsIds)
        assertEquals(listOf("act", "act"), rows.drop(1).map { it.kind })
    }

    /** Calls to an external MCP connector get their own row, labelled with the name configured for the connector; ordinary reads are still merged. */
    @Test fun mcpCallShowsTheConnectorName() {
        val id = run("Check notes") {
            event(RunEvent.ModelReply(clock, 1, "", "mcp_demo__search", "{}", 10, 1, null))
            event(RunEvent.Activity(clock, 1, "observe", "web_read_page", "example.com", "completed", listOf(1), callId = "r1"))
            event(RunEvent.Activity(clock, 1, "act", "mcp_demo__search", null, "completed", callId = "m1", mcpConnector = "Team notes"))
        }
        val rows = ready(id).steps.single().activities
        assertEquals(2, rows.size)
        assertEquals("observe", rows[0].kind)
        assertEquals("mcp", rows[1].kind)
        assertEquals("Called Team notes via MCP", rows[1].label)
    }

    @Test fun showsVerifierAndGuardTags() {
        // Use the guard's own serialization to build the result, as AgentLoop does
        fun withGuard(vararg v: GuardVerdict) =
            JsonObject(mapOf("ok" to JsonPrimitive(true), "guard" to JsonArray(v.map { it.toJson() }))).toString()
        val warn = withGuard(GuardVerdict("no_progress", Severity.Warn, buildJsonObject { put("same", 3) }))
        val stop = withGuard(GuardVerdict("repeating_action", Severity.Stop, buildJsonObject { put("code", "x"); put("n", 3) }))
        // It is recognised even when the key order changes
        val reordered = """{"ok":true,"guard":[{"evidence":{"a":1},"severity":"warn","code":"too_many_failures"},{"severity":"warn","code":"brand_new"}]}"""
        val id = run("Send a message") {
            event(RunEvent.ModelReply(clock, 1, "", "phone_scroll", "{}", null, null, null))
            event(RunEvent.ToolResult(clock, 1, "phone_scroll", warn, false, null))
            event(RunEvent.ModelReply(clock, 2, "", "phone_scroll", "{}", null, null, null))
            // A truncated result is no longer valid JSON, and the label is still recognised
            event(RunEvent.ToolResult(clock, 2, "phone_scroll", RunEvent.clip(stop + " ".repeat(RunEvent.MAX_FIELD)), false, null))
            event(RunEvent.ModelReply(clock, 4, "", "phone_tap", "{}", null, null, null))
            event(RunEvent.ToolResult(clock, 4, "phone_tap", reordered, null, null))
            event(RunEvent.ModelReply(clock, 5, "", "phone_tap", "{}", null, null, null))
            event(RunEvent.ToolResult(clock, 5, "phone_tap", """{"ok":false,"error":"some_new_code"}""", null, null))
            event(RunEvent.ModelReply(clock, 6, "", "memory_save", "{}", null, null, null))
            event(RunEvent.ToolResult(clock, 6, "memory_save", """{"ok":false,"error":"content_not_from_user","message":"m","recoverable":false,"counts_as_failure":false}""", null, null))
            event(RunEvent.ModelReply(clock, 7, "", "skill_save", "{}", null, null, null))
            event(RunEvent.ToolResult(clock, 7, "skill_save", """{"ok":false,"error":"sensitive","message":"m","recoverable":false}""", null, null))
            event(RunEvent.ModelReply(clock, 3, "Done", "finish", """{"answer":"x"}""", null, null, null))
            event(RunEvent.Verifier(clock, "fail", "{}"))
            event(RunEvent.ToolResult(clock, 3, "finish", """{"ok":false,"error":"verification_failed"}""", null, null))
            event(RunEvent.TaskEnded(clock, "failed", "Stopped safely"))
        }
        val ui = ready(id)
        assertEquals(listOf(Tag("Guard warning: Screen isn’t changing", TagTone.Warn)), ui.steps[0].tags)
        assertEquals(listOf(Tag("Guard stopped: Repeating the same action", TagTone.Bad)), ui.steps[1].tags)
        assertEquals(listOf(Tag("Check failed", TagTone.Bad)), ui.steps.single { it.step == 3 }.tags)
        val four = ui.steps.single { it.step == 4 }
        assertEquals(listOf(Tag("Guard warning: Actions keep failing", TagTone.Warn), Tag("Guard warning", TagTone.Warn)), four.tags)
        assertEquals("Error", ui.steps.single { it.step == 5 }.result)
        // Withheld by the rules does not count as an error: it does not carry "Error" (the UI marks a step as failed by this prefix), it says it was withheld and why; the tool uses the name shown on screen
        val declined = ui.steps.single { it.step == 6 }
        assertEquals("Not written: not your own words", declined.result)
        assertEquals("Write to memory", declined.tool)
        // The same error code, with no "does not count as failure" note in the result (saving a skill), still counts as an error as before
        assertEquals("Error", ui.steps.single { it.step == 7 }.result)
        assertFalse(ui.toString().contains("brand_new") || ui.toString().contains("some_new_code"))
        assertEquals("Check failed", ui.header.verdict)
        assertEquals("Not finished", ui.header.outcome)
    }

    @Test fun missingRunShowsExpired() {
        assertEquals(TimelineUi.Expired, RunTimelineViewModel(store, "20250101-000000-abcdef").load())
        assertEquals(TimelineUi.Expired, RunTimelineViewModel(store, "../../etc").load())
        val id = run("x") { event(RunEvent.TaskEnded(clock, "cancelled", "")) }
        tmp.root.resolve("files/runs/$id").deleteRecursively()
        assertEquals(TimelineUi.Expired, RunTimelineViewModel(store, id).load())
    }

    @Test fun maskedFieldsStayMasked() {
        val key = "sk-" + "a".repeat(30)
        val id = run("Sign in $key") {
            val args = Redactor.args(Verb.TypeText, """{"ref":"@e2","text":"hunter2"}""", secretField = true)
            event(RunEvent.ModelReply(clock, 1, Redactor.text("I typed the password $key"), "phone_type_text", args, null, null, null))
            event(RunEvent.ToolResult(clock, 1, "phone_type_text", """{"ok":true,"secret":true}""", true, null))
        }
        val ui = ready(id)
        val all = ui.toString()
        assertFalse(all.contains("hunter2"))
        assertFalse(all.contains(key))
        assertEquals(Redactor.MASK, ui.steps.single().detail)
        assertTrue(ui.steps.single().said.contains(Redactor.MASK))
        assertTrue(ui.header.goal.contains(Redactor.MASK))
        assertEquals("Didn’t end", ui.header.outcome)
    }
}

package com.ganguydhrubo.aira.core.cap.phone

import com.ganguydhrubo.aira.core.action.ActionExecutor
import com.ganguydhrubo.aira.core.action.ActionRecorder
import com.ganguydhrubo.aira.core.action.Origin
import com.ganguydhrubo.aira.core.action.execution
import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import com.ganguydhrubo.aira.core.screen.uistate.IdleScroll
import com.ganguydhrubo.aira.core.safety.guard.OperationGuards
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.run.record.RunSink
import com.ganguydhrubo.aira.core.tool.FakeScreen
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import com.ganguydhrubo.aira.core.tool.ToolExecution
import com.ganguydhrubo.aira.core.tool.execute
import com.ganguydhrubo.aira.core.screen.uistate.ActionResult
import com.ganguydhrubo.aira.core.screen.uistate.ScreenPort
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.UiElement
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Pacing within an app is hooked onto the execution entry: a single step and every step in a batch make up the dwell before the action, and how long it paused is recorded as the wait of this call;
 * "fast" does not pause; an app that limits browsing speed does not do the action once the screen cap is reached, reports page_limit, typing goes on as usual, and after the user answers it continues; gentle scrolls during the dwell go only into the run record.
 */
class AppDwellTest {
    /** One app: every tap changes a whole screen (six different pieces of content); it records taps, typing and how many gentle scrolls were made. */
    private class Pages(private val pkg: String = "com.slow") : ScreenPort by FakeScreen() {
        var page = 0
        val calls = mutableListOf<String>()
        private fun shown() = (1..6).map { i ->
            UiElement("@e$i", "text", "Item $i of screen $page", 540, 200 * i, listOf(0, 80 * i, 999, 80 * i + 60), null, true, i == 1, false)
        }
        override suspend fun snapshot() = ScreenSnapshot("s$page", pkg, shown(), 1080, 2400)
        override suspend fun peek() = snapshot()
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { calls += "tap"; page++; return ActionResult.Ok(changed = true) }
        override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult { calls += "type"; return ActionResult.Ok(changed = true) }
        override suspend fun back(): ActionResult { calls += "back"; page++; return ActionResult.Ok(changed = true) }
        override suspend fun idleScroll(fraction: Double): Boolean { calls += "idle"; return true }
    }

    private fun tools(screen: ScreenPort, pacing: AppPacing, idle: IdleScroll? = null): ToolDispatcher =
        toolDispatcher(screen, appPacing = { pacing }, appTempo = { if (it == "com.slow") AppTempo.CAREFUL else AppTempo.NORMAL }, appCapped = { it == "com.slow" }, appIdleScroll = { idle })

    private fun executor(t: ToolDispatcher) = ActionExecutor(t, OperationGuards(), null, gate = {}, recorder = ActionRecorder(RunSink.NONE))

    private suspend fun ActionExecutor.tap(t: ToolDispatcher): ToolExecution {
        val sid = t.execute(Part.ToolCall("o", "phone_observe", "{}")).content["snapshotId"]!!.jsonPrimitive.content
        return run(Part.ToolCall("t", "phone_tap", """{"ref":"@e2","snapshotId":"$sid"}"""), Origin.Model(1)).execution()
    }

    private fun ToolExecution.error() = (content["error"] as? JsonPrimitive)?.content

    @Test fun fastAddsNoDwell() = runTest {
        val screen = Pages()
        val t = tools(screen, OperatingPace.FAST.appPacing())
        val ex = executor(t)
        val start = currentTime
        repeat(5) { assertEquals(0L, ex.tap(t).waitMs) }
        // No screen cap either
        assertEquals(5, screen.page)
        assertEquals(0L, currentTime - start)
    }

    @Test fun perAppFastTempoSkipsDwellEvenWhenOthersWait() = runTest {
        // The dwell engine is on (other apps are waiting), and this app is overridden to "fast": no pause inside and the cap is not looked at
        val screen = Pages("com.quick")
        val t = toolDispatcher(screen, appPacing = { AppPacing.human(Random(3)) }, appTempo = { AppTempo.FAST }, appIdleScroll = { null })
        val ex = executor(t)
        val start = currentTime
        repeat(5) { assertEquals(0L, ex.tap(t).waitMs) }
        assertEquals(5, screen.page)
        assertEquals(0L, currentTime - start)
    }

    @Test fun eachActionWaitsAfterTheLastOneAndTheWaitIsRecorded() = runTest {
        val t = tools(Pages("com.plain"), OperatingPace.STANDARD.appPacing(Random(3)))
        val ex = executor(t)
        assertEquals(0L, ex.tap(t).waitMs)
        val before = currentTime
        val second = ex.tap(t)
        // The last tap changed a screen: the range for the new screen (standard)
        assertTrue("${second.waitMs}", second.waitMs in AppPacing.Limits().newScreenMs.first..AppPacing.Limits().maxDwellMs)
        assertTrue(currentTime - before >= second.waitMs)
        // Every step in a batch likewise pauses through the execution entry
        val sid = t.execute(Part.ToolCall("o", "phone_observe", "{}")).content["snapshotId"]!!.jsonPrimitive.content
        val typed = ex.run(Part.ToolCall("b1", "phone_type_text", """{"ref":"@e1","snapshotId":"$sid","text":"Hello"}"""), Origin.Batch(2)).execution()
        assertTrue("${typed.waitMs}", typed.waitMs > 0)
    }

    @Test fun carefulAppsStopAtTheScreenBudgetUntilTheUserAnswers() = runTest {
        val screen = Pages()
        val t = tools(screen, AppPacing(Random(1), screenCap = 3))
        val ex = executor(t)
        repeat(3) { assertEquals(JsonPrimitive(true), ex.tap(t).content["ok"]) }
        // Three screens have been changed: an action that changes the screen is not done, with an explanation of why it paused
        val stopped = ex.tap(t)
        assertEquals("page_limit", stopped.error())
        assertTrue(stopped.content["message"].toString(), stopped.content["message"].toString().contains("ask_user"))
        assertTrue(stopped.content["message"].toString().contains("Aira reached its per-task app screen budget"))
        val budget = stopped.content["navigationBudget"] as JsonObject
        assertEquals(JsonPrimitive("app_screens"), budget["scope"])
        assertEquals(JsonPrimitive("com.slow"), budget["target"])
        assertEquals(JsonPrimitive(3), budget["used"])
        assertEquals(JsonPrimitive(3), budget["limit"])
        assertEquals(3, screen.page)
        // Typing goes on as usual
        val sid = t.execute(Part.ToolCall("o", "phone_observe", "{}")).content["snapshotId"]!!.jsonPrimitive.content
        assertEquals(JsonPrimitive(true), ex.run(Part.ToolCall("y", "phone_type_text", """{"ref":"@e1","snapshotId":"$sid","text":"a"}"""), Origin.Model(1)).execution().content["ok"])
        // The user answered: carry on
        t.noteUserAnswer("Keep looking?", "Continue")
        assertEquals(JsonPrimitive(true), ex.tap(t).content["ok"])
        assertEquals(4, screen.page)
    }

    @Test fun ordinaryAppsHaveNoBudget() = runTest {
        val screen = Pages("com.plain")
        val t = tools(screen, AppPacing(Random(1), screenCap = 2))
        val ex = executor(t)
        repeat(4) { assertEquals(JsonPrimitive(true), ex.tap(t).content["ok"]) }
    }

    @Test fun idleScrollsHappenOnlyBeforeActionsThatDoNotAimAtAPlaceAndAreOnlyRecorded() = runTest {
        val screen = Pages()
        val t = tools(screen, AppPacing.human(Random(5)), IdleScroll(Random(6)))
        val ex = executor(t)
        ex.tap(t)
        // Before a tap by coordinates or index no scrolling is made
        ex.tap(t)
        assertTrue(screen.calls.none { it == "idle" })
        // Back is not by position on the screen: on a new screen after pausing long enough, a few gentle scrolls are made during the dwell, and only go into the run record
        val back = ex.run(Part.ToolCall("k", "phone_back", "{}"), Origin.Model(1)).execution()
        val idled = screen.calls.count { it == "idle" }
        assertTrue("$idled", idled > 0)
        assertEquals(JsonPrimitive(idled), back.record["idleScrolls"])
        assertTrue(back.content["idleScrolls"] == null)
    }
}

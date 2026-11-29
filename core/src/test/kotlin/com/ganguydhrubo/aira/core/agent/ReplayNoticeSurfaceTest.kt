package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.learn.replay.MemRoutes
import com.ganguydhrubo.aira.core.learn.replay.Notes
import com.ganguydhrubo.aira.core.learn.replay.PagedScreen
import com.ganguydhrubo.aira.core.learn.replay.RouteMatcher
import com.ganguydhrubo.aira.core.learn.replay.RouteStep
import com.ganguydhrubo.aira.core.learn.replay.Selector
import com.ganguydhrubo.aira.core.learn.replay.ui
import com.ganguydhrubo.aira.core.screen.uistate.ActionResult
import com.ganguydhrubo.aira.core.screen.uistate.ScreenPort
import com.ganguydhrubo.aira.core.testing.PromptSurface
import kotlinx.coroutines.runBlocking
import org.junit.Test
import com.ganguydhrubo.aira.core.assembly.toolDispatcher

/**
 * The notes given to the model when experience replay hands back, one per outcome, produced through the real AgentLoop and written into the golden as they are (prompt-surface/feedback-replay.txt).
 * The golden was generated on the code before the refactor: after the notes are assembled from the feedback directory they must be verbatim identical.
 */
class ReplayNoticeSurfaceTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall("m${++seq}", name, args)), StopReason.ToolUse, null)
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)

    private class FailingTap(base: PagedScreen) : ScreenPort by base {
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = ActionResult.Failed("obscured")
    }

    /** The note added to the conversation on handing back (the passage with "following before"). */
    private fun notice(screen: ScreenPort, route: com.ganguydhrubo.aira.core.learn.replay.Route = Notes.route()): String {
        val main = FakeModel(text("Written"))
        runBlocking {
            AgentLoop(main, toolDispatcher(screen), "BASE", flags = SpeedFlags(replay = true),
                routes = RouteMatcher(FakeModel(text("""{"route": 1, "slots": ["The weather is nice today"]}""")), MemRoutes(route), null)).run("Write in Notes that the weather is nice today")
        }
        return main.requests.first().flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }.single { "following a way that worked before" in it || "earlier way of doing this" in it }
    }

    @Test fun everyReplayOutcome() {
        val items = mutableListOf<Pair<String, String>>()
        items += "completed" to notice(Notes.screen())
        items += "diverged, not executed" to notice(Notes.screen().apply {
            pages["home"] = listOf(ui("@e4", "text", "Please log in first", listOf(0, 0, 999, 60), clickable = false))
        })
        items += "diverged, executed without effect" to notice(Notes.screen().apply { links.clear() })
        items += "diverged with error code" to notice(FailingTap(Notes.screen()))
        val send = Notes.steps.take(1) + RouteStep("phone_tap", "{}", Selector("button", "Place order", "n:id/send", listOf(0, 900, 300, 999), 0, true), Notes.homeA, Notes.editorA)
        items += "stopped for confirmation" to notice(Notes.screen().apply {
            pages["home"] = Notes.home + ui("@e5", "button", "Place order", listOf(0, 900, 300, 999), rid = "n:id/send")
        }, Notes.route(send))
        PromptSurface.check("feedback-replay", PromptSurface.entries(items))
    }
}

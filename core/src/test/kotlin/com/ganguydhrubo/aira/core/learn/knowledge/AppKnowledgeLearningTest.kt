package com.ganguydhrubo.aira.core.learn.knowledge

import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.FakeModel
import com.ganguydhrubo.aira.core.agent.RunOutcome
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.assembly.knownTools
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppKnowledgeLearningTest {
    private val store = KnowledgeStore(KnowledgeStore.loadBundled())
    private val app = store.byPackage("com.google.android.youtube")!!
    private val facts = "- The search box at the top of the home page opens the search page, and the results have two tabs: items and users.\n- The \"Me\" page has \"My listings\", which lists the items the user has put up for sale."
    private val unreviewed = TaskState.Succeeded("Viewed", verified = false, reviewed = false)

    /** [results] is the result of each step; all effective by default. */
    private fun events(vararg results: String = Array(5) { """{"ok":true}""" }, extra: List<RunEvent> = emptyList()): List<RunEvent> {
        val out = mutableListOf<RunEvent>()
        val names = listOf("phone_launch_app", "phone_tap", "phone_tap", "phone_scroll", "phone_tap", "phone_back", "phone_back")
        results.forEachIndexed { i, r ->
            val name = names[i]
            out += RunEvent.ModelReply(i.toLong(), i + 1, "", name,
                if (i == 0) """{"package":"com.google.android.youtube"}""" else """{"x":500,"y":500}""", null, null, null)
            out += RunEvent.ToolResult((i + 20).toLong(), i + 1, name, r, !r.contains("false") && !r.contains("unchanged"), null)
        }
        return out + extra
    }

    private fun model(reply: String) = FakeModel(ModelReply(listOf(Part.Text(reply)), StopReason.EndTurn, null))
    private fun request(m: FakeModel) = m.requests.single().single().parts.filterIsInstance<Part.Text>().single().text

    private fun draft(m: FakeModel, ev: List<RunEvent>, end: TaskState = unreviewed, outcome: RunOutcome = RunOutcome.Done,
        current: AppKnowledgeDraft? = null, goal: String = "Open YouTube") = runBlocking {
        AppKnowledgeDrafter(m).draft(AppRunInput("r1", goal, end, outcome, ev, knownTools()), app, store.builtIn(app.name), current, "d1", 5)
    }

    @Test fun doneRunAddsFactsWithExistingKnowledgeInRequest() {
        val m = model(facts)
        val d = draft(m, events())!!
        assertEquals(AppKnowledgeStage.Draft, d.stage)
        assertEquals("youtube", d.appName)
        assertEquals("YouTube", d.display)
        assertEquals(facts, d.markdown)
        assertFalse(d.lesson)
        assertNull(d.revises)
        val req = request(m)
        assertTrue(req, req.contains("Shorts")) // body of the bundled notes
        assertTrue(req, req.contains("phone_tap"))
    }

    @Test fun nothingWorthAddingYieldsNothing() {
        assertNull(draft(model("NONE"), events()))
        assertNull(draft(model("  "), events()))
    }

    @Test fun repliesThatAreNotAFactListAreRejected() {
        assertNull(draft(model("---\nname: youtube\n---\n## What it is\nYouTube."), events()))
        assertNull(draft(model("- Tap `phone_fly` on the search page to fly."), events()))
        assertNull(draft(model((1..20).joinToString("\n") { "- Fact number $it is written here." }), events()))
    }

    @Test fun revisionOfCurrentSupplement() {
        val current = AppKnowledgeDraft("d0", "youtube", "com.google.android.youtube", "- An old line.", "r0", AppKnowledgeStage.Trial, 1)
        val m = model(facts)
        val d = draft(m, events(), current = current)!!
        assertEquals("d0", d.revises)
        assertTrue(request(m).contains("An old line"))
        // After the change it equals the original: not a revision
        assertNull(draft(model("- An old line."), events(), current = current))
    }

    @Test fun failureReasonIsSentAsIs() {
        val bad = """{"ok":false,"error":"obscured"}"""
        val m = model("NONE")
        draft(m, events("""{"ok":true}""", bad, bad), TaskState.Failed("Could not find the \"My listings\" entry", FailKind.GaveUp), RunOutcome.Unknown)
        assertTrue(request(m), request(m).contains("Could not find the \"My listings\" entry"))
        assertTrue(request(m).contains("not_done"))
    }

    @Test fun verifiedNotesAndAPlainDoneRunAskNothing() {
        val verified = AppKnowledgeDraft("d0", "youtube", "com.google.android.youtube", "- An old line.", "r0", AppKnowledgeStage.Verified, 1)
        val m = model(facts)
        assertNull(draft(m, events(), current = verified))
        assertTrue(m.requests.isEmpty())
        // Bumpy ones are still requested
        val bad = """{"ok":false,"error":"obscured"}"""
        assertTrue(draft(model(facts), events("""{"ok":true}""", bad, bad), current = verified) != null)
    }

    @Test fun olderFullAppMdSupplementCanBeRevised() {
        val old = AppKnowledgeDraft("d0", "youtube", "com.google.android.youtube", "---\nname: youtube\n---\n## Screens\nThere is a search entry at the top of the home page.", "r0", AppKnowledgeStage.Trial, 1)
        assertEquals("- There is a search entry at the top of the home page.", AppKnowledgeDrafter.facts(old.markdown))
        val m = model("- There is a search entry at the top of the home page.\n- The \"Me\" page has \"My listings\".")
        assertEquals("d0", draft(m, events(), current = old)!!.revises)
        assertTrue(request(m).contains("- There is a search entry at the top of the home page."))
    }

    @Test fun revisionOnTrialShadowsThePreviousOne() {
        val v1 = AppKnowledgeDraft("v1", "youtube", "p", "- a", "r", AppKnowledgeStage.Verified, 1)
        val v2 = AppKnowledgeDraft("v2", "youtube", "p", "- b", "r", AppKnowledgeStage.Trial, 2, revises = "v1")
        assertEquals("v2", AppKnowledgeTrial.inUse(listOf(v1, v2), "youtube")?.id)
        assertEquals("v1", AppKnowledgeTrial.inUse(listOf(v1, v2.copy(stage = AppKnowledgeStage.Archived)), "youtube")?.id)
        assertEquals("v1", AppKnowledgeTrial.inUse(listOf(v1, v2.copy(stage = AppKnowledgeStage.Draft)), "youtube")?.id)
    }

    @Test fun failedAndBumpyRunsLearnLessons() {
        val bad = """{"ok":false,"error":"obscured"}"""
        val ok = """{"ok":true}"""
        // Not done: if given up or out of steps, learn after a few steps
        val gaveUp = model(facts)
        val lesson = draft(gaveUp, events(ok, bad, ok), TaskState.Failed("Could not find the \"My listings\" entry", FailKind.GaveUp), RunOutcome.Unknown)!!
        assertTrue(lesson.lesson)
        val req = request(gaveUp)
        assertTrue(req, req.contains("Outcome: not_done") && req.contains("obscured"))
        assertTrue(draft(model(facts), events(ok, ok, ok), TaskState.Succeeded("Only looked at part of it", verified = false, reviewed = false), RunOutcome.Partial)!!.lesson)
        // Done but bumpy: learn even if there are not enough actions
        val bumpy = draft(model(facts), events(ok, bad, bad))!!
        assertTrue(bumpy.lesson)
        assertTrue(draft(model(facts), events(ok, ok, ok, ok, ok, ok, ok), unreviewed)!!.lesson) // went back twice
    }

    @Test fun runsThatTeachNothingAboutTheAppAskNoModel() {
        val ok = """{"ok":true}"""
        val cases = listOf(
            Triple(events(), TaskState.Cancelled as TaskState, RunOutcome.Unknown),
            Triple(events(), unreviewed, RunOutcome.Unknown),
            Triple(events(), TaskState.Succeeded("ok", verified = false, note = "x"), RunOutcome.Done), // verification ran and did not pass
            Triple(events(), TaskState.Failed("Model error", FailKind.Model), RunOutcome.Unknown),
            Triple(events(ok, ok, ok), unreviewed, RunOutcome.Done), // went smoothly, too few actions
            Triple(events(ok, ok), TaskState.Failed("x", FailKind.GaveUp), RunOutcome.Unknown), // stopped after one or two steps
            Triple(events(extra = listOf(RunEvent.Takeover(50, "login", "skipped", 10, 0))), unreviewed, RunOutcome.Done),
            Triple(events(extra = listOf(RunEvent.Takeover(50, "payment", "user_finished", 10, 4))), unreviewed, RunOutcome.Done),
            Triple(events(extra = listOf(RunEvent.Replay(50, "r", 1, 3, true, ""))), unreviewed, RunOutcome.Done),
        )
        for ((ev, end, outcome) in cases) {
            val m = model(facts)
            assertNull("$end $outcome", draft(m, ev, end, outcome))
            assertTrue("$end $outcome", m.requests.isEmpty())
        }
    }

    @Test fun touchedAppsAreThoseActedIn() {
        val ev = events() + listOf(
            RunEvent.ModelReply(80, 9, "", "phone_launch_app", """{"package":"org.telegram.messenger"}""", null, null, null),
            RunEvent.ToolResult(81, 9, "phone_launch_app", """{"ok":true}""", true, null),
            RunEvent.ModelReply(82, 10, "", "phone_launch_app", """{"package":"com.unknown.app"}""", null, null, null),
            RunEvent.ToolResult(83, 10, "phone_launch_app", """{"ok":true}""", true, null),
        )
        assertEquals(listOf("youtube", "telegram"), AppKnowledgeDrafter.touched(ev, knownTools(), store).map { it.name })
    }

    @Test fun lessonsNeedTwoBadTrialsInARow() {
        val done = AppKnowledgeDraft("d1", "youtube", "p", facts, "r", AppKnowledgeStage.Trial, 1)
        assertEquals(AppKnowledgeStage.Verified, AppKnowledgeTrial.next(done, good = true).stage)
        assertEquals(AppKnowledgeStage.Archived, AppKnowledgeTrial.next(done, good = false).stage)
        val lesson = done.copy(lesson = true)
        val once = AppKnowledgeTrial.next(lesson, good = false)
        assertEquals(AppKnowledgeStage.Trial, once.stage)
        assertEquals(AppKnowledgeStage.Archived, AppKnowledgeTrial.next(once, good = false).stage)
        assertEquals(AppKnowledgeStage.Verified, AppKnowledgeTrial.next(once, good = true).stage)
    }
}

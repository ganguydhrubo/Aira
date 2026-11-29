package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeStore
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.screen.observation.Place
import com.ganguydhrubo.aira.core.tool.ToolExecution
import com.ganguydhrubo.aira.core.tool.Verb
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.ganguydhrubo.aira.core.testing.answerReply
import com.ganguydhrubo.aira.core.tool.FakeScreen
import com.ganguydhrubo.aira.core.screen.uistate.ActionResult
import com.ganguydhrubo.aira.core.screen.uistate.ScreenPort
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class TaskStagesTest {
    private val coffee = "I am meeting a friend for coffee today, so in Map search for the exact address, open Yum, find coffee shops within 1 km, find the most popular one and note down its name, then go to Say and summarise the top five notes about which coffee people recommend there."
    private val amap = "com.example.map"
    private val dianping = "com.example.yum"
    private val xhs = "com.example.say"
    // Ordinary words in the coffee request can also be launcher app names.
    private val installed = listOf(amap to "Map", dianping to "Yum", xhs to "Say",
        "example.search" to "Search", "example.notes" to "Notes")
    private fun stages(words: String) = TaskStages().apply { prepare(words, emptyList(), emptyList()) }
    /** The ordinal and label of the current stage, written out in full (the compact form drops long labels). */
    private fun TaskStage?.shown(): String? = this?.let { "${it.ordinal} ${it.label}".trim() }

    @Test fun coffeeFollowsTaskToolsWithoutAnyProgressReports() = runTest {
        var pkg = "android"
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun openApp(packageName: String, cold: Boolean): ActionResult {
                pkg = packageName
                return ActionResult.Ok()
            }
            override suspend fun snapshot() = ScreenSnapshot("page", pkg, emptyList(), 1080, 2400)
            override suspend fun peek() = snapshot()
        }
        fun launch(p: String) = ModelReply(listOf(Part.ToolCall(p, "phone_launch_app", """{"package":"$p"}""")), StopReason.ToolUse, null)
        val model = FakeModel(launch(amap), launch(dianping), launch(xhs), answerReply("Search finished"))
        val seen = mutableListOf<String>()
        lateinit var tracker: TaskStages
        tracker = TaskStages { seen += tracker.current.shown()!! }
        val end = AgentLoop(model, toolDispatcher(screen), "base", stages = tracker, reviewFinalAnswer = false,
            installedApps = { installed }, knowledge = KnowledgeStore(KnowledgeStore.loadBundled())).run(coffee)
        assertTrue(end.toString(), end is TaskState.Succeeded)
        assertEquals(listOf("1/3 Map", "2/3 Yum", "3/3 Say"), seen)
        assertEquals(4, model.requests.size)
    }

    @Test fun incidentalAppNamesAreNotNavigationButGenuinelyNamedNotesStillCount() {
        fun first(words: String, apps: List<Pair<String, String>> = installed): String? =
            TaskStages().apply { prepare(words, apps, emptyList()) }.current.shown()
        assertEquals("1/3 Map", first(coffee))
        assertEquals("1/3 Map", first(coffee, installed.filter { it.second != "Notes" }))
        assertEquals("1/3 Map", first(coffee, installed.filter { it.second != "Search" }))
        assertEquals("1/2 Notes", first("Open Notes to write an outline, then go to Say to look things up"))
        assertEquals("1/3 Map", first("Map Yum Say"))
        assertNull(first("Find a shop in Map or Yum, then go to Say to look things up"))
        assertNull(first("See what the difference is between Map, Yum and Say"))
        assertNull(first("Compare Map, Yum and Say: which one is better"))
    }

    @Test fun fallbackCanAdvanceAcrossKnownAppsEvenWhenTheModelNeverReportsAStage() = runTest {
        val tracker = TaskStages().apply { prepare("Help me find a cafe that is good for meeting", installed, emptyList()) }
        val model = FakeModel(answerReply("""[
            {"goal":"Confirm the address","label":"Find","app":"Map"},
            {"goal":"Pick a cafe","label":"Compare","app":"Yum"},
            {"goal":"Read the notes","label":"Check","app":"Say"},
            {"goal":"Sum up the recommendations","label":"Summarize","app":"Say"}]"""))
        tracker.planIfNeeded("Help me find a cafe that is good for meeting", model)
        fun observe(pkg: String, ok: Boolean = true) = tracker.action(Verb.Observe, buildJsonObject {},
            ToolExecution(buildJsonObject { put("ok", ok) }, place = Place.app(pkg)))
        assertEquals("1/4 Find", tracker.current.shown())
        observe(amap)
        observe(xhs)
        observe(dianping, ok = false)
        assertEquals("1/4 Find", tracker.current.shown())
        observe(dianping)
        assertEquals("2/4 Compare", tracker.current.shown())
        observe(amap)
        observe(xhs)
        repeat(3) { observe(xhs) }
        assertEquals("3/4 Check", tracker.current.shown())
        tracker.reported(4)
        assertEquals("4/4 Summarize", tracker.current.shown())
    }

    @Test fun onlyTaskOwnedEvidenceOfNextAppCanAdvanceAnExplicitPlan() {
        val tracker = TaskStages().apply { prepare(coffee, installed, emptyList()) }
        fun launch(p: String, failed: Boolean = false) = tracker.action(Verb.LaunchApp,
            buildJsonObject { put("package", p) }, ToolExecution(buildJsonObject { put("ok", !failed) }))
        fun observe(place: Place) = tracker.action(Verb.Observe, buildJsonObject {},
            ToolExecution(buildJsonObject { put("ok", true) }, place = place))
        launch(xhs)
        launch(dianping, failed = true)
        launch("android")
        tracker.reported(2)
        observe(Place.site(dianping))
        assertEquals(1, tracker.current!!.number)
        observe(Place.app(dianping))
        launch(amap)
        assertEquals("2/3 Yum", tracker.current.shown())
        launch(xhs)
        assertEquals("3/3 Say", tracker.current.shown())
        assertEquals("1/3 Map", TaskStages().apply { prepare(coffee, installed, emptyList()) }.current.shown())
    }

    @Test fun usesNamedOrderAliases() {
        fun named(words: String) = TaskStages().apply { prepare(words, installed, emptyList()) }.current
        assertEquals("1/3 Map", named("First in Map look up the address, then go to Yum for a cafe, finally go to Say for tips").shown())
        assertEquals("1/2 Map", named("Map → Yum").shown())
        assertEquals("Map", named("Map → Yum")?.detail)
        assertEquals("1/2 Yum", named("Yum → Map").shown())
        assertEquals("1/3 Map", named("Look for coffee shops in Map, then Yum, then Say").shown())
        assertNull(named("Which of Map, Yum and Say is better to use?"))
        assertNull(named("You can use Yum or Say for tips"))
        assertNull(named("Before opening Yum go to Say for tips"))
        assertNull(named("See how Yum and Say differ"))
        val tracker = TaskStages()
        tracker.prepare("Use Pad to write an outline, then open Cal to pick a date", listOf("example.notes" to "Pad", "example.cal" to "Cal"), emptyList())
        assertEquals("1/2 Pad", tracker.current.shown())
    }

    @Test fun ambiguousTaskUsesOneToolFreePlanAndCanChangeOutcomeWithinOneApp() = runTest {
        fun wait(step: Int, say: String) = ModelReply(listOf(Part.Text(say), Part.ToolCall("c$step", "wait", """{"seconds":0.1}""")), StopReason.ToolUse, null)
        val model = FakeModel(wait(1, "Starting"), answerReply("""[{"label":"Tickets","goal":"Check train tickets"},{"label":"Compare","goal":"Compare ticket prices"}]"""),
            wait(2, """<task_progress>{"stage":2}</task_progress>Start comparing"""), answerReply("Organised"))
        val seen = mutableListOf<String>()
        lateinit var tracker: TaskStages
        tracker = TaskStages { seen += tracker.current.shown()!! }
        val end = AgentLoop(model, toolDispatcher(FakeScreen()), "base", stages = tracker, reviewFinalAnswer = false).run("Help me plan the weekend trip")
        assertTrue(end.toString(), end is TaskState.Succeeded)
        assertEquals(listOf("1/2 Tickets", "2/2 Compare"), seen)
        assertEquals(emptyList<String>(), model.offeredTools[1])
        assertTrue(model.requests[2].last().parts.filterIsInstance<Part.Text>().any { "Compare ticket prices" in it.text })
        assertTrue(CompletionPlanBlock.extract("""<task_progress>{"stage":2}</task_progress>""").updates.isEmpty())
    }

    @Test fun missingOrMalformedPlansNeverInventTotalsAndUnknownLabelsStayOffChip() = runTest {
        for (raw in listOf("bad", "[]", """[{"label":"Tickets"}]""")) {
            val tracker = stages("Look it up")
            val model = FakeModel(answerReply(raw))
            repeat(2) { tracker.planIfNeeded("Look it up", model) }
            assertNull(tracker.current)
            assertEquals(1, model.requests.size)
        }
        val tracker = stages("Look it up")
        tracker.planIfNeeded("Look it up", FakeModel(answerReply("""[{"goal":"First part","label":"Mr Smith"},{"goal":"Second part","label":"Check"}]""")))
        assertEquals("1/2", tracker.current!!.compact)
        for (n in listOf(0, 3, 1)) tracker.reported(n)
        assertEquals(1, tracker.current!!.number)
        tracker.reported(2)
        tracker.reported(1)
        assertEquals(2, tracker.current!!.number)
    }
}

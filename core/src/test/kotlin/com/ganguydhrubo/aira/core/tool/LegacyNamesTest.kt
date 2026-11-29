package com.ganguydhrubo.aira.core.tool

import com.ganguydhrubo.aira.core.assembly.knownTools
import com.ganguydhrubo.aira.core.assembly.legacyNames
import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import com.ganguydhrubo.aira.core.cap.web.FakeWebPort
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.learn.memory.MemoryContext
import com.ganguydhrubo.aira.core.learn.memory.MemoryItem
import com.ganguydhrubo.aira.core.learn.memory.MemoryKind
import com.ganguydhrubo.aira.core.learn.memory.MemorySource
import com.ganguydhrubo.aira.core.learn.memory.MemoryStatus
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.learn.replay.Anchors
import com.ganguydhrubo.aira.core.learn.replay.Route
import com.ganguydhrubo.aira.core.learn.replay.RouteStep
import com.ganguydhrubo.aira.core.learn.replay.withCurrentToolNames
import com.ganguydhrubo.aira.core.learn.skills.InMemoryPersonalSkills
import com.ganguydhrubo.aira.core.learn.skills.PersonalSkill
import com.ganguydhrubo.aira.core.learn.skills.SkillStatus
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Things read in from before renaming are changed to current names by the old-name table; calling an old name only gives a hint and does not execute for the model. */
class LegacyNamesTest {
    @Test fun unknownLegacyCallNamesTheReplacementAndDoesNothing() = runTest {
        val screen = FakeScreen()
        val d = toolDispatcher(screen, web = FakeWebPort())
        val r = d.execute(Part.ToolCall("c", "tap", """{"x":1,"y":1}""")).content
        assertEquals("unknown_tool", r["error"]!!.jsonPrimitive.content)
        val m = r["message"]!!.jsonPrimitive.content
        assertTrue(m, "phone_tap or web_tap" in m && "renamed" in m)
        assertTrue(screen.calls.isEmpty())
        // When only the phone is offered, only the phone one is mentioned
        val phoneOnly = toolDispatcher(FakeScreen()).execute(Part.ToolCall("c", "browser_navigate", "{}")).content
        assertFalse(phoneOnly["message"]!!.jsonPrimitive.content.contains("renamed"))
        val launch = toolDispatcher(FakeScreen()).execute(Part.ToolCall("c", "launch_app", "{}")).content["message"]!!.jsonPrimitive.content
        assertTrue(launch, "phone_launch_app" in launch)
    }

    // The removed finish: places in saved skills and procedures that call it are changed to the current way; when the model calls it, say clearly how to end now
    @Test fun retiredFinishIsRewrittenAndExplained() = runTest {
        val legacy = legacyNames()
        val zh = legacy.rewrite("After checking, call finish to hand in the result")
        assertFalse(zh, "finish" in zh)
        assertTrue(zh, "reply to the user with your answer as text" in zh)
        val en = legacy.rewrite("When done, call `finish` with the price. The page may finish loading slowly.")
        assertTrue(en, "When done, reply to the user with your answer as text" in en)
        // A finish that is not a tool call (the English verb) is left alone
        assertTrue(en, "may finish loading" in en)
        val r = toolDispatcher(FakeScreen()).execute(Part.ToolCall("c", "finish", """{"answer":"x"}""")).content
        val m = r["message"]!!.jsonPrimitive.content
        assertTrue(m, "no tool 'finish'" in m && "without calling any tool" in m)
    }

    // The removed phone_ask_app_ai: places in old records and old skills that call it are changed to the current way; when the model calls it, say clearly that it no longer exists
    @Test fun retiredAskAppAiIsRewrittenAndExplained() = runTest {
        val zh = legacyNames().rewrite("First ask with `phone_ask_app_ai`")
        assertFalse(zh, "phone_ask_app_ai" in zh)
        assertTrue(zh, "read the app's own screens yourself" in zh)
        val m = toolDispatcher(FakeScreen()).execute(Part.ToolCall("c", "phone_ask_app_ai", "{}")).content["message"]!!.jsonPrimitive.content
        assertTrue(m, "no tool 'phone_ask_app_ai'" in m)
    }

    @Test fun storedRoutesGetTheRoutableName() {
        val none = Anchors(null, emptyList())
        val r = Route("r", "t", 0, listOf("com.a"), emptyMap(), listOf(
            RouteStep("launch_app", "{}", null, none, none), RouteStep("tap", "{}", null, none, none), RouteStep("phone_back", "{}", null, none, none),
        ), lastUsedMs = 1)
        assertEquals(listOf("phone_launch_app", "phone_tap", "phone_back"), r.withCurrentToolNames(legacyNames(), knownTools()).steps.map { it.tool })
    }

    @Test fun personalSkillsAndProceduresAreRewrittenWhenLoaded() {
        val md = "---\nname: notes\ndescription: d\n---\n## Steps\n1. Use `launch_app` to open, `tap` New"
        val catalog = GuideCatalog.withPersonal(GuideCatalog.loadBundled(), InMemoryPersonalSkills(PersonalSkill("notes", md, SkillStatus.active, null, null, 0, emptyList())), legacyNames()::rewrite)
        val text = catalog.fullText(catalog.items.first { it.name == "notes" })!!
        assertTrue(text, "`phone_launch_app`" in text && "`phone_tap` / `web_tap`" in text)
        val item = MemoryItem("m1", MemoryKind.procedure, "Open Notes: first launch_app then search", listOf("Notes"), MemorySource("manual", atMs = 0), MemoryStatus.active, pinned = true, createdAt = 0, updatedAt = 0)
        val block = MemoryContext.build(listOf(item), "Open Notes", null, legacyNames()::rewrite)
        assertTrue(block.message.orEmpty(), "phone_launch_app" in block.message.orEmpty())
    }

    // The second renaming: when an entirely renamed old name is called the new name is hinted, and in text it is changed to the new name
    @Test fun movedNamesAreHintedAndRewritten() = runTest {
        val d = toolDispatcher(FakeScreen(), web = FakeWebPort())
        fun hint(name: String) = d.legacy.replacements(name)
        assertEquals(listOf("end_not_done"), hint("report_failure"))
        assertEquals(listOf("hand_to_user"), hint("user_takeover"))
        assertEquals(listOf("ask_user"), hint("request_input"))
        assertEquals(listOf("handle_obstacle"), hint("report_barrier"))
        assertEquals(listOf("view_past_screens"), hint("recall_screenshot"))
        assertEquals(listOf("run_bundled_script"), hint("run_script"))
        assertEquals(listOf("phone_list_elements"), hint("phone_dump_elements"))
        assertEquals(listOf("web_diagnose"), hint("web_check_screen"))
        // The name the earliest generation shared across several screens maps straight to the current one
        assertEquals(setOf("phone_find_visually", "web_find_visually"), hint("locate_on_screen").toSet())
        assertEquals(setOf("phone_describe", "web_describe"), hint("screen_description").toSet())
        val m = d.execute(Part.ToolCall("c", "report_failure", """{"message":"x"}""")).content["message"]!!.jsonPrimitive.content
        assertTrue(m, "end_not_done" in m && "renamed" in m)
        val text = legacyNames().rewrite("First phone_dump_elements, if that fails call `user_takeover`, then phone_check_screen")
        assertEquals("First phone_list_elements, if that fails call `hand_to_user`, then phone_diagnose", text)
    }

    // Old names split into knowledge and skill: the matching one is picked by kind or name prefix, and both are mentioned when it cannot be told
    @Test fun splitNamesPickByKind() = runTest {
        val d = toolDispatcher(FakeScreen(), skills = GuideCatalog.loadBundled())
        suspend fun message(name: String, args: String) = d.execute(Part.ToolCall("c", name, args)).content["message"]!!.jsonPrimitive.content
        val app = message("find_skills", """{"query":"food delivery","kind":"app"}""")
        assertTrue(app, "knowledge_search" in app && "skill_search" !in app)
        val skill = message("find_skills", """{"query":"documents","kind":"skill"}""")
        assertTrue(skill, "skill_search" in skill && "knowledge_search" !in skill)
        val either = message("find_skills", """{"query":"food delivery"}""")
        assertTrue(either, "knowledge_search or skill_search" in either)
        val site = message("skill_view", """{"name":"site:jd.com"}""")
        assertTrue(site, "knowledge_read" in site && "skill_read" !in site)
        val personal = message("skill_view", """{"name":"personal:my-trip"}""")
        assertTrue(personal, "skill_read" in personal && "knowledge_read" !in personal)
        val bare = message("skill_view", """{"name":"meituan"}""")
        assertTrue(bare, "knowledge_read or skill_read" in bare)
        // The stored text cannot tell which one, so both are written
        assertEquals("Use `knowledge_read` / `skill_read` to read the full text", legacyNames().rewrite("Use `skill_view` to read the full text"))
    }

    // Run records noted before renaming: old names are recognised as the current tools
    @Test fun recordedOldNamesResolve() {
        val tools = com.ganguydhrubo.aira.core.assembly.recordedTools()
        assertEquals(Verb.EndNotDone, tools.verb("report_failure"))
        assertEquals(Verb.ListElements, tools.verb("phone_dump_elements"))
        assertEquals(Verb.ListElements, tools.verb("dump_elements"))
        assertEquals(Verb.HandToUser, tools.verb("user_takeover"))
    }
}

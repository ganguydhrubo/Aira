package com.ganguydhrubo.aira.core.learn.skills

import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import com.ganguydhrubo.aira.core.learn.knowledge.FrontMatter
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.learn.knowledge.GuideView
import com.ganguydhrubo.aira.core.learn.memory.UserUtterances
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.Attendance
import com.ganguydhrubo.aira.core.run.RunId
import com.ganguydhrubo.aira.core.run.RunSpec
import com.ganguydhrubo.aira.core.tool.FakeScreen
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import com.ganguydhrubo.aira.core.tool.execute
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillSaveTest {
    private val bundled = GuideCatalog.loadBundled()
    private val ask = "Create a skill for me: check coupons first when ordering coffee, then place the order"

    private fun md(name: String = "order-coffee", steps: String = "1. Open the coffee app\n2. Check coupons first, then place the order") = """
        |---
        |name: $name
        |display: Order coffee
        |description: Use when the user wants to order coffee
        |aliases: ["order coffee"]
        |---
        |## Entry
        |Open the coffee app.
        |## Steps
        |$steps
        |## Common mistakes
        |Coupons must be claimed before use.
        |## Done when
        |The order page shows this order.
        |## When to stop and hand over
        |Hand over to the user before payment.
        |""".trimMargin()

    private class Setup(val store: InMemoryPersonalSkills, val tools: ToolDispatcher)

    private fun setup(store: InMemoryPersonalSkills = InMemoryPersonalSkills(), said: String = ask, spec: RunSpec? = null): Setup {
        val u = UserUtterances().apply { add(said) }
        val catalog = GuideCatalog.withPersonal(bundled, store)
        val tools = if (spec != null) toolDispatcher(FakeScreen(), skills = catalog, utterances = u, personalSkills = store, runSpec = spec)
        else toolDispatcher(FakeScreen(), skills = catalog, utterances = u, personalSkills = store)
        return Setup(store, tools)
    }

    private var seq = 0
    private fun ToolDispatcher.call(name: String, args: JsonObject): JsonObject =
        runBlocking { execute(Part.ToolCall("ss${++seq}", name, args.toString())).content }

    private fun save(markdown: String, quote: String = "Create a skill for me", version: String? = null) = buildJsonObject {
        put("markdown", markdown); put("quote", quote); version?.let { put("version", it) }
    }

    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    @Test fun createsTrialSkillMarkedAsUserCreatedAndVisibleToSearch() {
        val s = setup()
        val r = s.tools.call("skill_save", save(md()))
        assertEquals(r.toString(), "true", r.s("ok"))
        assertEquals("created", r.s("action"))
        assertEquals("trial", r.s("status"))
        val saved = s.store.get("order-coffee")!!
        assertEquals(SkillStatus.trial, saved.status)
        assertTrue(saved.createdByUser)
        assertEquals("user", FrontMatter.parse(saved.markdown).first["source"])
        // Once saved it is in the skill catalog: it can be found and read, and the version read matches the one given when saved
        val catalog = GuideCatalog.withPersonal(bundled, s.store)
        assertTrue(catalog.find("order coffee").any { it.name == "order-coffee" && it.kind == "personal" })
        val read = s.tools.call("skill_read", buildJsonObject { put("name", "personal:order-coffee") })
        assertEquals(r.s("version"), read.s("version"))
        assertTrue(catalog.view("personal:order-coffee") is GuideView.Found)
    }

    @Test fun updatesExistingPersonalSkillOnlyWithCurrentVersion() {
        val old = personalSkill("order-coffee", description = "Order coffee")
        val s = setup(InMemoryPersonalSkills(old), said = "Change the order coffee skill: check coupons first")
        val quote = "Change the order coffee skill"
        // Edited without reading: not accepted, left as it is
        val blind = s.tools.call("skill_save", save(md(), quote))
        assertEquals("exists", blind.s("error"))
        assertEquals(old, s.store.get("order-coffee"))
        // The version does not match (it was changed in between): not accepted
        val stale = s.tools.call("skill_save", save(md(), quote, version = "000000000000"))
        assertEquals("changed_since_read", stale.s("error"))
        val version = s.tools.call("skill_read", buildJsonObject { put("name", "order-coffee") }).s("version")
        assertEquals(PersonalSkills.version(old.markdown), version)
        val r = s.tools.call("skill_save", save(md(steps = "1. Claim the coupon first\n2. Then place the order"), quote, version))
        assertEquals(r.toString(), "updated", r.s("action"))
        val now = s.store.get("order-coffee")!!
        assertTrue("Claim the coupon first" in now.markdown)
        assertEquals(SkillStatus.trial, now.status)
        assertTrue(now.createdByUser)
    }

    @Test fun refusesBuiltInNameAndPendingDraftName() {
        val store = InMemoryPersonalSkills()
        store.putPending("d1", personalSkill("order-tea"))
        val s = setup(store)
        assertEquals("builtin_name", s.tools.call("skill_save", save(md("messaging"))).s("error"))
        assertNull(store.get("messaging"))
        assertEquals("draft_pending", s.tools.call("skill_save", save(md("order-tea"))).s("error"))
        assertNull(store.get("order-tea"))
    }

    @Test fun validatesFormat() {
        val s = setup()
        assertEquals("invalid_name", s.tools.call("skill_save", save(md("Order Coffee"))).s("error"))
        assertEquals("missing_description", s.tools.call("skill_save", save(md().replace("description: Use when the user wants to order coffee\n", ""))).s("error"))
        val noSection = s.tools.call("skill_save", save(md().replace("## Done when\n", "")))
        assertEquals("missing_section", noSection.s("error"))
        assertTrue("## Done when" in noSection.s("message"))
        assertEquals("too_long", s.tools.call("skill_save", save(md(steps = "1. " + "ab".repeat(SkillDrafter.MAX_CHARS / 2)))).s("error"))
        assertEquals("unknown_tool", s.tools.call("skill_save", save(md(steps = "1. Use `press_order_button` to place the order"))).s("error"))
        assertTrue(s.store.list().isEmpty())
    }

    @Test fun refusesSensitiveContent() {
        val s = setup()
        val r = s.tools.call("skill_save", save(md(steps = "1. Enter password 123456 to log in")))
        assertEquals("sensitive", r.s("error"))
        assertFalse(r.s("message").isBlank())
        assertTrue(s.store.list().isEmpty())
    }

    @Test fun quoteMustBeTheUsersOwnWords() {
        val s = setup()
        val r = s.tools.call("skill_save", save(md(), quote = "Please save this skill"))
        assertEquals("quote_not_from_user", r.s("error"))
        assertTrue(s.store.list().isEmpty())
    }

    @Test fun stripsLearningFieldsAndKeepsOnlyUserSource() {
        val s = setup()
        val withLearned = md().replace("aliases:", "source: learned\nlearned_from: run9\nupdates: x\naliases:")
        assertEquals("true", s.tools.call("skill_save", save(withLearned)).s("ok"))
        val meta = FrontMatter.parse(s.store.get("order-coffee")!!.markdown).first
        assertEquals("user", meta["source"])
        assertFalse("learned_from" in meta || "updates" in meta)
    }

    @Test fun offeredOnlyWithStoreAndNotInUnattendedRuns() {
        val names = { d: ToolDispatcher -> d.definitions().map { it.name } }
        assertTrue("skill_save" in names(setup().tools))
        assertFalse("skill_save" in names(toolDispatcher(FakeScreen(), skills = bundled, utterances = UserUtterances())))
        val unattended = RunSpec(RunId("r"), "goal", "c").let { it.copy(provenance = it.provenance.copy(attendance = Attendance.Unattended)) }
        assertFalse("skill_save" in names(setup(spec = unattended).tools))
    }

    @Test fun runThatSavedASkillIsNotDraftedAgain() {
        val tools = setup().tools.index
        val events = listOf(RunEvent.ToolResult(1L, 1, "skill_save", """{"ok":true,"name":"order-coffee"}""", null, null))
        assertEquals("skill_saved", Eligibility.check(events + RunEvent.TaskEnded(2L, "succeeded", "ok"), null, tools, done = true))
    }

    @Test fun bundledIndexListsTheAuthoringSkill() {
        val s = bundled.items.single { it.kind == "skill" && it.name == "skill-authoring" }
        assertTrue(s.description.isNotBlank())
        assertTrue(bundled.find("create a skill").any { it.name == "skill-authoring" })
        assertTrue((bundled.view("skill:skill-authoring") as GuideView.Found).content.contains("skill_save"))
    }
}

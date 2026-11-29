package com.ganguydhrubo.aira.core.learn.skills

import com.ganguydhrubo.aira.core.agent.FakeModel
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.run.record.RunEvent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.ganguydhrubo.aira.core.testing.TOOLS
import com.ganguydhrubo.aira.core.tool.Verb
import com.ganguydhrubo.aira.core.assembly.knownToolNames
import com.ganguydhrubo.aira.core.testing.SANDBOX_TOOLS
import com.ganguydhrubo.aira.core.testing.WEB_TOOLS

class SkillDrafterTest {
    private val goal = "Send “Mom” the message “come home for dinner tomorrow”"
    private val answer = "Sent “come home for dinner tomorrow” to Mom, and the chat shows it was delivered"
    private val tools = setOf("phone_launch_app", "phone_observe", "phone_tap", "phone_type_text", "phone_back", "finish", "hand_to_user")

    private val observeJson = """{"ok":true,"currentApp":"org.telegram.messenger","snapshotId":"s1","elements":[""" +
        """{"ref":"@e1","role":"button","name":"Search","center":{"x":1,"y":1}},""" +
        """{"ref":"@e2","role":"text","name":"Sam: want to have dinner tonight?","center":{"x":1,"y":1}},""" +
        """{"ref":"@e3","role":"item","name":"Mom","center":{"x":1,"y":1}}]}"""

    private fun runEvents(
        verdict: String = "pass",
        outcome: String = "succeeded",
        actions: Int = 6,
        extra: List<RunEvent> = emptyList(),
    ): List<RunEvent> {
        var t = 0L
        val ev = mutableListOf<RunEvent>(RunEvent.TaskStarted(++t, goal, "m"))
        fun act(step: Int, tool: String, args: String, changed: Boolean? = true, result: String = """{"ok":true}""") {
            ev += RunEvent.ModelReply(++t, step, "", tool, args, null, null, null)
            ev += RunEvent.ToolResult(++t, step, tool, result, changed, null)
        }
        act(1, "phone_launch_app", """{"package":"org.telegram.messenger"}""")
        ev += RunEvent.ModelReply(++t, 2, "", "phone_observe", "{}", null, null, null)
        ev += RunEvent.ToolResult(++t, 2, "phone_observe", observeJson, null, 1)
        ev += com.ganguydhrubo.aira.core.testing.legacyScreenText(++t, 2, "org.telegram.messenger", listOf("Search", "Sam: want to have dinner tonight?", "Mom"))
        val script = listOf(
            Triple("phone_tap", """{"ref":"@e1","snapshotId":"s1"}""", true),
            Triple("phone_type_text", """{"text":"Mom","ref":"@e1","snapshotId":"s1"}""", true),
            Triple("phone_tap", """{"ref":"@e3","snapshotId":"s1"}""", true),
            Triple("phone_type_text", """{"text":"come home for dinner tomorrow"}""", true),
            Triple("phone_tap", """{"x":900,"y":950}""", false),
        )
        script.take(actions - 1).forEachIndexed { i, (tool, args, changed) -> act(i + 3, tool, args, changed) }
        ev += extra
        ev += RunEvent.Verifier(++t, verdict, """{"reason":"","checks":[{"criterion":"c","status":"met","quote":"come home for dinner tomorrow"}]}""")
        ev += RunEvent.TaskEnded(++t, outcome, "done")
        return ev
    }

    private fun md(
        name: String = "send-telegram-message",
        description: String = "Send a Telegram message to a given contact",
        apps: String = "org.telegram.messenger",
        body: String = "",
        drop: String? = null,
        updates: String? = null,
    ): String {
        val sections = listOf(
            "## Entry" to "Open Telegram with `phone_launch_app`.",
            "## Steps" to "1. Tap Search, then use `phone_type_text` to type Mom\n2. Type come home for dinner tomorrow and tap send$body",
            "## Common mistakes" to "Search results may contain a group chat with the same name.",
            "## Done when (proof)" to "The message you just sent shows in the chat, with no red exclamation mark.",
            "## When to stop and hand over" to "Use `hand_to_user` when a login is needed.",
        ).filter { it.first != drop }
        return "---\nname: $name\ndisplay: Send Telegram message\ndescription: $description\napps: [$apps]\n" + updates?.let { "updates: $it\n" }.orEmpty() + "source: learned\nlearned_from: r1\n---\n" +
            sections.joinToString("\n") { "${it.first}\n${it.second}" }
    }

    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private val bundled = GuideCatalog.loadBundled()

    private fun draft(reply: Any, existing: PersonalSkills = InMemoryPersonalSkills(), model: FakeModel = FakeModel(reply)): DraftResult =
        runBlocking {
            SkillDrafter(model).draft(DraftInput("r1", goal, answer, emptyList(), runEvents(), tools, TOOLS), existing, GuideCatalog.withPersonal(bundled, existing))
        }

    @Test fun eligibilityRules() {
        assertNull(Eligibility.check(runEvents(), null, TOOLS, done = true))
        assertEquals("not_done", Eligibility.check(runEvents(), null, TOOLS, done = false))
        assertEquals("not_succeeded", Eligibility.check(runEvents(outcome = "failed"), null, TOOLS, done = true))
        assertEquals("too_few_actions", Eligibility.check(runEvents(actions = 4), null, TOOLS, done = true))
        assertEquals("takeover_skipped", Eligibility.check(runEvents(extra = listOf(RunEvent.Takeover(50, "login", "skipped", 10, 0))), null, TOOLS, done = true))
        assertNull(Eligibility.check(runEvents(extra = listOf(RunEvent.Takeover(50, "login", "complete", 10, 3))), null, TOOLS, done = true))
        assertEquals("confirmation_declined", Eligibility.check(runEvents(extra = listOf(RunEvent.Confirmation(50, "send", null, null, null, "declined"))), null, TOOLS, done = true))
        assertNull(Eligibility.check(runEvents(extra = listOf(RunEvent.Confirmation(50, "send", null, null, null, "approved"))), null, TOOLS, done = true))
        assertEquals("followed_personal_skill", Eligibility.check(runEvents(), "send-telegram-message", TOOLS, done = true))
        assertEquals("takeover_user_finished", Eligibility.check(runEvents(extra = listOf(RunEvent.Takeover(50, "payment", "user_finished", 10, 4))), null, TOOLS, done = true))
        // An action with an error does not count as a step
        val withErrors = runEvents().map { e ->
            if (e is RunEvent.ToolResult && e.tool == "phone_tap") e.copy(resultJson = """{"ok":false,"error":"ref_expired"}""") else e
        }
        assertEquals("too_few_actions", Eligibility.check(withErrors, null, TOOLS, done = true))
    }

    @Test fun digestOmitsTypedTextAndScreens() {
        val lines = ActionDigest.of(runEvents(), TOOLS)
        assertEquals(listOf("phone_launch_app", "phone_tap", "phone_type_text", "phone_tap", "phone_type_text", "phone_tap"), lines.map { it.tool })
        assertEquals(listOf("org.telegram.messenger", "Search", "Search", "Mom", null, null), lines.map { it.target })
        assertTrue(lines.all { it.where == "org.telegram.messenger" })
        assertEquals(false, lines.last().changed)
        val text = ActionDigest.render(lines)
        assertTrue(text.contains("<typed text>"))
        assertFalse(text.contains("come home for dinner tomorrow"))
        assertFalse(text.contains("Sam"))
        assertEquals(2, ActionDigest.of(runEvents(), TOOLS, maxLines = 2).size)
        val failed = ActionDigest.of(listOf(
            RunEvent.ModelReply(1, 1, "", "phone_tap", """{"x":1,"y":2}""", null, null, null),
            RunEvent.ToolResult(2, 1, "phone_tap", """{"ok":false,"error":"ref_expired"}""", null, null),
        ), TOOLS)
        assertEquals("ref_expired", failed.single().error)
    }

    @Test fun goalLiteralsRedacted() {
        val d = draft(text(md())) as DraftResult.Draft
        assertFalse(d.skill.markdown.contains("Mom"))
        assertFalse(d.skill.markdown.contains("come home for dinner tomorrow"))
        assertTrue(d.skill.markdown.contains("to type <param>\n2. Type <param> and tap send"))
        assertEquals(SkillStatus.pending, d.skill.status)
        assertEquals("r1", d.skill.learnedFrom)
        assertNull(d.isUpdateOf)
    }

    @Test fun requestHasNoScreenText() {
        val model = FakeModel(text(md()))
        draft(text(md()), model = model)
        val request = model.requests.single().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertFalse(request.contains("Sam"))
        assertFalse(request.contains("dinner tonight"))
        assertFalse(request.contains("Mom"))
        assertFalse(request.contains("come home for dinner tomorrow"))
        assertTrue(request.contains("Goal: Send “<param>” the message “<param>”"))
        assertTrue(request.contains("<typed text>"))
        assertTrue(request.contains("tap \"Search\""))
        assertTrue(model.offeredTools.single().isEmpty())
    }

    @Test fun numbersFromTheRunNeverInDraft() {
        val ev = runEvents()
        val model = FakeModel(text(md(body = "\n3. Check that order 20241023001 was submitted, order number 20241023001, total 35 dollars")))
        val d = runBlocking { SkillDrafter(model).draft(DraftInput("r1", goal, "Order 20241023001 submitted", emptyList(), ev, tools, TOOLS), InMemoryPersonalSkills(), bundled) } as DraftResult.Draft
        assertFalse(d.skill.markdown.contains("20241023001"))
        assertFalse(d.skill.markdown.contains("35"))
        val request = model.requests.single().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString { it.text }
        assertFalse(request.contains("20241023001"))
        assertTrue(d.skill.markdown.contains("learned_from: r1"))
    }

    @Test fun learnedFromIsTheRealRunIdEvenWithDigits() {
        val runId = "20261031-155435-xjx9g3"
        val d = runBlocking { SkillDrafter(FakeModel(text(md()))).draft(DraftInput(runId, goal, answer, emptyList(), runEvents(), tools, TOOLS), InMemoryPersonalSkills(), bundled) } as DraftResult.Draft
        assertTrue(d.skill.markdown, d.skill.markdown.contains("learned_from: $runId\n"))
    }

    @Test fun interfaceNamesFromTheAnswerStayInTheDraft() {
        // The page name mentioned in the answer is the way of doing it itself: writing it in the draft is not copying, and it is accepted
        val model = FakeModel(text(md(body = "\n3. Open the “About phone” page to see the version number")))
        val r = runBlocking { SkillDrafter(model).draft(DraftInput("r1", goal, "The version number is on the “About phone” page", emptyList(), runEvents(), tools, TOOLS), InMemoryPersonalSkills(), bundled) }
        assertTrue((r as DraftResult.Draft).skill.markdown.contains("About phone"))
    }

    // When drafting, the existing personal skills (with drafts awaiting confirmation) are listed to the model, which judges whether it is the same kind of thing
    @Test fun requestListsExistingSkillsAndDrafts() {
        val store = InMemoryPersonalSkills(personalSkill("telegram-chats", display = "List Telegram chats", description = "Count the chats", status = SkillStatus.suspended))
        store.putPending("d0", personalSkill("telegram-msg", display = "Telegram message", description = "Send a Telegram message"))
        val model = FakeModel(text(md()))
        draft(text(md()), existing = store, model = model)
        val request = model.requests.single().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertTrue(request, request.contains("- telegram-chats(List Telegram chats):Count the chats"))
        assertTrue(request, request.contains("- telegram-msg(Telegram message):Send a Telegram message"))
    }

    @Test fun modelMarkedUpdateOfExistingSkill() {
        val mine = personalSkill("telegram-msg", display = "Telegram message", status = SkillStatus.suspended)
        val d = draft(text("```markdown\n" + md(updates = "telegram-msg") + "\n```"), existing = InMemoryPersonalSkills(mine)) as DraftResult.Draft
        assertEquals("telegram-msg", d.isUpdateOf)
        assertEquals("telegram-msg", d.skill.name)
        assertEquals("telegram-msg", d.skill.replacesDraftOf)
        assertEquals(PersonalSkills.fingerprint(mine.markdown), d.skill.baseHash)
        assertNull(d.replacesPending)
        assertTrue(d.skill.markdown.startsWith("---\nname: telegram-msg\n"))
        assertFalse(d.skill.markdown.contains("updates:"))
    }

    // An updates pointing to a skill that does not exist (or a built-in skill) does not count: treated as a new one
    @Test fun bogusUpdatesTreatedAsNew() {
        val mine = personalSkill("telegram-msg", display = "Telegram message")
        for (bogus in listOf("no-such-skill", "messaging")) {
            val d = draft(text(md(updates = bogus)), existing = InMemoryPersonalSkills(mine)) as DraftResult.Draft
            assertNull(d.isUpdateOf)
            assertNull(d.replacesPending)
            assertEquals("send-telegram-message", d.skill.name)
            assertNull(d.skill.replacesDraftOf)
            assertFalse(d.skill.markdown.contains("updates:"))
        }
        // No updates written: however similar the name, it is not merged into an existing one on the model's behalf
        val d = draft(text(md()), existing = InMemoryPersonalSkills(personalSkill("telegram-msg", display = "Telegram message", extraMeta = "apps: [org.telegram.messenger]\n"))) as DraftResult.Draft
        assertNull(d.isUpdateOf)
        // A new one cannot take an existing name
        assertEquals(DraftResult.Dropped("name_taken"), draft(text(md(name = "telegram-msg", updates = "nope")), existing = InMemoryPersonalSkills(mine)))
    }

    // Pointing to a draft awaiting confirmation: replace that draft instead of piling up another
    @Test fun updatesPendingDraftReplacesIt() {
        val store = InMemoryPersonalSkills(personalSkill("telegram-msg"))
        store.putPending("d0", personalSkill("new-thing", display = "New thing"))
        val d = draft(text(md(updates = "new-thing")), existing = store) as DraftResult.Draft
        assertEquals("d0", d.replacesPending)
        assertEquals("new-thing", d.skill.name)
        assertNull(d.isUpdateOf)
        assertNull(d.skill.replacesDraftOf)
        // That draft is itself an update of an existing skill: the new draft goes on updating the same one
        store.putPending("d1", personalSkill("telegram-msg").copy(replacesDraftOf = "telegram-msg"))
        val u = draft(text(md(updates = "telegram-msg")), existing = store) as DraftResult.Draft
        assertEquals("d1", u.replacesPending)
        assertEquals("telegram-msg", u.isUpdateOf)
        assertEquals("telegram-msg", u.skill.replacesDraftOf)
        assertEquals(PersonalSkills.fingerprint(store.get("telegram-msg")!!.markdown), u.skill.baseHash)
    }

    @Test fun approveRewritesName() {
        val store = InMemoryPersonalSkills(personalSkill("telegram-msg"))
        store.putPending("d1", personalSkill("send-telegram-message").copy(replacesDraftOf = "telegram-msg"))
        val got = store.approve("d1", editedMarkdown = "---\nname: renamed-by-user\ndisplay: x\n---\n## Entry\nedited")!!
        assertTrue(got.markdown.startsWith("---\nname: telegram-msg\n"))
    }

    @Test fun sensitiveAfterRedactionDropsDraft() {
        assertEquals(DraftResult.Dropped("sensitive"), draft(text(md(body = "\n3. payment password is 778899"))))
    }

    @Test fun missingSectionDropped() {
        assertEquals(DraftResult.Dropped("missing_section"), draft(text(md(drop = "## Common mistakes"))))
    }

    @Test fun unknownToolNameDropped() {
        assertEquals(DraftResult.Dropped("unknown_tool"), draft(text(md(body = "\n3. Use `open_chat` to open the chat"))))
    }

    // Sandbox skill scripts: only those marked runnable in the manifest can be written into a draft
    @Test fun runScriptOnlyForRunnableManifestEntries() {
        val runnable = bundled.runnableScripts()
        assertTrue("skills/documents/scripts/extract_pdf.py" in runnable)
        assertFalse(runnable.any { it.endsWith("scripts/fetch_transcript.py") })
        val withSandbox = tools + "run_bundled_script"
        fun check(body: String) = SkillDrafter.validate(md(body = body), withSandbox, TOOLS.nameOf(Verb.RunBundledScript), runnable)
        assertNull(check("\n3. Use `run_bundled_script` to run skills/documents/scripts/extract_pdf.py and get the PDF text"))
        assertNull(check("\n3. Use `run_bundled_script` to run scripts/extract_pdf.py"))
        assertEquals("unrunnable_script", check("\n3. Use `run_bundled_script` to run sites/youtube.com/scripts/fetch_transcript.py"))
        assertEquals("unrunnable_script", check("\n3. Use `run_bundled_script` to run scripts/palettes.py and scripts/extract_marker.py"))
        assertEquals("unrunnable_script", check("\n3. Use `run_bundled_script` to run a script"))
        // The drafting path uses the manifest in the directory
        val events = runEvents()
        val r = runBlocking {
            SkillDrafter(FakeModel(text(md(body = "\n3. Use `run_bundled_script` to run sites/youtube.com/scripts/fetch_transcript.py"))))
                .draft(DraftInput("r1", goal, answer, emptyList(), events, withSandbox, TOOLS), InMemoryPersonalSkills(), bundled)
        }
        assertEquals(DraftResult.Dropped("unrunnable_script"), r)
    }

    // Web task: web tool names count as known tools; neither the query words in URLs nor the page text read go into the drafting request
    @Test fun webRunDraftKeepsUrlsAndPageTextOut() {
        val known = knownToolNames()
        assertTrue(known.containsAll(WEB_TOOLS))
        assertTrue(known.containsAll(SANDBOX_TOOLS))
        val web = listOf(
            RunEvent.ModelReply(90, 1, "", "web_navigate", """{"url":"https://s.example.com/search?q=13800001111"}""", null, null, null),
            RunEvent.ToolResult(91, 1, "web_navigate", """{"ok":true,"surface":"web"}""", true, null),
            RunEvent.ModelReply(92, 2, "", "web_read_page", "{}", null, null, null),
            RunEvent.ToolResult(93, 2, "web_read_page", """{"ok":true,"text":"Sam's phone number 13912345678"}""", null, null),
        )
        val model = FakeModel(text(md(body = "\n3. Use `web_navigate` to open the search page")))
        val r = runBlocking {
            SkillDrafter(model).draft(DraftInput("r1", goal, answer, emptyList(), runEvents(extra = web), tools + WEB_TOOLS, TOOLS),
                InMemoryPersonalSkills(), bundled)
        }
        assertTrue(r is DraftResult.Draft)
        val sent = model.requests.single().toString()
        for (secret in listOf("13800001111", "13912345678", "Sam's phone number")) assertFalse(secret, sent.contains(secret))
    }

    @Test fun tooLongDropped() {
        assertEquals(DraftResult.Dropped("too_long"), draft(text(md(body = "\n" + "x".repeat(4000)))))
    }

    @Test fun invalidOrTakenNameDropped() {
        assertEquals(DraftResult.Dropped("invalid_name"), draft(text(md(name = "Send_Telegram"))))
        assertEquals(DraftResult.Dropped("name_taken"), draft(text(md(name = "telegram")))) // Same name as a built-in one
    }

    @Test fun modelErrorDropped() {
        assertEquals(DraftResult.Dropped("model_error"), draft(ModelError.Auth()))
    }

    /** Actions on a web page are recorded under "Site hostname" and do not carry over the previous app; names tapped on the page count as page content, and a draft that has them is dropped. */
    @Test fun webActionsTrackTheSite() {
        val pageObserve = """{"ok":true,"currentSite":"shop.example.com","snapshotId":"w1","elements":[""" +
            """{"ref":"@e1","role":"link","name":"Joe's order 2024-001","center":{"x":1,"y":1}}]}"""
        val web = listOf(
            RunEvent.ModelReply(90, 10, "", "web_navigate", """{"url":"https://shop.example.com/orders?u=lisi"}""", null, null, null),
            RunEvent.ToolResult(91, 10, "web_navigate", """{"ok":true,"currentSite":"shop.example.com"}""", true, null),
            RunEvent.ModelReply(92, 11, "", "phone_observe", "{}", null, null, null),
            RunEvent.ToolResult(93, 11, "phone_observe", pageObserve, null, null),
            RunEvent.ModelReply(94, 12, "", "phone_tap", """{"ref":"@e1","snapshotId":"w1"}""", null, null, null),
            RunEvent.ToolResult(95, 12, "phone_tap", """{"ok":true}""", true, null),
            RunEvent.ModelReply(96, 13, "", "phone_launch_app", """{"package":"org.telegram.messenger"}""", null, null, null),
            RunEvent.ToolResult(97, 13, "phone_launch_app", """{"ok":true}""", true, null),
        )
        val lines = ActionDigest.of(runEvents(extra = web), TOOLS)
        val nav = lines.single { it.tool == "web_navigate" }
        assertEquals("shop.example.com", nav.target) // Only the site is recorded, not the query string
        assertEquals("Site shop.example.com", nav.where)
        val tapOnPage = lines.single { it.step == 12 }
        assertEquals("Site shop.example.com", tapOnPage.where)
        assertEquals("Joe's order 2024-001", tapOnPage.target)
        // Back on the phone: recorded under the app again
        assertEquals("org.telegram.messenger", lines.single { it.step == 13 }.where)

    }
}

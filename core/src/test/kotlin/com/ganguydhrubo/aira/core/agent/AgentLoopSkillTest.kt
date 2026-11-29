package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.record.RunSink
import com.ganguydhrubo.aira.core.learn.skills.InMemoryPersonalSkills
import com.ganguydhrubo.aira.core.learn.skills.PersonalSkill
import com.ganguydhrubo.aira.core.learn.skills.SkillStatus
import com.ganguydhrubo.aira.core.learn.skills.personalSkill
import com.ganguydhrubo.aira.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.ganguydhrubo.aira.core.assembly.toolDispatcher

class AgentLoopSkillTest {
    private class ListSink : RunSink {
        val events = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { events += e }
    }

    private fun call(name: String, args: String = "{}") = Part.ToolCall("k$name${args.hashCode()}", name, args)
    private fun reply(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
    private val finish = com.ganguydhrubo.aira.core.testing.answerReply("ok")
    private val bundled = GuideCatalog.loadBundled()

    private class Run(val requests: List<List<Message>>, val events: List<RunEvent>)

    private fun run(task: String, vararg personal: PersonalSkill, recommend: Boolean = true, script: List<Any> = listOf(finish)): Run {
        val catalog = GuideCatalog.withPersonal(bundled, InMemoryPersonalSkills(*personal))
        val model = FakeModel(*script.toTypedArray())
        val sink = ListSink()
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), skills = catalog), "B", sink = sink,
                skills = catalog, recommendSkills = recommend).run(task)
        }
        return Run(model.requests, sink.events)
    }

    private fun List<Message>.userTexts() = filter { it.role == Role.User }.map { it.plainText() }
    private fun List<Message>.index() = userTexts().filter { it.startsWith(SKILL_INDEX_HEADER) || it.startsWith(KNOWLEDGE_INDEX_HEADER) }
    private fun List<Message>.skillLines() = index().flatMap { it.substringAfter(SKILL_INDEX_HEADER + "\n", "").lines() }.filter { it.startsWith("- ") }
    private val zhihu = personalSkill("zhihu-collections", display = "View my bookmark collections", description = "Open my bookmarks, count the collections and items",
        extraMeta = "aliases: [bookmark collections, my bookmarks, collection counts]\n")

    @Test fun knowledgeIndexStillByTaskWords() {
        val r = run("Open YouTube")
        val idx = r.requests.first().index().single()
        // Knowledge and skills each sit under their own header (the header names the tool that reads the full text)
        assertTrue(idx.lines().first() == KNOWLEDGE_INDEX_HEADER && idx.lines().any { it.startsWith("- app:youtube(YouTube):") })
        assertTrue(SKILL_INDEX_HEADER in idx.lines())
        // The index lines come after the task text
        val texts = r.requests.first().userTexts()
        assertTrue(texts.indexOf(idx) > texts.indexOfFirst { it.startsWith("Open YouTube") })
    }

    // The goal and the skill name do not match in a single character: skills are still all listed, and the model judges by the description
    @Test fun allSkillsListedEvenWithoutSharedWords() {
        val r = run("How many collections have I made in total? Which collection has the most content?", zhihu, personalSkill("a-trip", display = "My trips"))
        val lines = r.requests.first().skillLines()
        val builtIn = bundled.items.filter { it.kind == "skill" }.map { it.name }.sorted()
        assertEquals(builtIn.map { "skill:$it" } + listOf("personal:a-trip", "personal:zhihu-collections"), lines.map { it.removePrefix("- ").substringBefore('(') })
        assertTrue(lines.contains("- personal:zhihu-collections(View my bookmark collections):Open my bookmarks, count the collections and items"))
        // Ones completely unrelated to the task are also listed: not picked by literal match
        assertTrue(run("Turn the screen brightness up a bit", zhihu).requests.first().skillLines().any { it.startsWith("- personal:zhihu-collections(") })
    }

    @Test fun suspendedAndPendingNotListedTrialMarked() {
        val store = InMemoryPersonalSkills(zhihu.copy(status = SkillStatus.trial), personalSkill("old-one", status = SkillStatus.suspended))
        store.putPending("d1", personalSkill("draft-one"))
        val catalog = GuideCatalog.withPersonal(bundled, store)
        val lines = GuideRecommender.index(catalog, "anything")!!.lines()
        assertTrue(lines.any { it.startsWith("- personal:zhihu-collections(View my bookmark collections):[unverified") })
        assertTrue(lines.none { "old-one" in it || "draft-one" in it })
    }

    // At the start only the index is given, and the model reads the full text of a personal skill itself with skill_read
    @Test fun noPersonalFullTextAtStart() {
        val mine = personalSkill("lao-ma-msg", body = "## Entry\nOpen Messages and find Mom", display = "Message Mom")
        val r = run("Message Mom that I will be late", mine)
        val first = r.requests.first()
        assertTrue(first.userTexts().none { "Open Messages and find Mom" in it })
        assertTrue(first.userTexts().any { "- personal:lao-ma-msg(Message Mom):" in it })
        assertTrue(r.events.none { it is RunEvent.SkillUsed })
    }

    @Test fun skillReadOfPersonalRecordsSkillUsed() {
        val r = run("How many collections have I made in total?", zhihu, personalSkill("my-trip", display = "My trips"), script = listOf(
            reply(call("skill_read", """{"name":"zhihu-collections"}""")),
            reply(call("knowledge_read", """{"name":"app:telegram"}""")), // Built-in ones are not recorded
            finish,
        ))
        // The full text is given by the result of skill_read
        assertTrue(r.requests.last().any { m -> m.parts.any { it is Part.ToolResult && "Open the app" in it.content } })
        val used = r.events.filterIsInstance<RunEvent.SkillUsed>().map { it.name to it.how }
        assertEquals(listOf("zhihu-collections" to "viewed"), used)
    }

    @Test fun indexOffWhenRecommendDisabled() {
        val off = run("Message Mom", personalSkill("lao-ma-msg", display = "Message Mom"), recommend = false)
        assertTrue(off.requests.first().index().isEmpty())
    }
}

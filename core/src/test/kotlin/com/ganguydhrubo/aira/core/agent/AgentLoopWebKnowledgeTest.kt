package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.learn.knowledge.ChannelFacts
import com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeStore
import com.ganguydhrubo.aira.core.learn.knowledge.entry
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.tool.FakeScreen
import com.ganguydhrubo.aira.core.cap.web.FakeWebPort
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.ganguydhrubo.aira.core.assembly.toolDispatcher

class AgentLoopWebKnowledgeTest {
    private var n = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("w${++n}", name, args)
    private fun reply(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
    private fun go(url: String) = reply(call("web_navigate", """{"url":"$url"}"""))
    private val observe get() = reply(call("phone_observe"))
    private val finish get() = com.ganguydhrubo.aira.core.testing.answerReply("ok")

    private fun List<Message>.userTexts() = filter { it.role == Role.User }.map { it.plainText() }
    private fun List<Message>.refs() = contextBodies(ContextKind.AppKnowledge, ContextKind.SiteKnowledge)

    private val shop = entry("shop", "Good Shop", domains = listOf("shop.example.com"))
    private val news = entry("news", "News", domains = listOf("news.example.org"))

    private suspend fun run(task: String, store: KnowledgeStore, vararg script: ModelReply, web: FakeWebPort? = FakeWebPort(),
                            facts: (suspend () -> ChannelFacts)? = null): FakeModel {
        val m = FakeModel(*script)
        AgentLoop(m, toolDispatcher(FakeScreen(), web = web), "BASE", knowledge = store, channelFacts = facts).run(task)
        return m
    }

    @Test fun domainKnowledgeInjectedOnFirstVisit() = runTest {
        val m = run("Take a look", KnowledgeStore(listOf(shop)), go("https://shop.example.com/a"), observe, finish)
        assertTrue(m.requests[0].refs().isEmpty())
        // The result of opening a web page already carries the site, injected right away; after that observing the same site does not repeat it
        assertEquals(1, m.requests[1].refs().size)
        assertEquals(1, m.requests[2].refs().size)
        assertTrue(m.requests[2].refs()[0].contains("body shop"))
    }

    @Test fun injectedFromNavigateAndReadPageResults() = runTest {
        // The result of opening a web page already has the site: no need to wait for observe
        val nav = run("Take a look", KnowledgeStore(listOf(shop)), go("https://shop.example.com/a"), finish)
        assertEquals(1, nav.requests[1].refs().size)
        // The result of reading a page carries the url: after switching tabs, reading a page can also recognise the new site
        val web = FakeWebPort().apply { page = page.copy(url = "https://news.example.org/today") }
        val read = run("Take a look", KnowledgeStore(listOf(shop, news)), go("https://shop.example.com/a"), reply(call("web_read_page")), finish, web = web)
        assertTrue(read.requests[2].refs().any { "body news" in it })
    }

    @Test fun sameSiteNotInjectedTwice() = runTest {
        val web = FakeWebPort()
        val m = run("Take a look", KnowledgeStore(listOf(shop)), go("https://shop.example.com/a"), observe,
            go("https://m.shop.example.com/b"), observe, finish, web = web)
        assertEquals(1, m.requests.last().refs().size)
    }

    @Test fun sharesQuotaWithPackages() = runTest {
        // The task text hits two (phone), and two more sites come on the web: at most 3 per task
        val a = entry("a", "A App", packages = listOf("com.a")); val b = entry("b", "B App", packages = listOf("com.b"))
        val m = run("Use A App and B App", KnowledgeStore(listOf(a, b, shop, news)),
            go("https://shop.example.com/"), observe, go("https://news.example.org/"), observe, finish)
        val refs = m.requests.last().refs()
        assertEquals(3, refs.size)
        assertFalse(refs.any { "body news" in it })
    }

    @Test fun channelLineBeforeTask() = runTest {
        val xhs = entry("xhs", "Lens", listOf("com.example.lens"), listOf("lens.example.com"))
        val m = run("Find camping guides on Lens", KnowledgeStore(listOf(xhs)), finish,
            facts = { ChannelFacts(setOf("com.example.lens"), emptySet(), true) })
        val texts = m.requests[0].userTexts()
        val line = texts.single { it.startsWith("Available channels: ") }
        assertEquals("Available channels: Lens — app: installed (com.example.lens); web: lens.example.com", line)
        // The channels line is there when the model is first called, and comes before the reference material
        val kinds = m.requests[0].map { ContextBuilder.kindOf(it) }
        assertTrue(kinds.indexOf(ContextKind.Channel) in 0 until kinds.indexOf(ContextKind.AppKnowledge))
        val none = run("Find camping guides on Lens", KnowledgeStore(listOf(xhs)), finish)
        assertTrue(none.requests[0].userTexts().none { it.startsWith("Available channels: ") })
    }

    @Test fun webPromptOnlyWhenWebAvailable() = runTest {
        val groups = { offered: Set<String> -> com.ganguydhrubo.aira.core.capability.PromptEnv(offered, false).gate(SystemPrompt.read("groups")) }
        val phone = SystemPrompt.read("phone").lines().filterNot { "<!-- needs: phone_open_link -->" in it || "<!-- needs: phone_find_visually -->" in it || "<!-- needs: phone_sms_login -->" in it }.joinToString("\n")
        val web = SystemPrompt.read("web").lines().filterNot { "<!-- needs: share_file -->" in it || "<!-- needs: web_run_site_command -->" in it }.joinToString("\n")
        // Both groups are collapsed: only the entry section and the channel-choosing section
        val collapsed = run("t", KnowledgeStore(emptyList()), finish)
        val entries = groups(setOf("phone_launch_app", "phone_set_alarm", "web_read_page", "web_navigate"))
        assertEquals("BASE\n\n$entries\n\n" + SystemPrompt.read("channels"), collapsed.system)
        // Opening a web page and then an App: both groups expand, and the sections go in a fixed order
        val withWeb = run("t", KnowledgeStore(emptyList()), go("https://shop.example.com/a"), reply(call("phone_launch_app", """{"package":"com.x"}""")), finish)
        assertEquals("BASE\n\n$entries\n\n" + SystemPrompt.read("channels") + "\n\n" + SystemPrompt.read("handover") + "\n\n" + phone + "\n\n" + web, withWeb.system)
        val phoneOnly = run("t", KnowledgeStore(emptyList()), reply(call("phone_launch_app", """{"package":"com.x"}""")), finish, web = null)
        assertEquals("BASE\n\n" + groups(setOf("phone_launch_app", "phone_set_alarm")) + "\n\n" + SystemPrompt.read("handover") + "\n\n" + phone, phoneOnly.system)
    }
}

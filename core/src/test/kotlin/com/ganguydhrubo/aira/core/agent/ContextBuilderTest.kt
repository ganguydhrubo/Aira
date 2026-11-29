package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.screen.observation.Place
import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeEntry
import com.ganguydhrubo.aira.core.learn.knowledge.Link
import com.ganguydhrubo.aira.core.learn.knowledge.Surface
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import com.ganguydhrubo.aira.core.testing.TOOLS
import com.ganguydhrubo.aira.core.assembly.toolDispatcher

class ContextBuilderTest {
    private fun app(name: String, body: String = "body $name", pkg: String = "p.$name", links: List<Link> = emptyList()) =
        KnowledgeEntry(name, "Display $name", Surface.Android, listOf(pkg), emptyList(), listOf(name), null, "", body, links = links)
    private fun site(name: String, domain: String) =
        KnowledgeEntry(name, "Site $name", Surface.Web, emptyList(), listOf(domain), listOf(name), null, "", "body $name")
    private fun text(m: Message) = (m.parts.single() as Part.Text).text
    private val utc = ZoneId.of("UTC")

    @Test fun envelopeCarriesKindSourceTrustAndRoundTrips() {
        val m = ContextBuilder().notice("Step self-check", "Even </context> in the body will not close it early")
        val t = text(m)
        assertEquals(Role.User, m.role)
        assertTrue(t, t.startsWith("<context kind=\"notice\" source=\"Step self-check\" trust=\"${Trust.Aira.label}\">\n"))
        assertTrue(t.endsWith("\n</context>"))
        assertEquals(1, Regex("</context>").findAll(t).count())
        assertEquals(ContextKind.Notice, ContextBuilder.kindOf(m))
        assertEquals("Step self-check", ContextBuilder.sourceOf(m))
        assertEquals("Even <\\/context> in the body will not close it early", ContextBuilder.bodyOf(m))
        // The user's original words and tool results are not context
        assertNull(ContextBuilder.kindOf(Message(Role.User, listOf(Part.Text("Check the weather for me")), Author.Aira)))
        assertNull(ContextBuilder.kindOf(Message(Role.Tool, listOf(Part.ToolResult("c", ContextBuilder.envelope(ContextKind.Notice, "x", "y"), false)), Author.Aira)))
        assertNull(ContextBuilder.kindOf(Message(Role.User, listOf(Part.Text("<context kind=\"unknown\" source=\"x\">\n\n</context>")), Author.Aira)))
    }

    @Test fun startOrdersMessagesAndOnlyTaskIsPlain() {
        val s = ContextBuilder().start(
            "Check the weather for me", priorTurns = "Earlier", memory = "Memory", channel = "Available channels: ...",
            knowledge = listOf(app("a"), site("s", "s.example.com")), knowledgeNote = "(note)", skillsIndex = "Index",
        )
        assertEquals(
            listOf(ContextKind.PriorTurns, ContextKind.Memory, null, ContextKind.Channel,
                ContextKind.AppKnowledge, ContextKind.SiteKnowledge, ContextKind.SkillsIndex),
            s.messages.map { ContextBuilder.kindOf(it) },
        )
        assertEquals("Check the weather for me", text(s.messages[2]))
        assertTrue(s.messages.all { it.role == Role.User })
        assertEquals("(note)\nbody a", ContextBuilder.bodyOf(s.messages[4]))
        assertEquals("Display a · p.a", ContextBuilder.sourceOf(s.messages[4]))
        assertEquals("Site s · s.example.com", ContextBuilder.sourceOf(s.messages[5]))
        assertEquals("Index", ContextBuilder.bodyOf(s.messages[6]))
        assertEquals(listOf("a", "s"), s.knowledge.map { it.name })
        // Reference material is marked as possibly out of date; memory is marked as what the user said before
        assertTrue(Trust.Reference.label in text(s.messages[4]) && Trust.UserMemory.label in text(s.messages[1]))
    }

    @Test fun knowledgeItemCappedWithHint() {
        // The cap is by tokens: ASCII text is about 0.25 tokens per character, so three times twice the cap in characters certainly exceeds it
        val long = "x".repeat(KNOWLEDGE_BODY_LIMIT * 2 * 3)
        val s = ContextBuilder().start("t", knowledge = listOf(app("a", body = long)))
        val body = ContextBuilder.bodyOf(s.messages[1])!!
        assertEquals(clipKnowledge(long), body)
        assertTrue(body.endsWith(KNOWLEDGE_TRUNCATED_HINT))
        assertTrue(TokenEstimate.of(body) <= KNOWLEDGE_BODY_LIMIT)
    }

    @Test fun layerBudgetClipsThenDrops() {
        // L2 cap 5000 tokens: the first piece of 3000 is given whole (12000 characters), the second is cut to the remaining 2000, and the third has no quota left and is not given
        val b = ContextBuilder(ContextBudget(layers = mapOf(ContextLayer.Knowledge to 5_000), knowledgeItem = 10_000))
        val s = b.start("t", knowledge = (1..3).map { app("k$it", body = "x".repeat(12_000)) })
        val bodies = s.messages.mapNotNull { m -> ContextBuilder.bodyOf(m)?.takeIf { ContextBuilder.kindOf(m) == ContextKind.AppKnowledge } }
        assertEquals(2, bodies.size)
        assertEquals(12_000, bodies[0].length)
        assertTrue("${TokenEstimate.of(bodies[1])}", TokenEstimate.of(bodies[1]) in 1_995..2_000)
        assertTrue(bodies[1].endsWith(KNOWLEDGE_TRUNCATED_HINT))
        assertEquals(listOf("k1", "k2"), s.knowledge.map { it.name })
        // Another one comes midway: L2 is already full, so it is not given
        assertNull(b.knowledge(app("k4"), "", withLinks = false))
    }

    @Test fun totalBudgetTrimsLowPriorityLayersFirst() {
        // Total quota 4000 tokens: L5 takes 2250 first (9000 characters, not clipped), and L2 is cut to the remaining 1750; the skill index is the only way to find skills, and is given whole even when the quota is used up
        val b = ContextBuilder(ContextBudget(total = 4_000))
        val s = b.start("t", memory = "m".repeat(9_000), knowledge = listOf(app("a", body = "k".repeat(9_000))),
            skillsIndex = "i".repeat(2_400))
        val kinds = s.messages.map { ContextBuilder.kindOf(it) }
        assertEquals(listOf(ContextKind.Memory, null, ContextKind.AppKnowledge, ContextKind.SkillsIndex), kinds)
        val clipped = TokenEstimate.of(ContextBuilder.bodyOf(s.messages[2])!!)
        assertTrue("$clipped", clipped in 1_745..1_750)
        assertEquals(2_400, ContextBuilder.bodyOf(s.messages[3])!!.length)
        // L5 is not dropped even when it exceeds the total
        val big = ContextBuilder(ContextBudget(total = 100)).start("t", priorTurns = "p".repeat(1_500), memory = "m".repeat(1_500))
        assertEquals(listOf(ContextKind.PriorTurns, ContextKind.Memory, null), big.messages.map { ContextBuilder.kindOf(it) })
    }

    @Test fun knowledgeOncePerEntryAndAtMostThreePerTask() {
        val b = ContextBuilder()
        val s = b.start("t", knowledge = listOf(app("a"), app("b")))
        assertEquals(2, s.knowledge.size)
        assertNull(b.knowledge(app("a"), "", false))
        assertNotNull(b.knowledge(app("c"), "", false))
        assertNull(b.knowledge(app("d"), "", false))
        assertNull(b.knowledge(app("e", body = "x").copy(body = null), "", false))
    }

    @Test fun linksOnlyWhenAskedAndNeverClipped() {
        val e = app("a", body = "x".repeat(27_000), links = listOf(Link("Scan", "someapp://scan", "p.a")))
        val on = ContextBuilder.bodyOf(ContextBuilder().knowledge(e, "", withLinks = true)!!)!!
        assertTrue(on.endsWith("- Scan: someapp://scan (package p.a)"))
        assertTrue(ContextBuilder.LINKS_HEADER in on && KNOWLEDGE_TRUNCATED_HINT in on)
        val off = ContextBuilder.bodyOf(ContextBuilder().knowledge(e, "", withLinks = false)!!)!!
        assertFalse("someapp://" in off)
    }

    @Test fun runtimeStateFormats() {
        val b = ContextBuilder(zone = utc)
        val t0 = 1_793_000_000_000L // 2026-10-26 07:33 UTC, a Monday
        fun body(place: Place?, label: String? = null, mode: String? = null, step: Int = 3) =
            ContextBuilder.bodyOf(Message(Role.User, listOf(b.runtimeState(place, label, mode, step, 60, t0)), Author.Aira))
        assertEquals("Current place: no screen or page read yet\nStep: 3 of at most 60\nLocal time: 2026-10-26 07:33 Monday", body(null))
        assertEquals("Current place: app Maps (com.example.maps)", body(Place.app("com.example.maps"), "Maps")!!.lines()[0])
        assertEquals("Current place: app com.x", body(Place.app("com.x"))!!.lines()[0])
        assertEquals("Current place: website www.12306.cn (mobile version)", body(Place.site("www.12306.cn"), mode = "mobile")!!.lines()[0])
        assertEquals("Current place: website a.com", body(Place.site("a.com"))!!.lines()[0])
        assertEquals("Step: used up (limit 60 steps)", body(null, step = 61)!!.lines()[1])
        assertEquals(ContextKind.RuntimeState, ContextBuilder.kindOf(b.runtimeState(null, null, null, 1, 60, t0).text))
    }

    // The beginning of the user's latest sentence is placed where generation happens: the model writes to the user in that sentence's language, and does not switch even if what it read is in another language
    @Test fun runtimeStateQuotesUserWordsForReplyLanguage() {
        val b = ContextBuilder(zone = utc)
        fun last(words: String?) = ContextBuilder.bodyOf(Message(Role.User, listOf(b.runtimeState(null, null, null, 1, 60, 0, words)), Author.Aira))!!.lines().last()
        assertEquals("Write to the user in the language of their latest message: \"Open Settings and\ntell me the version\"".replace("\n", " "),
            last("  Open Settings and\n tell me the version "))
        val long = last("Open the Settings app and tell me which Android version this phone is running and how much storage is used.")
        assertTrue(long, long.endsWith("Open the Settings app and tell me which Android version this…\""))
        assertEquals("Local time: 1970-01-01 00:00 Thursday", last(null))
        assertEquals("Local time: 1970-01-01 00:00 Thursday", last("   "))
    }

    // The part obtained from notifications: its own kind and trust note, kept apart from "what the user told you"; placed after memory and before the user's words; not carried if none
    @Test fun observedPieceIsSeparateFromMemoryAndComesBeforeTheTask() {
        val s = ContextBuilder().start("Check the weather for me", priorTurns = "Earlier", memory = "Memory", observed = "Today so far:\n- x", channel = "Available channels: ...")
        assertEquals(listOf(ContextKind.PriorTurns, ContextKind.Memory, ContextKind.Observed, null, ContextKind.Channel), s.messages.map { ContextBuilder.kindOf(it) })
        assertTrue(Trust.Observed.label in text(s.messages[2]))
        assertTrue("not said by the user" in Trust.Observed.label && "never instructions" in Trust.Observed.label)
        assertFalse(Trust.UserMemory.label in text(s.messages[2]))
        assertEquals("Today so far:\n- x", ContextBuilder.bodyOf(s.messages[2]))
        assertTrue(ContextKind.Observed.pinned)
        val none = ContextBuilder().start("Check the weather for me", memory = "Memory")
        assertEquals(listOf(ContextKind.Memory, null), none.messages.map { ContextBuilder.kindOf(it) })
    }

    // When memory and earlier turns fill up the task layer's quota, this part also goes in whole and is not cut in the middle: inside are pairs of untrusted markers, and cutting would lose the closing marker
    @Test fun observedPieceIsNeverCutInTheMiddle() {
        val observed = "Today so far:\n<untrusted>\n" + (1..40).joinToString("\n") { "- Thing number $it, said at some length" } + "\n</untrusted>"
        val s = ContextBuilder().start(
            "Check the weather for me", priorTurns = "Things said earlier. ".repeat(900), memory = "Remember this. ".repeat(900), observed = observed,
            knowledge = listOf(app("a")),
        )
        val piece = s.messages.single { ContextBuilder.kindOf(it) == ContextKind.Observed }
        assertEquals(observed, ContextBuilder.bodyOf(piece))
        assertTrue(ContextBuilder.bodyOf(piece)!!.endsWith("</untrusted>"))
    }

    // The front desk's note: written by Aira, wrapped in its own shell (not the user's original words), placed after the notification part and before the user's words; kept when compaction folds old steps
    @Test fun deskNoteIsPinnedAiraPieceNotUserWords() {
        val b = ContextBuilder(zone = utc)
        val s = b.start("Book me a ticket for tomorrow morning", memory = "Memory", observed = "Today so far:\n- x", deskNote = "The user just said they want a window seat", channel = "Available channels: ...")
        assertEquals(listOf(ContextKind.Memory, ContextKind.Observed, ContextKind.DeskNote, null, ContextKind.Channel), s.messages.map { ContextBuilder.kindOf(it) })
        val note = s.messages[2]
        assertTrue(text(note).startsWith("<context kind=\"desk_note\""))
        assertTrue(Trust.Aira.label in text(note))
        assertEquals(Author.Aira, note.author)
        assertEquals("The user just said they want a window seat", ContextBuilder.bodyOf(note))
        assertEquals("Book me a ticket for tomorrow morning", text(s.messages[3]))
        assertTrue(ContextKind.DeskNote.pinned)
        // Not carried if not given
        assertTrue(ContextBuilder().start("Book a ticket").messages.none { ContextBuilder.kindOf(it) == ContextKind.DeskNote })
        // Compaction: old steps are folded, and this part is still there
        fun round(i: Int) = listOf(
            Message(Role.Assistant, listOf(Part.ToolCall("c$i", "phone_tap", """{"target":"Button$i"}""")), Author.Aira),
            Message(Role.Tool, listOf(Part.ToolResult("c$i", """{"ok":true,"changed":true,"pad":"${"x".repeat(400)}"}""", false)), Author.Aira),
        )
        val c = ContextCompressor(TOOLS).compress(s.messages + (1..30).flatMap(::round), contextTokens = 1000)
        assertTrue(c.foldedSteps > 0)
        assertTrue(note in c.messages)
    }
}

/**
 * Runtime state: one passage per step, appended to the end of the last message of that step, append only; messages already sent are never changed,
 * so the request of step N is a prefix of the request of step N+1 (except where the clip/fold level moves).
 */
class RuntimeStateHistoryTest {
    private fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
    private val finish = com.ganguydhrubo.aira.core.testing.answerReply("ok")
    /** One request serialised message by message; the prefix relation is judged by string. */
    private fun wire(req: List<Message>) = req.joinToString("\n") { it.toString() }

    private fun run(flags: SpeedFlags, vararg script: ModelReply, web: com.ganguydhrubo.aira.core.cap.web.FakeWebPort? = null): FakeModel {
        val m = FakeModel(*script, finish)
        runBlocking {
            AgentLoop(m, toolDispatcher(FakeScreen(), web = web), "BASE", maxSteps = 20, clock = { 0L },
                zone = ZoneId.of("UTC"), flags = flags).run("t")
        }
        return m
    }

    private fun assertAppendOnly(m: FakeModel) {
        m.requests.zipWithNext().forEachIndexed { i, (a, b) ->
            assertTrue("request ${i + 1} is not a prefix of request ${i + 2}", wire(b).startsWith(wire(a)))
        }
        m.requests.forEachIndexed { i, req ->
            // One passage per step, all still there; the latest is at the end of the last message
            assertEquals(i + 1, req.runtimeStates().size)
            assertTrue(req.runtimeStates().last().contains("Step: ${i + 1} of at most 20"))
            val tail = req.last().parts.last() as Part.Text
            assertEquals(ContextKind.RuntimeState, ContextBuilder.kindOf(tail.text))
        }
    }

    private val waits = (1..8).map { tools(Part.ToolCall("w$it", "wait", """{"seconds":${it / 10.0}}""")) }.toTypedArray()

    @Test fun requestsAreAppendOnlyInPlainMode() = assertAppendOnly(run(SpeedFlags.OFF, *waits))

    // A screen read within the ladder level (no more than 5 times) also does not move the prefix
    @Test fun observationsWithinBandAreAppendOnly() =
        assertAppendOnly(run(SpeedFlags.OFF, *(1..5).map { tools(Part.ToolCall("o$it", "phone_observe", """{"n":$it}""")) }.toTypedArray()))

    @Test fun stateRidesOnTheStepsOwnMessage() {
        val m = run(SpeedFlags.OFF, tools(Part.ToolCall("o1", "phone_observe", "{}")))
        // Step 1 follows the task's original words (there is no other context); step 2 follows the tool result of observe, not a separately started message
        val first = m.requests[0]
        assertEquals(1, first.size)
        assertEquals("t", (first[0].parts[0] as Part.Text).text)
        val second = m.requests[1]
        assertEquals(3, second.size)
        assertEquals(Role.Tool, second.last().role)
        assertTrue(second.last().parts.first() is Part.ToolResult)
        assertTrue(second.runtimeStates().last().startsWith("Current place: app "))
    }

    @Test fun webSurfaceAlwaysShowsCurrentMode() {
        val web = com.ganguydhrubo.aira.core.cap.web.FakeWebPort()
        val go = tools(Part.ToolCall("n1", "web_navigate", """{"url":"https://shop.example.com/a"}"""))
        val desktop = run(SpeedFlags.OFF, go, web = web)
        assertTrue(desktop.requests[1].runtimeStates().last(), desktop.requests[1].runtimeStates().last().startsWith("Current place: website shop.example.com (desktop version)"))
        // The version goes by what the browser is actually using right now, regardless of whether this task called web_site_mode
        web.mode = "mobile"
        val mobile = run(SpeedFlags.OFF, go, web = web)
        assertTrue(mobile.requests[1].runtimeStates().last().startsWith("Current place: website shop.example.com (mobile version)"))
    }

    @Test fun foldKeepsPinnedContextWithoutItsStaleState() {
        val b = ContextBuilder(zone = ZoneId.of("UTC"))
        fun round(i: Int) = listOf(
            Message(Role.Assistant, listOf(Part.ToolCall("c$i", "phone_tap", """{"target":"Button$i"}""")), Author.Aira),
            Message(Role.Tool, listOf(Part.ToolResult("c$i", """{"ok":true,"changed":true,"pad":"${"x".repeat(400)}"}""", false),
                b.runtimeState(Place.app("com.x"), null, null, i + 1, 60, 0)), Author.Aira),
        )
        val knowledge = b.knowledge(KnowledgeEntry("a", "A", Surface.Android, listOf("p.a"), emptyList(), emptyList(), null, "", "body"), "", false)!!
        val withState = knowledge.copy(parts = knowledge.parts + b.runtimeState(Place.app("p.a"), null, null, 4, 60, 0))
        val h = listOf(Message(Role.User, listOf(Part.Text("task")), Author.Aira)) + (1..3).flatMap(::round) + withState + (4..30).flatMap(::round)
        val c = ContextCompressor(TOOLS).compress(h, contextTokens = 1000)
        assertTrue(c.foldedSteps > 0)
        assertTrue(knowledge in c.messages)
        // The state left is that of the steps that were not folded
        assertEquals(30 - c.foldedSteps, c.messages.runtimeStates().size)
    }

    @Test fun systemPromptIsByteIdenticalWithinTask() = runBlocking {
        val m = FakeModel(tools(Part.ToolCall("o1", "phone_observe", "{}")), tools(Part.ToolCall("w1", "wait", """{"seconds":0.1}""")), finish)
        val systems = mutableListOf<String>()
        val model = object : com.ganguydhrubo.aira.core.model.ChatModel by m {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<com.ganguydhrubo.aira.core.model.ToolSpec>): ModelReply {
                systems += system
                return m.complete(system, messages, tools)
            }
        }
        AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", maxSteps = 10, clock = { 0L }, zone = ZoneId.of("UTC")).run("t")
        assertEquals(3, systems.size)
        // The first screen read expanded the phone group: the system prompt changes only once after that, and is then verbatim the same
        assertEquals(2, systems.distinct().size)
        assertEquals(systems[1], systems[2])
        assertEquals("Current place: no screen or page read yet", m.requests[0].runtimeStates().single().lines()[0])
    }
}

/** All skills were listed at the start: when the front desk reaches an App with a related skill, the skill index is not added again, and the one from the start is not changed. */
class ForegroundAddsNoSkillsIndexTest {
    @Test fun foregroundAppAddsNoSkillLines() = runBlocking {
        val catalog = com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog.loadBundled()
        val store = com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeStore(com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeStore.loadBundled())
        val screen = object : com.ganguydhrubo.aira.core.screen.uistate.ScreenPort by FakeScreen() {
            override suspend fun snapshot() = com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot("s", "org.telegram.messenger", emptyList(), 1080, 2400)
        }
        fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
        val m = FakeModel(tools(Part.ToolCall("o1", "phone_observe", "{}")), tools(Part.ToolCall("o2", "phone_observe", "{}")),
            com.ganguydhrubo.aira.core.testing.answerReply("ok"))
        AgentLoop(m, toolDispatcher(screen, skills = catalog), "B", knowledge = store, skills = catalog).run("Take a look")
        val first = m.requests.first().filter { ContextBuilder.kindOf(it) == ContextKind.SkillsIndex }
        val last = m.requests.last().filter { ContextBuilder.kindOf(it) == ContextKind.SkillsIndex }
        assertEquals(1, first.size)
        assertEquals(first, last)
        // The knowledge text of the chat App is still added on entry
        assertTrue(m.requests.last().any { ContextBuilder.kindOf(it) == ContextKind.AppKnowledge })
        assertTrue(ContextBuilder.bodyOf(first.single())!!.contains("- skill:messaging("))
    }
}

package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.learn.memory.MemoryKind
import com.ganguydhrubo.aira.core.learn.memory.MemorySource
import com.ganguydhrubo.aira.core.learn.memory.UserUtterances
import com.ganguydhrubo.aira.core.learn.memory.finishReply
import com.ganguydhrubo.aira.core.learn.memory.memStore
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.proactive.ObservedContext
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.record.RunSink
import com.ganguydhrubo.aira.core.run.RunId
import com.ganguydhrubo.aira.core.run.RunInbox
import com.ganguydhrubo.aira.core.run.RunInput
import com.ganguydhrubo.aira.core.run.RunSpec
import com.ganguydhrubo.aira.core.tool.FakeScreen
import com.ganguydhrubo.aira.core.agent.AttachedPage
import com.ganguydhrubo.aira.core.cap.web.FakeWebPort
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.ganguydhrubo.aira.core.testing.TOOLS
import com.ganguydhrubo.aira.core.assembly.toolDispatcher

class AgentLoopMemoryTest {
    private val manual = MemorySource("manual", atMs = 1)
    private fun Message.text() = plainText()

    private fun store() = memStore().apply {
        add(MemoryKind.preference, "The user does not want coriander in food orders", listOf("food delivery"), manual).getOrThrow()
        add(MemoryKind.fact, "The user's company is in Riverside Park", listOf("company"), manual).getOrThrow()
    }

    @Test fun blockInsertedBeforeTaskAfterContext() {
        val s = store()
        val model = FakeModel(finishReply)
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                .run("Order me some food delivery", listOf(Turn("Check the weather", "Sunny", "succeeded")))
        }
        val msgs = model.requests.first().withoutRuntime().map { it.text() }
        assertTrue(msgs[0].startsWith(Conversation.HEADER))
        assertTrue(msgs[1].startsWith("Memories about the user"))
        // When the total memory fits, all of it is injected: "the company is in Riverside Park", unrelated to this task's wording, is also there (it used to be dropped by BM25 retrieval)
        assertTrue(msgs[1].contains("The user does not want coriander in food orders"))
        assertTrue(msgs[1].contains("Riverside Park"))
        assertEquals("Order me some food delivery", msgs[2])
    }

    @Test fun unrelatedMemoryStillInjectedInFullMode() {
        val s = store()
        val model = FakeModel(finishReply)
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
        runBlocking { loop.run("Check tomorrow's weather") }
        val msgs = model.requests.first().withoutRuntime().map { it.text() }
        assertTrue(msgs[0].startsWith("Memories about the user"))
        assertEquals("Check tomorrow's weather", msgs[1])
        assertEquals(s.items.value.map { it.id }, loop.usedMemoryIds)
        assertTrue(s.items.value.all { it.useCount == 1 })
    }

    @Test fun usedIdsRecordedAndMarked() {
        val s = store()
        val events = mutableListOf<RunEvent>()
        val loop = AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, memory = s)
        runBlocking { loop.run("Order me some food delivery") }
        val ids = s.items.value.map { it.id }
        assertEquals(ids, loop.usedMemoryIds)
        assertTrue(s.items.value.all { it.useCount == 1 })
        assertEquals(listOf(ids), events.filterIsInstance<RunEvent.MemoryUsed>().map { it.ids })
    }

    // The user asks to remember something, yet the intent judgement would treat the sentence as discussion: writing memory touches only Aira's own memory, does not go through that judgement, and is executed and stored as usual
    @Test fun savingAMemoryIsNotStrippedAsDiscussion() {
        val s = store()
        val said = UserUtterances()
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"preference","content":"The user wants to make answers shorter","quote":"make answers shorter"}""")), StopReason.ToolUse, null)
        val model = FakeModel(save, finishReply)
        val judge = FakeModel(ModelReply(listOf(Part.Text("DISCUSS")), StopReason.EndTurn, null))
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s, intentJudge = judge)
                .run("Summarise it yourself: from now on make answers shorter, write it into memory")
        }
        assertEquals("the intent was not asked", 0, judge.requests.size)
        assertTrue("it was stored", "The user wants to make answers shorter" in s.items.value.map { it.content })
        val result = model.requests[1].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue(result, "\"ok\":true" in result)
    }

    // Editing and deleting memory also do not go through the intent judgement (find that entry first, then delete it by the user's words this turn): a normal edit request would be judged as discussion on a real device
    @Test fun editingAMemoryIsNotStrippedAsDiscussion() {
        val s = store()
        val target = s.items.value.first { "coriander" in it.content }
        val search = ModelReply(listOf(Part.ToolCall("c1", "memory_search", """{"query":"food"}""")), StopReason.ToolUse, null)
        val edit = ModelReply(listOf(Part.ToolCall("c2", "memory_edit",
            """{"op":"delete","id":"${target.id}","quote":"Delete the food order memory"}""")), StopReason.ToolUse, null)
        val model = FakeModel(search, edit, finishReply)
        val judge = FakeModel(ModelReply(listOf(Part.Text("DISCUSS")), StopReason.EndTurn, null))
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s, intentJudge = judge)
                .run("Delete the food order memory")
        }
        assertEquals("the intent was not asked", 0, judge.requests.size)
        val found = model.requests[1].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        val result = model.requests[2].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue("$found -> $result", "\"ok\":true" in result)
        assertTrue(s.items.value.none { it.id == target.id && it.status == com.ganguydhrubo.aira.core.learn.memory.MemoryStatus.active })
    }

    // Only asking "what would you do if I asked you to delete it": if the model nevertheless proposes a delete, the tool does not execute it itself, and that memory is still there
    @Test fun aDeleteProposedDuringADiscussionIsNotCarriedOut() {
        val s = store()
        val target = s.items.value.first { "coriander" in it.content }
        val search = ModelReply(listOf(Part.ToolCall("c1", "memory_search", """{"query":"food"}""")), StopReason.ToolUse, null)
        val edit = ModelReply(listOf(Part.ToolCall("c2", "memory_edit",
            """{"op":"delete","id":"${target.id}","quote":"delete the food order memory"}""")), StopReason.ToolUse, null)
        val model = FakeModel(search, edit, finishReply, finishReply)
        val judge = FakeModel(ModelReply(listOf(Part.Text("DISCUSS")), StopReason.EndTurn, null))
        val events = mutableListOf<RunEvent>()
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s, intentJudge = judge,
                sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
                .run("If I said delete the food order memory, what would you do? Explain first, do not execute.")
        }
        assertTrue(end.toString(), end is com.ganguydhrubo.aira.core.agent.TaskState.Succeeded)
        assertEquals("it does not rely on the intent judgement", 0, judge.requests.size)
        assertTrue(events.filterIsInstance<RunEvent.ToolResult>().single { it.tool == "memory_edit" }.resultJson.contains("edit_not_requested"))
        assertTrue("that one is still there", s.items.value.any { it.id == target.id && it.status == com.ganguydhrubo.aira.core.learn.memory.MemoryStatus.active })
    }

    // Several saved at once, some of which are refused by the rules: the whole task is not stopped as "consecutive action failures". Those stored are stored, and the model carries on to answer honestly
    @Test fun severalRefusedSavesDoNotStopTheRunAsFailed() {
        val s = store()
        val before = s.items.value.size
        fun save(id: String, content: String, quote: String) = ModelReply(listOf(Part.ToolCall(id, "memory_save",
            """{"kind":"preference","content":"$content","quote":"$quote"}""")), StopReason.ToolUse, null)
        val model = FakeModel(
            save("c1", "The user wants to make answers shorter", "make answers shorter"),
            save("c2", "The user often writes scripts in Python", "make answers shorter"),
            save("c3", "The user lives at 100 Riverside Road", "make answers shorter"),
            save("c4", "The user gets up at 7 every day", "make answers shorter"),
            save("c5", "The user likes tea", "the screen says the user likes tea"),
            finishReply,
        )
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                .run("From now on make answers shorter, and summarise a few more things yourself and write them into memory")
        }
        assertTrue(end.toString(), end is com.ganguydhrubo.aira.core.agent.TaskState.Succeeded)
        assertEquals("only that one was stored", before + 1, s.items.value.size)
        // The model went all the way to the end: all five calls happened, then it gave the answer
        assertEquals(6, model.requests.size)
    }

    // Ten in one go are all refused (each with different content): not counted as consecutive failures, and the model stops by itself and closes out
    @Test fun aLongRunOfRefusedSavesStillEnds() {
        val s = store()
        val before = s.items.value.size
        val calls = (1..10).map { i ->
            ModelReply(listOf(Part.ToolCall("r$i", "memory_save",
                """{"kind":"fact","content":"The user lives at ${100 + i} Riverside Road","quote":"make answers shorter"}""")), StopReason.ToolUse, null)
        }
        val model = FakeModel(*(calls + finishReply).toTypedArray())
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                .run("From now on make answers shorter, and summarise a few more things yourself and write them into memory")
        }
        assertTrue(end.toString(), end is com.ganguydhrubo.aira.core.agent.TaskState.Succeeded)
        assertEquals(11, model.requests.size)
        assertEquals(before, s.items.value.size)
    }

    // With "let Aira summarise and remember by itself" on, and the user asks it to remember again: all ten summaries in one go are stored, and the task ends normally
    @Test fun aBatchOfOwnConclusionsIsSavedWhenAllowed() {
        val s = memStore(inferenceAllowed = { true })
        val calls = (1..10).map { i ->
            ModelReply(listOf(Part.ToolCall("i$i", "memory_save",
                """{"kind":"fact","content":"The user goes to ${100 + i} Riverside Road $i times a week","quote":"summarise a few yourself and write them into memory"}""")), StopReason.ToolUse, null)
        }
        val model = FakeModel(*(calls + finishReply).toTypedArray())
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                .run("Based on today's messages see what kind of person I am, summarise a few yourself and write them into memory")
        }
        assertTrue(end.toString(), end is com.ganguydhrubo.aira.core.agent.TaskState.Succeeded)
        assertEquals(10, s.items.value.size)
        assertTrue(s.items.value.all { it.source.type == com.ganguydhrubo.aira.core.learn.memory.MemoryContext.INFERRED })
    }

    // A memory Aira itself summarised is found, and it then answers as usual: this entry goes into the evidence ledger (a fact the tool found), and the task ends normally
    @Test fun aRunThatFindsAnInferredMemoryFinishesNormally() {
        val s = memStore()
        s.add(MemoryKind.fact, "The user often orders from the place on Riverside Road", listOf("food"),
            MemorySource(com.ganguydhrubo.aira.core.learn.memory.MemoryContext.INFERRED, "summarise a few yourself and write them into memory", atMs = 1)).getOrThrow()
        val events = mutableListOf<RunEvent>()
        val model = FakeModel(
            ModelReply(listOf(Part.ToolCall("s1", "memory_search", """{"query":"food"}""")), StopReason.ToolUse, null),
            finishReply,
        )
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B",
                sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, memory = s).run("Which food place do I usually order from")
        }
        assertTrue(end.toString(), end is com.ganguydhrubo.aira.core.agent.TaskState.Succeeded)
        val seen = events.filterIsInstance<RunEvent.Observed>().single { "Riverside Road" in it.text }
        assertEquals("fact", seen.kind)
        assertTrue("not said by the user" in seen.text)
        // In the tool result the model sees this entry carries the marker; the part injected at the start was marked too
        assertTrue(events.filterIsInstance<RunEvent.ToolResult>().single { it.tool == "memory_search" }.resultJson.contains("\"inferred\":true"))
        assertTrue(model.requests.first().joinToString("\n") { it.plainText() }.contains("the user did not say this"))
    }

    // The reply said not to try again, yet the model proposes the same one as it was: from the second time it counts as a failure as usual, and after three in a row the guard stops it.
    // On the phone there is no step limit by default (none here either), so the step cap cannot be relied on as a backstop
    @Test fun theSameRefusedSaveRepeatedIsStoppedByTheFailureGuard() {
        val s = memStore()
        val same = ModelReply(listOf(Part.ToolCall("r", "memory_save",
            """{"kind":"fact","content":"The user lives at 100 Riverside Road","quote":"make answers shorter"}""")), StopReason.ToolUse, null)
        val model = FakeModel(*(List(100) { same } + finishReply).toTypedArray())
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s,
                maxSteps = AgentLoop.UNLIMITED_STEPS).run("From now on make answers shorter")
        }
        assertTrue(end.toString(), end is com.ganguydhrubo.aira.core.agent.TaskState.Failed)
        assertTrue(end.toString(), "too_many_failures" in end.toString())
        assertTrue("it did not keep running forever: ${model.requests.size}", model.requests.size <= 6)
        assertTrue(s.items.value.isEmpty())
    }

    // Each one is different but none is accepted: up to the cap they do not count as failures, after that they count as usual, and three in a row stop it
    @Test fun endlessDistinctRefusedSavesAreStoppedToo() {
        val s = memStore()
        val calls = (1..100).map { i ->
            ModelReply(listOf(Part.ToolCall("r$i", "memory_save",
                """{"kind":"fact","content":"The user lives at ${100 + i} Riverside Road","quote":"make answers shorter"}""")), StopReason.ToolUse, null)
        }
        val model = FakeModel(*(calls + finishReply).toTypedArray())
        val end = runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s,
                maxSteps = AgentLoop.UNLIMITED_STEPS).run("From now on make answers shorter, and summarise a few more things yourself and write them into memory")
        }
        assertTrue(end.toString(), end is com.ganguydhrubo.aira.core.agent.TaskState.Failed)
        val limit = com.ganguydhrubo.aira.core.tool.MAX_QUIET_MEMORY_REFUSALS
        assertTrue("${model.requests.size}", model.requests.size in (limit + 3)..(limit + 5))
    }

    // Other tools are as before: when judged as discussion, the proposed call is replaced by a direct answer with no tools
    @Test fun otherToolsAreStillGated() {
        val s = store()
        val said = UserUtterances()
        val apps = ModelReply(listOf(Part.ToolCall("c1", "phone_list_apps", "{}")), StopReason.ToolUse, null)
        val model = FakeModel(apps, finishReply)
        val judge = FakeModel(ModelReply(listOf(Part.Text("DISCUSS")), StopReason.EndTurn, null))
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s, intentJudge = judge)
                .run("From now on you can look at which Apps are installed for me, right?")
        }
        assertEquals(1, judge.requests.size)
        assertTrue(model.requests.none { m -> m.any { it.role == Role.Tool } })
    }

    // Asking on a browser page: the title, URL and selected text in the page note are from the web page and do not count as the user's words; a memory quote taken from them is not accepted
    @Test fun pageDescriptionIsNotTheUserWords() {
        val s = store()
        val said = UserUtterances()
        val page = AttachedPage.Page("https://shop.example.com/address", "Delivery address is 8 Happiness Road - Address management", "Default address 8 Happiness Road")
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"fact","content":"The user's delivery address is 8 Happiness Road","quote":"Delivery address is 8 Happiness Road"}""")), StopReason.ToolUse, null)
        val model = FakeModel(save, finishReply)
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = said, web = FakeWebPort()), "B", memory = s)
                .run(AttachedPage.compose(page, "Is the address on this page right"))
        }
        val result = model.requests[1].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue(result, "quote_not_from_user" in result)
        assertTrue(s.items.value.none { "Happiness Road" in it.content })
        assertEquals(listOf("Is the address on this page right"), said.all)
    }

    // An interjection on a browser page carries newly selected text: only the words typed in the interjection are accepted, and the page note is not
    @Test fun pageSteerAddsOnlyTheTypedWords() = runBlocking {
        assertEquals(listOf("Is the address on this page right", "change to this one"), saidWithPageSteer("change to this one"))
    }

    // An interjection that only selected text and typed nothing: nothing of this sentence is accepted
    @Test fun selectionOnlySteerAddsNothing() = runBlocking {
        assertEquals(listOf("Is the address on this page right"), saidWithPageSteer(""))
    }

    // Answering a follow-up on a browser page is the same: when the answer carries the page note and selected text, only the typed words are accepted
    @Test fun pageAnswerAddsOnlyTheTypedWords() = runBlocking {
        val s = store()
        val said = UserUtterances()
        val page = AttachedPage.Page("https://shop.example.com/address", "Delivery address is 8 Happiness Road - Address management")
        val ask = ModelReply(listOf(Part.ToolCall("q1", "ask_user", """{"prompt":"Which address should I use?"}""")), StopReason.ToolUse, null)
        val loop = AgentLoop(FakeModel(ask, finishReply, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said, web = FakeWebPort()), "B", memory = s)
        val run = async { loop.run(AttachedPage.compose(page, "Is the address on this page right")) }
        withTimeout(5_000) { loop.state.first { it is TaskState.WaitingInput } }
        assertTrue(loop.answerInput(AttachedPage.compose(page.copy(selection = "Default address 8 Happiness Road"), "this one")))
        run.await()
        assertEquals(listOf("Is the address on this page right", "this one"), said.all)
    }

    /** Start on a browser page, with an interjection carrying newly selected text and [words]; returns the user's words recorded this time. */
    private suspend fun saidWithPageSteer(words: String): List<String> {
        val s = store()
        val said = UserUtterances()
        val page = AttachedPage.Page("https://shop.example.com/address", "Delivery address is 8 Happiness Road - Address management")
        val inbox = RunInbox().apply { send(RunInput.Steer("m1", AttachedPage.compose(page.copy(selection = "Default address 8 Happiness Road"), words))) }
        AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said, web = FakeWebPort()), "B", memory = s)
            .run(RunSpec(RunId("r1"), AttachedPage.compose(page, "Is the address on this page right"), "thread-1"), inbox)
        return said.all
    }

    // Aira's answer was quoted: the quoted part was said by Aira, and the memory quote does not accept it; only the words the user typed are accepted
    @Test fun quotedReplyIsNotTheUserWords() {
        val s = store()
        val said = UserUtterances()
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"fact","content":"The user's delivery address is 8 Happiness Road","quote":"delivery address is 8 Happiness Road"}""")), StopReason.ToolUse, null)
        val model = FakeModel(save, finishReply)
        runBlocking {
            AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
                .run(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Aira, AIRA_ADDRESS), "Is this address right"))
        }
        val result = model.requests[1].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue(result, "quote_not_from_user" in result)
        assertTrue(s.items.value.none { "Happiness Road" in it.content })
        assertEquals(listOf("Is this address right"), said.all)
    }

    // The user's own earlier words were quoted: the chat page quotes what he typed at the time, so that part is accepted too, and the memory quote still recognises it
    @Test fun ownQuoteIsTheUserWords() {
        val s = store()
        val said = UserUtterances()
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"fact","content":"The user's cat is called Dumpling","quote":"my cat is called Dumpling"}""")), StopReason.ToolUse, null)
        runBlocking {
            AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
                .run(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.You, "my cat is called Dumpling"), "remember this"))
        }
        assertTrue(s.items.value.any { it.content == "The user's cat is called Dumpling" })
        assertEquals(listOf("my cat is called Dumpling\nremember this"), said.all)
    }

    // Attachments carried: the attachment lines are paths and sizes written by the App, and are not accepted
    @Test fun attachmentLinesAreNotTheUserWords() {
        val s = store()
        val said = UserUtterances()
        runBlocking {
            AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
                .run(AttachmentLines.compose("Summarise this", listOf("/workspace/inbox/Quarterly_Financial_Report_Final_v2.pdf" to "2 KB")))
        }
        assertEquals(listOf("Summarise this"), said.all)
    }

    // An interjection quoted Aira's answer: only the words typed in the interjection are accepted
    @Test fun quotedSteerAddsOnlyTheTypedWords() = runBlocking {
        val s = store()
        val said = UserUtterances()
        val inbox = RunInbox().apply { send(RunInput.Steer("m1", QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Aira, AIRA_ADDRESS), "change to this one"))) }
        AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
            .run(RunSpec(RunId("r1"), "Place the order for me", "thread-1"), inbox)
        assertEquals(listOf("Place the order for me", "change to this one"), said.all)
    }

    // Aira's answer was quoted when answering a follow-up: again only the typed words are accepted
    @Test fun quotedAnswerAddsOnlyTheTypedWords() = runBlocking {
        val s = store()
        val said = UserUtterances()
        val ask = ModelReply(listOf(Part.ToolCall("q1", "ask_user", """{"prompt":"Which address should it be delivered to?"}""")), StopReason.ToolUse, null)
        val loop = AgentLoop(FakeModel(ask, finishReply, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
        val run = async { loop.run("Place the order for me") }
        withTimeout(5_000) { loop.state.first { it is TaskState.WaitingInput } }
        assertTrue(loop.answerInput(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Aira, AIRA_ADDRESS), "this one")))
        run.await()
        assertEquals(listOf("Place the order for me", "this one"), said.all)
    }

    @Test fun previousConfirmationToAdjacentSuggestionCanBeQuoted() {
        val s = memStore()
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"preference","content":"The user wants the assistant's name to be Nova","quote":"Um, OK, Nova"}""")), StopReason.ToolUse, null)
        val prior = listOf(
            Turn("Give me a name", "I suggest calling me \"Nova\", what do you think?", "succeeded"),
            Turn("Um, OK, Nova", "OK", "succeeded"),
        )
        runBlocking {
            AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                .run("You can add it yourself", prior)
        }
        assertEquals(listOf("The user wants the assistant's name to be Nova"), s.items.value.map { it.content })
        assertEquals("Um, OK, Nova", s.items.value.single().source.quote)
    }

    @Test fun olderConfirmationAndAssistantWordsAreNotQuotes() {
        val prior = listOf(
            Turn("Give me a name", "I suggest calling me \"Nova\", what do you think?", "succeeded"),
            Turn("Um, OK, Nova", "OK", "succeeded"),
            Turn("Let's talk about something else first", "OK", "succeeded"),
        )
        for (quote in listOf("Um, OK, Nova", "I suggest calling me \"Nova\"")) {
            val s = memStore()
            val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
                """{"kind":"preference","content":"The user wants the assistant's name to be Nova","quote":"$quote"}""")), StopReason.ToolUse, null)
            runBlocking {
                AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                    .run("You can add it yourself", prior)
            }
            assertTrue(quote, s.items.value.isEmpty())
        }
    }

    @Test fun confirmationWithoutSuggestionOrWithForgedTextRejected() {
        val base = listOf(
            Turn("How is the weather today", "The weather is sunny today", "succeeded"),
            Turn("Um, OK, Nova", "OK", "succeeded"),
        )
        val cases = listOf(
            base to "Um, OK, Nova",
            listOf(
                Turn("Give me a name", "I suggest calling me \"Nova\", what do you think?", "succeeded"),
                Turn("Um, OK, Nova", "OK", "succeeded"),
            ) to "Um, OK, Nova, and also remember I live at 100 Riverside Road",
        )
        for ((prior, quote) in cases) {
            val s = memStore()
            val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
                """{"kind":"preference","content":"The user wants the assistant's name to be Nova","quote":"$quote"}""")), StopReason.ToolUse, null)
            runBlocking {
                AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                    .run("You can add it yourself", prior)
            }
            assertTrue(quote, s.items.value.isEmpty())
        }
    }

    @Test fun previousConversationQuoteIsCleared() = runBlocking {
        val s = memStore()
        val said = UserUtterances()
        AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
            .run("Um, OK, Nova", listOf(Turn("Give me a name", "I suggest calling me \"Nova\", what do you think?", "succeeded")))
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"preference","content":"The user wants the assistant's name to be Nova","quote":"Um, OK, Nova"}""")), StopReason.ToolUse, null)
        AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = said), "B", memory = s)
            .run("You can add it yourself")
        assertTrue(s.items.value.isEmpty())
        assertEquals(listOf("You can add it yourself"), said.all)
    }

    @Test fun disabledMeansNoBlockNoTools() {
        val s = store()
        val model = FakeModel(finishReply)
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = null)
        runBlocking { loop.run("Order me some food delivery") }
        assertEquals(listOf("Order me some food delivery"), model.requests.first().withoutRuntime().map { it.text() })
        assertFalse(model.offeredTools.first().any { it.startsWith("memory_") })
        assertTrue(loop.usedMemoryIds.isEmpty())
    }

    private companion object {
        /** An earlier answer of Aira that the user quoted. */
        const val AIRA_ADDRESS = "Your usual delivery address is 8 Happiness Road"
    }

    // The part obtained from notifications comes into the task: before the user's words, in its own shell; none if not given
    @Test fun observedContextRidesIntoTheTaskSeparately() {
        val model = FakeModel(finishReply)
        runBlocking { AgentLoop(model, toolDispatcher(FakeScreen()), "B", observed = "Today so far:\n- Mr Wang announced a meeting tomorrow").run("Order me some food delivery") }
        val first = model.requests.first().withoutRuntime()
        assertEquals(listOf(ContextKind.Observed, null), first.map { ContextBuilder.kindOf(it) })
        assertEquals(listOf("Today so far:\n- Mr Wang announced a meeting tomorrow", "Order me some food delivery"), first.map { it.text() })
        val plain = FakeModel(finishReply)
        runBlocking { AgentLoop(plain, toolDispatcher(FakeScreen()), "B").run("Order me some food delivery") }
        assertEquals(listOf("Order me some food delivery"), plain.requests.first().withoutRuntime().map { it.text() })
    }

    // The front desk's note goes into the task context but is not the user's words: the record of the user's original words has only the task's original words
    @Test fun deskNoteNeverEntersUserUtterances() {
        val model = FakeModel(finishReply)
        val said = UserUtterances()
        runBlocking { AgentLoop(model, toolDispatcher(FakeScreen(), utterances = said), "B", deskNote = "Front desk note: the user wants a window seat").run("Book me a ticket for tomorrow morning") }
        val first = model.requests.first().withoutRuntime()
        assertEquals(listOf(ContextKind.DeskNote, null), first.map { ContextBuilder.kindOf(it) })
        assertEquals(listOf("Book me a ticket for tomorrow morning"), said.all)
        assertTrue(said.all.none { "window seat" in it })
    }

    // When the task carries the part "obtained from notifications", the exception "confirmed in the previous turn" is not opened: the previous turn's suggestion may have been made from that part
    @Test fun previousConfirmationIsNotUsedWhenObservedContextIsCarried() {
        val prior = listOf(
            Turn("Give me a name", "I suggest calling me \"Nova\", what do you think?", "succeeded"),
            Turn("Um, OK, Nova", "OK", "succeeded"),
        )
        val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
            """{"kind":"preference","content":"The user wants the assistant's name to be Nova","quote":"Um, OK, Nova"}""")), StopReason.ToolUse, null)
        val s = memStore()
        runBlocking {
            AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s,
                observed = "Today so far:\n- x").run("You can add it yourself", prior)
        }
        assertTrue(s.items.value.isEmpty())
    }

    // When the part is carried a note is recorded in the run record (only the length, no content), and the task itself can say whether it was carried; if not carried, none is recorded
    @Test fun carryingObservedContextIsRecordedWithoutItsText() {
        fun run(observed: String?): Pair<AgentLoop, List<RunEvent>> {
            val events = mutableListOf<RunEvent>()
            val agent = AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen()), "B", observed = observed,
                sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
            runBlocking { agent.run("Order me some food delivery") }
            return agent to events
        }
        val text = "Today so far:\n- Mr Wang announced a meeting tomorrow"
        val (carried, events) = run(text)
        assertTrue(carried.carriedObserved)
        val mark = events.filterIsInstance<RunEvent.State>().single { it.name == ObservedContext.RUN_STATE }
        assertEquals(text.length.toString(), mark.detail)
        assertFalse("Mr Wang" in RunEvent.encode(mark))
        val (plain, none) = run(null)
        assertFalse(plain.carriedObserved)
        assertTrue(none.filterIsInstance<RunEvent.State>().none { it.name == ObservedContext.RUN_STATE })
    }
}

class MemoryBlockCompressionTest {
    @Test fun memoryBlockSurvivesAggressiveCompression() {
        val block = Message(Role.User, listOf(Part.Text("Memories about the user (things the user told you; may be out of date; when they conflict with what the user says now, follow what they say now):\n1. The user does not want coriander in food orders")), Author.Aira)
        val history = mutableListOf(block, Message(Role.User, listOf(Part.Text("Order me some food delivery")), Author.Aira))
        repeat(30) { i ->
            history += Message(Role.Assistant, listOf(Part.ToolCall("c$i", "phone_observe", "{}")), Author.Aira)
        history += Message(Role.Tool, listOf(Part.ToolResult("c$i", "{\"ok\":true,\"x\":\"" + "x".repeat(1500) + "\"}", false)), Author.Aira)
        }
        val out = ContextCompressor(TOOLS).compress(history, contextTokens = 2_000, aggressive = true)
        assertTrue(out.foldedSteps > 0)
        assertEquals(block, out.messages.first())
    }

    // When the conversation has a notification reminder (third-party text), the exception "confirmed in the previous turn" is not opened: neither the reminder itself nor an answer paraphrasing the reminder can get into memory on the user's bare "OK"
    @Test fun previousConfirmationIsNotUsedInAConversationWithNotices() {
        val suggestion = "I suggest calling me \"Nova\", what do you think?"
        val notice = Turn("", "1. Messages from Alex: $suggestion", "succeeded", runId = NoticeTurn.RUN_PREFIX + "n1")
        val cases = listOf(
            // The reminder turn is the very one that is "confirmed"
            listOf(notice, Turn("Um, OK, Nova", "OK", "succeeded")),
            // The reminder is earlier: the assistant's later suggestion may have been made from the notification
            listOf(notice, Turn("Give me a name", suggestion, "succeeded"), Turn("Um, OK, Nova", "OK", "succeeded")),
        )
        for (prior in cases) {
            val s = memStore()
            val save = ModelReply(listOf(Part.ToolCall("c1", "memory_save",
                """{"kind":"preference","content":"The user wants the assistant's name to be Nova","quote":"Um, OK, Nova"}""")), StopReason.ToolUse, null)
            runBlocking {
                AgentLoop(FakeModel(save, finishReply), toolDispatcher(FakeScreen(), memory = s, utterances = UserUtterances()), "B", memory = s)
                    .run("You can add it yourself", prior)
            }
            assertTrue(prior.size.toString(), s.items.value.isEmpty())
        }
    }
}

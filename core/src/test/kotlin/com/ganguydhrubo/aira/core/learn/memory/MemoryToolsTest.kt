package com.ganguydhrubo.aira.core.learn.memory

import com.ganguydhrubo.aira.core.agent.AgentLoop
import com.ganguydhrubo.aira.core.tool.execute
import com.ganguydhrubo.aira.core.agent.FakeModel
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.record.RunSink
import com.ganguydhrubo.aira.core.screen.uistate.ScreenPort
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.UiElement
import com.ganguydhrubo.aira.core.tool.FakeScreen
import com.ganguydhrubo.aira.core.tool.HandBack
import com.ganguydhrubo.aira.core.tool.HandBackOutcome
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.ganguydhrubo.aira.core.assembly.toolDispatcher

private class MemPersistence : MemoryPersistence {
    override fun load() = emptyList<MemoryItem>()
    override fun save(items: List<MemoryItem>) {}
}

internal fun memStore(inferenceAllowed: () -> Boolean = { false }): MemoryStore {
    var seq = 0
    return MemoryStore(MemPersistence(), clock = { 1L }, ids = { "id${++seq}" }, inferenceAllowed = inferenceAllowed)
}

private var callSeq = 0
internal fun memCall(name: String, args: JsonObject = JsonObject(emptyMap())) = Part.ToolCall("mc${++callSeq}", name, args.toString())
internal fun toolReply(c: Part.ToolCall) = ModelReply(listOf(c), StopReason.ToolUse, null)
// No keywords by default: an English keyword the user never said is itself a detail not from the user and would turn the save into an inferred one
internal fun saveArgs(kind: String, content: String, quote: String, keywords: List<String> = emptyList()) = buildJsonObject {
    put("kind", kind); put("content", content); put("quote", quote); putJsonArray("keywords") { keywords.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
}
internal fun editArgs(op: String, id: String, quote: String, content: String? = null) = buildJsonObject {
    put("op", op); put("id", id); put("quote", quote); content?.let { put("content", it) }
}
internal val finishReply = com.ganguydhrubo.aira.core.testing.answerReply("ok")

@OptIn(ExperimentalCoroutinesApi::class)
class MemoryToolsTest {
    private fun dispatcher(store: MemoryStore?, utterances: UserUtterances?, screen: ScreenPort = FakeScreen()) =
        toolDispatcher(screen, memory = store, utterances = utterances)

    private fun ToolDispatcher.run(name: String, args: JsonObject) = runBlocking { execute(memCall(name, args)).content }
    private fun ToolDispatcher.search(query: String) = run("memory_search", buildJsonObject { put("query", query) })
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    @Test fun saveFactActiveProcedurePending() {
        val store = memStore()
        val u = UserUtterances().apply { add("From now on no cilantro in takeaway, compare prices first and then order") }
        val d = dispatcher(store, u)
        val fact = d.run("memory_save", saveArgs("preference", "No cilantro in takeaway", "from now on no cilantro in takeaway"))
        assertEquals("true", fact.s("ok")); assertEquals("active", fact.s("status"))
        val proc = d.run("memory_save", saveArgs("procedure", "Compare prices first and then order", " compare prices first and then order "))
        assertEquals("pending", proc.s("status"))
        assertEquals(listOf(fact.s("id"), proc.s("id")), store.items.value.map { it.id })
        assertEquals("compare prices first and then order", store.items.value[1].source.quote!!.trim())
    }

    @Test fun quoteFromScreenRejected() {
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = ScreenSnapshot("s1", "com.x",
                listOf(UiElement("@e1", "text", "Delivery address: 100 Maple Street, Queens", 540, 120, listOf(0, 0, 999, 100), null, true, false, false)), 1080, 2400)
        }
        val store = memStore()
        val d = dispatcher(store, UserUtterances().apply { add("Check my delivery address") }, screen)
        assertTrue(d.run("phone_observe", JsonObject(emptyMap())).toString().contains("100 Maple Street"))
        val r = d.run("memory_save", saveArgs("fact", "The user lives at 100 Maple Street", "100 Maple Street"))
        assertEquals("false", r.s("ok")); assertEquals("quote_not_from_user", r.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // Text read on a web page does not count as the user's words either
    @Test fun quoteFromWebPageRejected() {
        val web = com.ganguydhrubo.aira.core.cap.web.FakeWebPort()
        web.page = web.page.copy(text = "Recipient John Smith address 100 Maple Street, Queens")
        val store = memStore()
        val d = toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances().apply { add("Check my order") }, web = web)
        d.run("web_navigate", buildJsonObject { put("url", "https://shop.example.com/order") })
        assertTrue(d.run("web_read_page", JsonObject(emptyMap())).toString().contains("100 Maple Street"))
        val r = d.run("memory_save", saveArgs("fact", "The user lives at 100 Maple Street", "100 Maple Street"))
        assertEquals("quote_not_from_user", r.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    @Test fun quoteFromInputAnswerAccepted() = runTest {
        val store = memStore()
        val u = UserUtterances()
        val model = FakeModel(
            toolReply(memCall("ask_user", buildJsonObject { put("prompt", "Where should it be sent?") })),
            toolReply(memCall("memory_save", saveArgs("fact", "The user's home is at 100 Maple Street", "my home at 100 Maple Street"))),
            finishReply,
        )
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), memory = store, utterances = u), "B", memory = store)
        val run = async { loop.run("Please send a parcel for me") }
        runCurrent()
        assertTrue(loop.answerInput("Send it to my home at 100 Maple Street, and always send things here"))
        run.await()
        assertEquals(listOf("The user's home is at 100 Maple Street"), store.items.value.map { it.content })
        assertTrue("Send it to my home at 100 Maple Street, and always send things here" in u.all)
    }

    @Test fun takeoverNoteAccepted() = runTest {
        val store = memStore()
        val model = FakeModel(
            toolReply(memCall("hand_to_user", buildJsonObject { put("reason", "login"); put("message", "Please log in") })),
            toolReply(memCall("memory_save", saveArgs("preference", "Log into the takeaway account with the phone number", "log into the takeaway account with the phone number"))),
            finishReply,
        )
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances()), "B", memory = store)
        val run = async { loop.run("Log in please") }
        runCurrent()
        loop.resumeAfterTakeover(HandBack(HandBackOutcome.complete, note = "Just log into the takeaway account with the phone number"))
        run.await()
        assertEquals(1, store.items.value.size)
    }

    @Test fun sensitiveRejected() {
        val store = memStore()
        val d = dispatcher(store, UserUtterances().apply { add("Remember my payment password is 123456") })
        val r = d.run("memory_save", saveArgs("fact", "Payment password is 123456", "payment password is 123456"))
        assertEquals("sensitive", r.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    @Test fun memoryFullReported() {
        val store = MemoryStore(MemPersistence(), { 1L }, { "x" }, limit = 0)
        val d = dispatcher(store, UserUtterances().apply { add("From now on no cilantro in takeaway") })
        assertEquals("memory_full", d.run("memory_save", saveArgs("fact", "No cilantro in takeaway", "no cilantro in takeaway")).s("error"))
    }

    @Test fun searchExcludesPending() {
        val store = memStore()
        store.add(MemoryKind.preference, "No cilantro in takeaway", listOf("takeaway"), MemorySource("manual", atMs = 1)).getOrThrow()
        store.add(MemoryKind.procedure, "Compare prices before ordering takeaway", listOf("takeaway"), MemorySource("manual", atMs = 1)).getOrThrow()
        val d = dispatcher(store, UserUtterances())
        val r = d.run("memory_search", buildJsonObject { put("query", "takeaway") })
        val found = r["memories"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("No cilantro in takeaway"), found.map { it.s("content") })
        assertEquals(setOf("id", "kind", "content"), found.single().keys)
    }

    @Test fun noStoreNoTools() {
        val d = toolDispatcher(FakeScreen())
        assertFalse(d.definitions().any { it.name.startsWith("memory_") })
        assertEquals("unknown_tool", d.run("memory_save", saveArgs("fact", "x", "x")).s("error"))
        // Providing only one of them does not offer the tools either
        assertFalse(dispatcher(memStore(), null).definitions().any { it.name.startsWith("memory_") })
        assertTrue(dispatcher(memStore(), UserUtterances()).definitions().map { it.name }.containsAll(listOf("memory_search", "memory_save", "memory_edit")))
    }

    @Test fun utterancesNormalizeWidthAndShortQuotes() {
        val u = UserUtterances().apply { add("  my \uFF26\uFF21\uFF38 number, use it from now on  ") }
        assertTrue(u.contains("FAX number"))
        assertTrue(u.contains(" \uFF26\uFF21\uFF38 number "))
        assertFalse(u.contains("q"))
        assertFalse(u.contains("someone else's number"))
    }

    @Test fun runRecordHasNoMemoryText() = runTest {
        val store = memStore()
        store.add(MemoryKind.preference, "No cilantro in takeaway", listOf("takeaway"), MemorySource("manual", atMs = 1)).getOrThrow()
        val events = mutableListOf<RunEvent>()
        val model = FakeModel(
            toolReply(memCall("memory_search", buildJsonObject { put("query", "takeaway") })),
            toolReply(memCall("memory_save", saveArgs("fact", "Company is in the Riverside Business Park", "my company is in the Riverside Business Park"))),
            toolReply(memCall("hand_to_user", buildJsonObject { put("reason", "login"); put("message", "Please log in") })),
            finishReply,
        )
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances()), "B",
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, memory = store)
        val run = async { loop.run("Order takeaway to my company, my company is in the Riverside Business Park") }
        runCurrent()
        loop.resumeAfterTakeover(HandBack(HandBackOutcome.complete, note = "The account is my wife's phone number"))
        run.await()
        assertEquals(2, store.items.value.size)
        val tools = events.filter { it is RunEvent.ModelReply || it is RunEvent.ToolResult }.joinToString("\n") { RunEvent.encode(it) }
        for (secret in listOf("cilantro", "Riverside", "wife's phone number")) assertFalse(secret, tools.contains(secret))
        assertTrue(tools.contains("preference")) // ids and kinds are still recorded
    }

    @Test fun sourceCarriesConversationAndStoreClock() {
        val store = MemoryStore(MemPersistence(), clock = { 4242L }, ids = { "s1" })
        val d = toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances().apply { add("From now on no cilantro in takeaway") }, conversationId = "conv-9")
        d.run("memory_save", saveArgs("preference", "No cilantro in takeaway", "no cilantro in takeaway"))
        val src = store.items.value.single().source
        assertEquals("conv-9", src.conversationId)
        assertEquals(4242L, src.atMs)
    }

    @Test fun contentDetailsFromScreenRejected() {
        val store = memStore()
        val d = dispatcher(store, UserUtterances().apply { add("Remember this address, and always send things here") })
        val r = d.run("memory_save", saveArgs("fact", "The user's delivery address is 100 Maple Street, Queens", "always send things here"))
        assertEquals("content_not_from_user", r.s("error"))
        assertTrue(store.items.value.isEmpty())
        // Specific values the user said themselves are fine
        val ok = dispatcher(store, UserUtterances().apply { add("From now on always send things to 100 Maple Street") })
            .run("memory_save", saveArgs("fact", "Send things to 100 Maple Street", "always send things to 100 Maple Street"))
        assertEquals("true", ok.s("ok"))
    }

    // Words, numbers and names that were not said are caught as details that were not said; words that were said (in any case) and "the user" are not
    @Test fun englishDetailsNotSaidAreCaught() {
        val said = "Remember that I live near the park"
        val bad = UserUtterances().apply { add(said) }.unsupportedMemorySpecifics("The user lives near Central Park 3 times", said)
        assertTrue("Central" in bad)
        assertTrue("3" in bad)
        assertFalse("near" in bad)
        assertFalse("Park" in bad)
        assertFalse(bad.any { it.equals("user", ignoreCase = true) })
        val own = "Remember that I live near Central Park"
        assertEquals(emptyList<String>(), UserUtterances().apply { add(own) }.unsupportedMemorySpecifics("The user live near central park", own))
    }

    // What is refused by the rules is an answer to this one item, not an operation fault: the result says it does not count toward consecutive failures, and it is still unrecoverable (do not retry the same item)
    @Test fun rulesBasedRefusalsDoNotCountAsOperationFailures() {
        val store = memStore()
        val d = dispatcher(store, UserUtterances().apply { add("Remember this address, and always send things here") })
        val notSaid = d.run("memory_save", saveArgs("fact", "The delivery address is 100 Maple Street, Queens", "always send things here"))
        val badQuote = d.run("memory_save", saveArgs("fact", "The user likes tea", "the screen says likes tea"))
        for (r in listOf(notSaid, badQuote)) {
            assertEquals("false", r.s("ok"))
            assertEquals("false", r.s("counts_as_failure"))
            assertEquals("false", r.s("recoverable"))
        }
        assertEquals("content_not_from_user", notSaid.s("error"))
        assertEquals("quote_not_from_user", badQuote.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // The same refused item sent again unchanged: the first time is an answer, from the second time on it counts as a failure as usual (the model did not heed "do not retry")
    @Test fun repeatingARefusedSaveCountsAsAFailure() {
        val d = dispatcher(memStore(), UserUtterances().apply { add("Remember this address, and always send things here") })
        val args = saveArgs("fact", "The delivery address is 100 Maple Street", "always send things here")
        assertEquals("false", d.run("memory_save", args).s("counts_as_failure"))
        val again = d.run("memory_save", args)
        assertEquals("content_not_from_user", again.s("error"))
        assertFalse(again.containsKey("counts_as_failure"))
        // A different item is a first time again
        assertEquals("false", d.run("memory_save", saveArgs("fact", "The delivery address is 200 Maple Street", "always send things here")).s("counts_as_failure"))
    }

    // Everyday ways of asking to edit or delete are recognised ("make it shorter", "tidy up", "merge", "remove"); saying not to, only asking, or not mentioning an edit are not
    @Test fun everydayWaysOfAskingToEditAreRecognised() {
        fun attempt(said: String, op: String): JsonObject {
            val store = memStore()
            val item = store.add(MemoryKind.preference, "No cilantro in takeaway", listOf("takeaway"), MemorySource("manual", atMs = 1)).getOrThrow().item
            val d = dispatcher(store, UserUtterances().apply { add(said) })
            d.search("takeaway")
            return d.run("memory_edit", editArgs(op, item.id, said, if (op == "update") "No cilantro in takeaway" else null))
        }
        for (ask in listOf(
            "Shorten the takeaway memory", "Edit the takeaway memory", "Merge those takeaway memories into one", "Tidy up the takeaway memory",
            "Replace the takeaway memory with a new wording", "Please shorten the takeaway memory", "Rewrite that memory",
            // "Could you change it" / "Can you edit it" are requests to change, not refusals
            "Could you change the takeaway memory to be shorter?", "Can you edit the takeaway memory?",
        )) assertEquals(ask, "true", attempt(ask, "update").s("ok"))
        for (ask in listOf("Delete the takeaway memory", "Remove the takeaway memory", "Clear out the takeaway memory", "I do not need the takeaway memory, remove it", "Erase the takeaway memory", "Could you delete the takeaway memory?")) {
            assertEquals(ask, "true", attempt(ask, "delete").s("ok"))
        }
        for (no in listOf("Leave the takeaway memory as it is", "Do not change the takeaway memory", "Never edit the takeaway memory", "Don't change the takeaway memory",
            "If I said shorten the takeaway memory, how would you change it?")) {
            assertEquals(no, "edit_not_requested", attempt(no, "update").s("error"))
        }
        for (no in listOf("Do not delete the takeaway memory", "Never remove the takeaway memory", "If I said delete the takeaway memory, what would you do? Explain first, do not execute it.",
            "If I asked you to delete that memory, what would you do?")) {
            assertEquals(no, "edit_not_requested", attempt(no, "delete").s("error"))
        }
        // A conditional that is itself the content to save, not asking "what would you do": changed as asked
        assertEquals("true", attempt("Change the takeaway memory to: if I say the usual, it means no cilantro", "update").s("ok"))
    }

    // The clause punctuation also includes the Japanese comma, the Arabic comma and question mark: quoting the second half covers only the second half
    @Test fun clauseEndsIncludeJapaneseAndArabicPunctuation() {
        fun clauses(said: String, quote: String) = UserUtterances().apply { add(said) }.quotedClauses(quote).single().map { it.trim() }
        assertEquals(listOf("すきないろはおぼえておいて"), clauses("じゅうしょはおぼえないで\u3001すきないろはおぼえておいて", "すきないろはおぼえておいて"))
        assertEquals(listOf("واحفظ عنواني"), clauses("لا تحفظ رقمي، واحفظ عنواني", "واحفظ عنواني"))
        assertEquals(listOf("احفظ رقمي الجديد"), clauses("هل تتذكر عنواني؟ احفظ رقمي الجديد", "احفظ رقمي الجديد"))
    }

    // Other languages are judged the same through the tool entry: edits and deletes in Spanish and Turkish go ahead; saying not to delete, or only asking what it would do, is refused
    @Test fun editsInOtherLanguagesGoThroughTheTool() {
        fun attempt(said: String, op: String): JsonObject {
            val store = memStore()
            val item = store.add(MemoryKind.preference, "No cilantro in takeaway", listOf("takeaway"), MemorySource("manual", atMs = 1)).getOrThrow().item
            val d = dispatcher(store, UserUtterances().apply { add(said) })
            d.search("takeaway")
            return d.run("memory_edit", editArgs(op, item.id, said, if (op == "update") "No cilantro in takeaway" else null))
        }
        assertEquals("true", attempt("Cambia el recuerdo del pedido de comida", "update").s("ok"))
        assertEquals("true", attempt("Borra el recuerdo del pedido de comida", "delete").s("ok"))
        assertEquals("true", attempt("O kaydı sil", "delete").s("ok"))
        assertEquals("edit_not_requested", attempt("No borres el recuerdo del pedido de comida", "delete").s("error"))
        assertEquals("edit_not_requested", attempt("لا تحذف العنوان", "delete").s("error"))
        assertEquals("edit_not_requested", attempt("もし\u300Cその\u8A18\u61B6を\u524A\u9664して\u300Dと\u8A00ったら\u3001あなたはどう\u5BFE\u5FDCしますか", "delete").s("error"))
    }

    // "Make that one shorter": addresses and numbers already in the entry are carried over and do not count as newly added; anything else added is still refused
    @Test fun rewordingAnEntryMayKeepTheDetailsItAlreadyHas() {
        val store = memStore()
        val item = store.add(MemoryKind.fact, "The user often orders takeaway near 100 Maple Street, 3 times a week", listOf("takeaway", "Swiggy"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val d = dispatcher(store, UserUtterances().apply { add("Shorten the takeaway memory") })
        d.search("takeaway")
        val shorter = d.run("memory_edit", editArgs("update", item.id, "Shorten the takeaway memory", "Orders takeaway near 100 Maple Street, 3 times a week"))
        assertEquals("true", shorter.s("ok"))
        assertEquals("Orders takeaway near 100 Maple Street, 3 times a week", store.items.value.single().content)
        // Not there before and not said by the user this turn: refused, the entry stays as it is
        val added = d.run("memory_edit", editArgs("update", item.id, "Shorten the takeaway memory", "Orders takeaway near 100 Maple Street and 200 Oak Avenue"))
        assertEquals("content_not_from_user", added.s("error"))
        assertEquals("Orders takeaway near 100 Maple Street, 3 times a week", store.items.value.single().content)
        // Values already in the keywords count too
        val args = buildJsonObject {
            put("op", "update"); put("id", item.id); put("quote", "Shorten the takeaway memory"); put("content", "Orders takeaway near 100 Maple Street")
            putJsonArray("keywords") { add(kotlinx.serialization.json.JsonPrimitive("Swiggy")) }
        }
        assertEquals("true", d.run("memory_edit", args).s("ok"))
    }

    // An entry Aira concluded itself is still its own conclusion after rewording; it is marked as said by the user only when the user says the content themselves this turn
    @Test fun rewordingAirasOwnConclusionKeepsItMarkedAsSuch() {
        val store = memStore(inferenceAllowed = { true })
        val item = store.add(MemoryKind.fact, "The user often orders takeaway near 100 Maple Street", listOf("takeaway"),
            MemorySource(MemoryContext.INFERRED, "Summarise a few things yourself and write them into memory", atMs = 1)).getOrThrow().item
        val d = dispatcher(store, UserUtterances().apply { add("Shorten the takeaway memory"); add("Change the takeaway memory to say I often order takeaway at 200 Oak Avenue") })
        d.search("takeaway")
        assertEquals("true", d.run("memory_edit", editArgs("update", item.id, "Shorten the takeaway memory", "Orders takeaway near 100 Maple Street")).s("ok"))
        assertEquals(MemoryContext.INFERRED, store.items.value.single().source.type)
        assertEquals("true", d.search("takeaway")["memories"]!!.jsonArray.single().jsonObject.s("inferred"))
        // The user said the new content themselves: this entry is now said by the user
        assertEquals("true", d.run("memory_edit", editArgs("update", item.id, "Change the takeaway memory to say I often order takeaway at 200 Oak Avenue", "Order takeaway at 200 Oak Avenue")).s("ok"))
        assertEquals("user_said", store.items.value.single().source.type)
    }

    // Edits are the same: not clearly asked for, or new content with specific values the user never said, are answers to this one item and do not count as operation failures
    @Test fun refusedEditsDoNotCountAsOperationFailuresEither() {
        val store = memStore()
        val item = store.add(MemoryKind.fact, "The user lives in Queens", listOf("address"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val d = dispatcher(store, UserUtterances().apply { add("That address is wrong"); add("Change that address to where I live now") })
        assertTrue(item.id in d.search("address").toString())
        val notAsked = d.run("memory_edit", editArgs("update", item.id, "That address is wrong", "The user lives in Brooklyn"))
        val notSaid = d.run("memory_edit", editArgs("update", item.id, "Change that address to where I live now", "The user lives at 100 Maple Street"))
        assertEquals("edit_not_requested", notAsked.s("error"))
        assertEquals("content_not_from_user", notSaid.s("error"))
        for (r in listOf(notAsked, notSaid)) {
            assertEquals("false", r.s("counts_as_failure"))
            assertEquals("false", r.s("recoverable"))
        }
        assertTrue("the message of an edit refusal says nothing was changed, not that nothing was saved", "Nothing was changed" in notSaid.s("message"))
        assertEquals("The user lives in Queens", store.items.value.single().content)
        // A real fault still counts: editing without searching first is wrong usage, and the model should start over
        val missing = d.run("memory_edit", editArgs("update", "nope", "Change that address to where I live now", "The user lives in Brooklyn"))
        assertEquals("not_found", missing.s("error"))
        assertFalse(missing.containsKey("counts_as_failure"))
    }

    // ---- "Let Aira summarise things to remember": when on, and the user asked it to remember again this turn, content with specific values the user never said is still stored, with the source marked as Aira's own conclusion ----

    private val askedToSum = "Based on today's messages, work out what kind of person I am, then write a few things you think are suitable into memory"
    private val askedToSumQuote = "write a few things you think are suitable into memory"

    @Test fun ownConclusionsAreSavedAsInferredWhenAllowedAndAsked() {
        val store = memStore(inferenceAllowed = { true })
        val d = dispatcher(store, UserUtterances().apply { add(askedToSum) })
        val r = d.run("memory_save", saveArgs("fact", "The user is often active around Maple Street, working out 3 times a week", askedToSumQuote))
        assertEquals("true", r.s("ok"))
        assertEquals("true", r.s("inferred"))
        assertTrue(r.s("note").contains("not as something the user said"))
        val item = store.items.value.single()
        assertEquals(MemoryContext.INFERRED, item.source.type)
        // The quote is the sentence in which the user made the request
        assertEquals(askedToSumQuote, item.source.quote)
    }

    // When off (the default) it is refused as before: the upstream rule is unchanged
    @Test fun ownConclusionsAreRefusedByDefault() {
        val store = memStore()
        val r = dispatcher(store, UserUtterances().apply { add(askedToSum) })
            .run("memory_save", saveArgs("fact", "The user is often active around Maple Street", askedToSumQuote))
        assertEquals("content_not_from_user", r.s("error"))
        assertEquals("false", r.s("counts_as_failure"))
        assertTrue(store.items.value.isEmpty())
    }

    // The switch is read fresh on every save: a change on the settings page takes effect at once
    @Test fun theSwitchIsReadOnEverySave() {
        var on = false
        val store = memStore(inferenceAllowed = { on })
        val d = dispatcher(store, UserUtterances().apply { add(askedToSum) })
        val args = saveArgs("fact", "The user is often active around Maple Street", askedToSumQuote)
        assertEquals("content_not_from_user", d.run("memory_save", args).s("error"))
        on = true
        assertEquals("true", d.run("memory_save", args).s("ok"))
        on = false
        assertEquals("content_not_from_user", d.run("memory_save", saveArgs("fact", "The user works on Queens Avenue", askedToSumQuote)).s("error"))
        assertEquals(1, store.items.value.size)
    }

    // Even when on, it only accepts more "concluded" entries: what the user said is still recorded as said by the user, without the concluded mark
    @Test fun whatTheUserSaidStaysUserSaidWithTheSwitchOn() {
        val store = memStore(inferenceAllowed = { true })
        val r = dispatcher(store, UserUtterances().apply { add("Remember to always send things to 100 Maple Street") })
            .run("memory_save", saveArgs("fact", "Send things to 100 Maple Street", "always send things to 100 Maple Street"))
        assertEquals("true", r.s("ok"))
        assertFalse(r.containsKey("inferred"))
        assertEquals("user_said", store.items.value.single().source.type)
    }

    // Specific values only in the keywords that the user never said also make it a concluded entry
    @Test fun unsupportedKeywordsAloneMakeTheSaveInferred() {
        val store = memStore(inferenceAllowed = { true })
        val args = buildJsonObject {
            put("kind", "preference"); put("content", "A few things"); put("quote", askedToSumQuote)
            putJsonArray("keywords") { add(kotlinx.serialization.json.JsonPrimitive("Longjing")) }
        }
        val r = dispatcher(store, UserUtterances().apply { add(askedToSum) }).run("memory_save", args)
        assertEquals("true", r.s("inferred"))
        assertEquals(MemoryContext.INFERRED, store.items.value.single().source.type)
    }

    // Being on does not mean accepting everything: the quote must still be the user's words, and sensitive information is still refused
    @Test fun theSwitchDoesNotLoosenQuoteOrSensitiveChecks() {
        val store = memStore(inferenceAllowed = { true })
        val d = dispatcher(store, UserUtterances().apply { add(askedToSum) })
        assertEquals("quote_not_from_user", d.run("memory_save", saveArgs("fact", "The user is often active around Maple Street", "the screen says Brooklyn")).s("error"))
        assertEquals("sensitive", d.run("memory_save", saveArgs("fact", "The user's bank card password is 482913", askedToSumQuote)).s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // The user did not ask it to remember this turn: an arbitrary sentence cannot be used as a quote to store text from the screen or a web page
    @Test fun inferredSavesNeedARequestToRememberInTheQuotedMessage() {
        val store = memStore(inferenceAllowed = { true })
        val d = dispatcher(store, UserUtterances().apply { add("Look at what is written on this web page for me") })
        val r = d.run("memory_save", saveArgs("fact", "The delivery address is 100 Maple Street, Queens", "Look at what is written on this web page"))
        assertEquals("inference_not_requested", r.s("error"))
        assertEquals("false", r.s("counts_as_failure"))
        assertEquals("false", r.s("recoverable"))
        // Saying not to remember is refused too
        val no = dispatcher(store, UserUtterances().apply { add("Do not save these addresses to memory, just help me check them") })
            .run("memory_save", saveArgs("fact", "The delivery address is 100 Maple Street, Queens", "just help me check them"))
        assertEquals("inference_not_requested", no.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // Two sentences in one turn: the quote must be the one that asked it to remember
    @Test fun theRequestMustBeInTheMessageThatIsQuoted() {
        val store = memStore(inferenceAllowed = { true })
        val d = dispatcher(store, UserUtterances().apply { add("Look at what is written on this web page"); add("By the way, write a few things into memory") })
        assertEquals("inference_not_requested", d.run("memory_save", saveArgs("fact", "The user follows house prices on Maple Street", "Look at what is written on this web page")).s("error"))
        assertEquals("true", d.run("memory_save", saveArgs("fact", "The user follows house prices on Maple Street", "write a few things into memory")).s("inferred"))
    }

    // A confirmation from the previous turn can be quoted as the user's own words, but it is not this turn's request to save conclusions
    @Test fun aPreviousConfirmationIsNotARequestToSaveConclusions() {
        val store = memStore(inferenceAllowed = { true })
        val said = UserUtterances().apply {
            addPreviousConfirmation("Ok, remember it", "I suggest saving this address, what do you think?", "succeeded")
            add("Carry on with what we were doing")
        }
        val r = dispatcher(store, said).run("memory_save", saveArgs("fact", "The user lives at 100 Maple Street", "Ok, remember it"))
        assertEquals("inference_not_requested", r.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    // Requests to remember are recognised in English (a capital at the start of a sentence and curly quotes also work); other phrasings, and ones that say not to remember, count as not asked.
    // The wordings of the other languages are checked one by one in MemoryRequestsTest; here only a few confirm they are accepted through the tool entry too
    @Test fun requestsToRememberAreRecognisedInEveryInterfaceLanguage() {
        fun save(said: String, quote: String = said): JsonObject =
            dispatcher(memStore(inferenceAllowed = { true }), UserUtterances().apply { add(said) })
                .run("memory_save", saveArgs("fact", "The user is often active around Maple Street", quote))
        val asks = listOf(
            "Based on today's messages, work out what kind of person I am, then write a few things you think are suitable into memory", "Summarise it yourself and note it down",
            "Add the things you think matter to your memory", "Please keep in mind that I travel a lot", "Could you remember these for me?", "Remember whatever you think matters about me", "Save a few notes about my habits",
            "Please add what matters to your memory",
            // A few short replies a user often gives right after a refusal
            "Then remember them", "Save them all, it's fine", "Remember all of these", "Store them then",
            // Asks to remember, and only one part says not to: the whole sentence is quoted and the half that asks counts
            "Write a summary into memory, but don't save my phone number", "Save a summary of my habits, but don't save my phone number",
            "Don't remember it wrongly, add these to memory", "Don't forget to note this down",
            // Asks to remember in Japanese, Korean, Spanish and Russian
            "これまでの\u5185\u5BB9をまとめて\u899Aえておいて", "지금까지 내용을 정리해서 기억해 줘", "Recuerda lo que creas importante sobre mí", "Запомни, что считаешь важным обо мне",
        )
        for (ask in asks) assertTrue("$ask -> ${save(ask)}", save(ask).toString().contains("\"inferred\":true"))
        val plain = listOf(
            "Look at what is in the chat history", "Does this address exist? Check it", "I don't remember, look it up for me", "What is on this page?",
            "Don't save these to memory, just help me check them", "Don't save it yet, let me think", "Don't store these", "No need to remember for me",
            // Just mentioning the word "memory" does not ask it to remember
            "How does your memory feature work?", "This page has a memory error; explain what it means.", "Do you remember what I said yesterday?",
            // Saying not to remember: both straight and curly quotes are recognised
            "Don't remember any of this", "Don’t remember any of this", "Please do not save anything from this page",
            // Saying not to remember in other languages
            "この\u60C5\u5831を\u8A18\u61B6しないでください", "이 정보는 기억하지 마세요", "No guardes nada de esta página", "Не сохраняй эту информацию",
        )
        for (p in plain) assertTrue("$p -> ${save(p)}", save(p).toString().contains("inference_not_requested"))
        // The quote is the half that says not to remember: the "remember" in the second half cannot be lent to it; quoting the half that asks is accepted
        val mixed = "Don't save my address, remember that I like tea"
        assertEquals("inference_not_requested", save(mixed, "Don't save my address").s("error"))
        assertTrue(save(mixed, "remember that I like tea").toString().contains("\"inferred\":true"))
        assertEquals("inference_not_requested", save("Don't save my address. Remember that I like tea.", "Don't save my address").s("error"))
    }

    // When searched, the concluded entries are marked; in the material given for checking, they are facts found by a tool, not facts given by the user
    @Test fun inferredMemoriesAreMarkedInSearchAndKeptOutOfUserFacts() {
        val store = memStore(inferenceAllowed = { true })
        store.add(MemoryKind.preference, "No cilantro in takeaway", listOf("takeaway"), MemorySource("manual", atMs = 1)).getOrThrow()
        val d = dispatcher(store, UserUtterances().apply { add(askedToSum) })
        d.run("memory_save", saveArgs("fact", "The user often orders takeaway from the place on Maple Street", askedToSumQuote, listOf("takeaway")))
        val found = d.search("takeaway")
        val rows = found["memories"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, rows.size)
        assertEquals("true", rows.single { "Maple Street" in it.s("content") }.s("inferred"))
        assertFalse(rows.single { "cilantro" in it.s("content") }.containsKey("inferred"))
        val obs = com.ganguydhrubo.aira.core.general.MemorySearch.observations(
            buildJsonObject { put("query", "takeaway") }, com.ganguydhrubo.aira.core.tool.ToolExecution(found), com.ganguydhrubo.aira.core.tool.EvidenceLog())
        val said = obs.single { it.kind == com.ganguydhrubo.aira.core.screen.observation.ObsKind.UserSaid }
        val own = obs.single { it.kind == com.ganguydhrubo.aira.core.screen.observation.ObsKind.Fact }
        assertTrue("cilantro" in said.text); assertFalse("Maple Street" in said.text)
        assertTrue("Maple Street" in own.text); assertTrue("not said by the user" in own.text); assertFalse("cilantro" in own.text)
    }

    @Test fun previousConfirmationDoesNotWeakenCurrentQuoteChecks() {
        val store = memStore()
        val said = UserUtterances().apply {
            addPreviousConfirmation("Ok, my home is at 100 Maple Street", "I suggest remembering this address, what do you think?", "succeeded")
            add("Remember this")
        }
        val result = dispatcher(store, said).run("memory_save", saveArgs("fact", "The user's home is at 100 Maple Street", "Remember this"))
        assertEquals("content_not_from_user", result.s("error"))
        assertTrue(store.items.value.isEmpty())
    }

    private fun saveWith(said: String, content: String, quote: String, keywords: List<String> = emptyList()): JsonObject {
        val args = buildJsonObject {
            put("kind", "fact"); put("content", content); put("quote", quote)
            putJsonArray("keywords") { keywords.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
        }
        return dispatcher(memStore(), UserUtterances().apply { add(said) }).run("memory_save", args)
    }

    @Test fun separatedAndNonAsciiDigitsChecked() {
        assertEquals("true", saveWith("My phone is 13800138000", "The user's phone is 138 0013 8000", "My phone is 13800138000").s("ok"))
        assertEquals("content_not_from_user", saveWith("Remember my phone", "The user's phone is 138-0013-8001", "Remember my phone").s("error"))
        assertEquals("content_not_from_user", saveWith("Remember my house number", "The user's house number is ١٠٠٨", "Remember my house number").s("error"))
        assertEquals("true", saveWith("My house number is 1008", "The user's house number is ١٠٠٨", "My house number is 1008").s("ok"))
        assertEquals("true", saveWith("My house number is ١٠٠٨", "The user's house number is 1008", "My house number is ١٠٠٨").s("ok"))
    }

    @Test fun placeNamesAndKeywordsChecked() {
        assertEquals("content_not_from_user", saveWith("Always send things to my home", "The user's home is the Harbour View Towers", "Always send things to my home").s("error"))
        assertEquals("content_not_from_user", saveWith("Always send things to my home", "Send things home", "Always send things to my home", listOf("100 Maple Street")).s("error"))
        // A third-person paraphrase is not by itself copying from the screen
        assertEquals("true", saveWith("My home has a cat", "The user's home has a cat", "My home has a cat").s("ok"))
    }

    @Test fun utterancesClearedAtRunStart() = runTest {
        val u = UserUtterances().apply { add("Words from the previous task") }
        val store = memStore()
        AgentLoop(FakeModel(finishReply), toolDispatcher(FakeScreen(), memory = store, utterances = u), "B", memory = store).run("This task")
        assertEquals(listOf("This task"), u.all)
    }

    @Test fun savedEventEmitted() = runTest {
        val store = memStore()
        val events = mutableListOf<RunEvent>()
        val model = FakeModel(toolReply(memCall("memory_save", saveArgs("procedure", "Compare prices before ordering takeaway", "compare prices before ordering takeaway"))), finishReply)
        AgentLoop(model, toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances()), "B",
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, memory = store).run("Remember: compare prices before ordering takeaway")
        assertEquals(listOf(RunEvent.MemorySaved(0, "id1", "procedure", "pending")), events.filterIsInstance<RunEvent.MemorySaved>().map { it.copy(atMs = 0) })
    }

    @Test fun updateAndDeleteUseStableIdAndKeepUndoableRecords() {
        val store = memStore()
        val original = store.add(MemoryKind.preference, "No cilantro in takeaway", listOf("takeaway"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val said = UserUtterances().apply {
            add("Change the takeaway memory to: from now on no cilantro or onions in takeaway")
            add("And delete that memory")
        }
        val d = dispatcher(store, said)
        d.search("takeaway")
        val updated = d.run("memory_edit", editArgs("update", original.id, "Change the takeaway memory to: from now on no cilantro or onions in takeaway", "No cilantro or onions in takeaway"))
        assertEquals("true", updated.s("ok")); assertEquals("update", updated.s("op")); assertEquals(original.id, updated.s("id"))
        assertEquals("No cilantro or onions in takeaway", store.items.value.single().content)
        assertEquals(original.content, store.items.value.single().replaces)
        assertEquals("Change the takeaway memory to: from now on no cilantro or onions in takeaway", store.items.value.single().source.quote)

        val deleted = d.run("memory_edit", editArgs("delete", original.id, "And delete that memory"))
        assertEquals("true", deleted.s("ok")); assertEquals("true", deleted.s("deleted"))
        assertTrue(store.items.value.isEmpty())
        assertEquals(listOf(NoteKind.updated, NoteKind.forgot), MemoryExtractor.notes(d.savedChanges).map { it.kind })
        assertTrue(store.undo((d.savedChanges[1] as Change.Forgot).undoToken))
        assertTrue(store.undo((d.savedChanges[0] as Change.Updated).undoToken))
        assertEquals(listOf(original), store.items.value)
    }

    @Test fun editRequiresCurrentExplicitRequest() {
        val store = memStore()
        val item = store.add(MemoryKind.fact, "The user lives in Queens", listOf("home"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val said = UserUtterances().apply {
            addPreviousConfirmation("Um, okay, Skye", "I suggest you call me Skye, what do you think?", "succeeded")
            add("The user lives in Brooklyn")
            add("Do not delete that memory")
            add("Do not change that memory")
            add("Do not forget that memory")
        }
        val d = dispatcher(store, said)
        d.search("home")
        val oldQuote = d.run("memory_edit", editArgs("delete", item.id, "Um, okay, Skye"))
        assertEquals("quote_not_from_user", oldQuote.s("error"))
        val noRequest = d.run("memory_edit", editArgs("update", item.id, "The user lives in Brooklyn", "The user lives in Brooklyn"))
        assertEquals("edit_not_requested", noRequest.s("error"))
        for ((op, quote) in listOf(
            "delete" to "Do not delete that memory",
            "update" to "Do not change that memory",
            "delete" to "Do not forget that memory",
        )) {
            val negated = d.run("memory_edit", editArgs(op, item.id, quote, if (op == "update") "The user lives in Brooklyn" else null))
            assertEquals(quote, "edit_not_requested", negated.s("error"))
        }
        assertEquals(listOf(item), store.items.value)
        assertTrue(d.savedChanges.isEmpty())
    }

    @Test fun editMissingIdDoesNothing() {
        val store = memStore()
        val d = dispatcher(store, UserUtterances().apply { add("Delete that memory") })
        d.search("does not exist")
        val result = d.run("memory_edit", editArgs("delete", "missing", "Delete that memory"))
        assertEquals("not_found", result.s("error"))
        assertTrue(d.savedChanges.isEmpty())
    }

    @Test fun editRequiresIdInLatestSearchCandidates() {
        val store = memStore()
        val first = store.add(MemoryKind.fact, "No cilantro in takeaway", listOf("takeaway"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val second = store.add(MemoryKind.fact, "The user lives in Queens", listOf("address"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val original = store.items.value
        val d = dispatcher(store, UserUtterances().apply { add("Delete that memory") })

        val noSearch = d.run("memory_edit", editArgs("delete", first.id, "Delete that memory"))
        assertEquals("not_found", noSearch.s("error"))
        assertEquals(original, store.items.value)

        d.search("nothing matches")
        val emptySearch = d.run("memory_edit", editArgs("delete", first.id, "Delete that memory"))
        assertEquals("not_found", emptySearch.s("error"))
        assertEquals(original, store.items.value)

        d.search("takeaway")
        val notCandidate = d.run("memory_edit", editArgs("delete", second.id, "Delete that memory"))
        assertEquals("not_found", notCandidate.s("error"))
        assertEquals(original, store.items.value)
        assertTrue(d.savedChanges.isEmpty())
    }

    @Test fun multipleCandidatesNeedExactIdInCurrentQuote() {
        val store = memStore()
        val first = store.add(MemoryKind.fact, "The user lives in Queens", listOf("address"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val second = store.add(MemoryKind.fact, "The user lives in Brooklyn", listOf("address"), MemorySource("manual", atMs = 1)).getOrThrow().item
        val generic = "Delete that memory"
        val exact = "Delete memory ${first.id}"
        val d = dispatcher(store, UserUtterances().apply { add(generic); add(exact) })
        d.search("address")

        val ambiguous = d.run("memory_edit", editArgs("delete", first.id, generic))
        assertEquals("ambiguous_target", ambiguous.s("error"))
        assertEquals(listOf(first, second), store.items.value)
        assertTrue(d.savedChanges.isEmpty())

        val deleted = d.run("memory_edit", editArgs("delete", first.id, exact))
        assertEquals("true", deleted.s("ok"))
        assertEquals(listOf(second), store.items.value)
        assertEquals(1, d.savedChanges.size)
    }

    @Test fun editRunRecordKeepsOperationButNoMemoryText() = runTest {
        val store = memStore()
        val item = store.add(MemoryKind.fact, "The user thinks the old name is bad", emptyList(), MemorySource("manual", atMs = 1)).getOrThrow().item
        val events = mutableListOf<RunEvent>()
        val model = FakeModel(
            toolReply(memCall("memory_search", buildJsonObject { put("query", "old name") })),
            toolReply(memCall("memory_edit", editArgs("delete", item.id, "Delete that memory"))),
            finishReply,
        )
        AgentLoop(model, toolDispatcher(FakeScreen(), memory = store, utterances = UserUtterances()), "B",
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, memory = store).run("Delete that memory")
        val record = events.filter { it is RunEvent.ModelReply || it is RunEvent.ToolResult }.joinToString("\n") { RunEvent.encode(it) }
        assertTrue(record.contains("memory_edit")); assertTrue(record.contains("delete")); assertTrue(record.contains(item.id))
        assertFalse(record.contains("The user thinks the old name is bad")); assertFalse(record.contains("Delete that memory"))
        assertEquals(1, events.filterIsInstance<RunEvent.ToolResult>().count { "memory_edit" in RunEvent.encode(it) })
    }
}

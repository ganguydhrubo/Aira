package com.ganguydhrubo.aira.core.learn.memory

import com.ganguydhrubo.aira.core.agent.FakeModel
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryExtractorTest {
    private val source = { q: String -> MemorySource("user_said", q, "conv", 1L) }
    private fun reply(json: String) = ModelReply(listOf(Part.Text(json)), StopReason.EndTurn, null)

    private fun run(json: Any, utterances: List<String>, store: MemoryStore = memStore(), model: FakeModel = FakeModel(if (json is String) reply(json) else json)): Pair<List<Change>, MemoryStore> {
        val related = MemoryExtractor.related(utterances, store.items.value)
        return runBlocking { MemoryExtractor(model).extract(utterances, related, store, source) } to store
    }

    private fun storeWith(vararg contents: Pair<MemoryKind, String>) = memStore().apply {
        contents.forEach { (k, c) -> add(k, c, listOf("takeaway"), MemorySource("manual", atMs = 0)).getOrThrow() }
    }

    @Test fun addsFactFromUserWords() {
        val (changes, store) = run("""{"ops":[{"op":"add","kind":"preference","content":"No cilantro in takeaway orders","keywords":["takeaway"],"quote":"from now on no cilantro in takeaway orders"}]}""",
            listOf("Order me some takeaway, and from now on no cilantro in takeaway orders"))
        val added = changes.single() as Change.Added
        assertEquals("No cilantro in takeaway orders", added.item.content)
        assertEquals("conv", added.item.source.conversationId)
        val note = MemoryExtractor.notes(changes).single()
        assertEquals(MemoryNote(NoteKind.added, added.item.id, added.undoToken, null), note)
        assertEquals("Remembered: No cilantro in takeaway orders", note.text(store.items.value.single()))
        assertEquals("Remembered: A deleted memory", note.text(null))
        assertEquals(1, store.items.value.size)
    }

    @Test fun quoteNotInUtterancesDropped() {
        val (changes, store) = run("""{"ops":[{"op":"add","kind":"fact","content":"The user's address is 100 Maple Street","quote":"100 Maple Street"}]}""", listOf("Check my parcel"))
        assertTrue(changes.isEmpty()); assertTrue(store.items.value.isEmpty())
    }

    @Test fun updateTargetsExistingAndKeepsBefore() {
        val store = storeWith(MemoryKind.preference to "No cilantro in takeaway orders")
        val (changes, _) = run("""{"ops":[{"op":"update","target":"#1","kind":"preference","content":"No cilantro or onions in takeaway orders","quote":"from now on no cilantro or onions in takeaway orders"}]}""",
            listOf("Order takeaway, and from now on no cilantro or onions in takeaway orders"), store)
        val u = changes.single() as Change.Updated
        assertEquals("No cilantro in takeaway orders", u.before.content)
        assertEquals("No cilantro or onions in takeaway orders", store.items.value.single().content)
        assertEquals("Updated: No cilantro or onions in takeaway orders (was: No cilantro in takeaway orders)", MemoryExtractor.notes(changes).single().text(store.items.value.single()))
    }

    @Test fun unknownTargetDropped() {
        val store = storeWith(MemoryKind.preference to "No cilantro in takeaway orders")
        val (changes, _) = run("""{"ops":[{"op":"update","target":"#7","content":"Spicy takeaway","quote":"from now on spicy takeaway"},{"op":"forget","target":"m1","quote":"forget about takeaway"}]}""",
            listOf("Order takeaway, from now on spicy takeaway, forget about takeaway"), store)
        assertTrue(changes.isEmpty())
        assertEquals("No cilantro in takeaway orders", store.items.value.single().content)
    }

    @Test fun forgetRemovesTargetAndIsUndoable() {
        val store = storeWith(MemoryKind.fact to "Takeaway goes to the office")
        val (changes, _) = run("""{"ops":[{"op":"forget","target":"#1","quote":"forget about my takeaway going to the office"}]}""", listOf("Order takeaway to my home, and forget about my takeaway going to the office"), store)
        val f = changes.single() as Change.Forgot
        assertTrue(store.items.value.isEmpty())
        assertEquals("Forgot a memory", MemoryExtractor.notes(changes).single().text(null))
        assertTrue(store.undo(f.undoToken))
        assertEquals(1, store.items.value.size)
    }

    @Test fun forgetWithoutForgetWordsIgnored() {
        val store = storeWith(MemoryKind.fact to "Takeaway goes to the office")
        val (changes, _) = run("""{"ops":[{"op":"forget","target":"#1","quote":"takeaway to my home"}]}""", listOf("Order takeaway to my home"), store)
        assertTrue(changes.isEmpty()); assertEquals(1, store.items.value.size)
    }

    @Test fun oneOffParameterNotSaved() {
        val store = storeWith(MemoryKind.preference to "No cilantro in takeaway orders")
        val (changes, _) = run("""{"ops":[{"op":"update","target":"#1","content":"Extra cilantro in takeaway","quote":"this time extra cilantro"}]}""", listOf("Order takeaway, this time extra cilantro"), store)
        assertTrue(changes.isEmpty())
        assertEquals("No cilantro in takeaway orders", store.items.value.single().content)
    }

    @Test fun procedureGoesPending() {
        val (changes, store) = run("""{"ops":[{"op":"add","kind":"procedure","content":"Compare prices before ordering takeaway","quote":"From now on always compare prices before ordering takeaway"}]}""", listOf("From now on always compare prices before ordering takeaway"))
        val a = changes.single() as Change.Added
        assertEquals(MemoryStatus.pending, store.items.value.single().status)
        assertEquals(MemoryNote(NoteKind.pending, a.item.id, a.undoToken, a.item.id), MemoryExtractor.notes(changes).single())
        assertEquals("Should I do this from now on? Compare prices before ordering takeaway", MemoryExtractor.notes(changes).single().text(store.items.value.single()))
    }

    @Test fun atMostFiveOps() {
        val ops = listOf("red", "orange", "yellow", "green", "cyan", "blue", "purple").joinToString(",") { """{"op":"add","kind":"preference","content":"Colour $it","quote":"Colour preferences"}""" }
        val (changes, _) = run("""{"ops":[$ops]}""", listOf("Colour preferences: red, orange, yellow, green, cyan, blue and purple"))
        assertEquals(5, changes.size)
    }

    @Test fun garbageJsonGivesNoChanges() {
        assertTrue(run("I think there is nothing to remember", listOf("from now on no cilantro in takeaway")).first.isEmpty())
        assertTrue(run("""{"ops":"nope"}""", listOf("from now on no cilantro in takeaway")).first.isEmpty())
    }

    @Test fun modelErrorGivesNoChanges() {
        assertTrue(run(ModelError.Auth(), listOf("from now on no cilantro in takeaway")).first.isEmpty())
    }

    @Test fun noUtterancesNoCall() {
        val model = FakeModel()
        assertTrue(runBlocking { MemoryExtractor(model).extract(emptyList(), emptyList(), memStore(), source) }.isEmpty())
        assertTrue(model.requests.isEmpty())
    }

    @Test fun promptContainsOnlyUserWords() {
        val store = storeWith(MemoryKind.preference to "No cilantro in takeaway orders")
        val model = FakeModel(reply("""{"ops":[]}"""))
        run("", listOf("Order me some takeaway", "Make it spicy"), store, model)
        val texts = model.requests.single().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertEquals("What the user said this time:\n1. Order me some takeaway\n2. Make it spicy\n\nRelated existing memories:\n#1 [preference] No cilantro in takeaway orders", texts)
        assertTrue(model.offeredTools.single().isEmpty())
        assertFalse(texts.contains("phone_observe"))
    }
}

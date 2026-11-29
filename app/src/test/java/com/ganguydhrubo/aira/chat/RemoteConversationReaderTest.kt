package com.ganguydhrubo.aira.chat

import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.remote.RemoteCompanion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RemoteConversationReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var store: ConversationStore
    private lateinit var reader: RemoteConversationReader

    @org.junit.Before
    fun setUp() {
        store = ConversationStore(tmp.newFolder("c"))
        reader = RemoteConversationReader(store) { emptyList() }
    }

    @Test fun listsConversationsNewestFirstWithCounts() {
        val a = store.newConversation()
        val b = store.newConversation()
        store.append(a, Turn("First A", "Answer A", "succeeded"))
        Thread.sleep(5)
        store.append(b, Turn("First B", "Answer B", "failed", note = "Reason"))
        store.append(b, Turn("Second B", "Answer B2", "succeeded"))
        store.setPinned(a, true, at = 123)

        val list = reader.conversations(10)
        assertEquals(listOf(b, a), list.map { it.id })
        assertEquals("First B", list[0].title)
        assertEquals(2, list[0].turnCount)
        assertEquals(123L, list[1].pinnedAtMs)
        assertEquals(1, list[1].turnCount)
        assertEquals(1, reader.conversations(1).size)
    }

    @Test fun pagesTurnsAndKeepsEmptyConversationDistinctFromMissing() {
        val id = store.newConversation()
        repeat(5) { i -> store.append(id, Turn("Question $i", "Answer $i", "succeeded")) }
        val page = reader.conversation(id, from = 2, limit = 2)!!
        assertEquals(5, page.total)
        assertEquals(2, page.from)
        assertEquals(listOf(2, 3), page.turns.map { it.index })
        assertEquals("Question 2", page.turns[0].userText)
        assertNull(reader.conversation("missing-id", 0, 10))
    }

    @Test fun tailReadsTheNewestTurns() {
        val id = store.newConversation()
        repeat(5) { i -> store.append(id, Turn("Question $i", "Answer $i", "succeeded")) }
        val page = reader.conversation(id, RemoteCompanion.TAIL, 2)!!
        assertEquals(3, page.from)
        assertEquals(listOf(3, 4), page.turns.map { it.index })
    }

    @Test fun clipsLongFieldsAndMarksTheTurn() {
        val id = store.newConversation()
        store.append(id, Turn("Q".repeat(RemoteCompanion.MAX_USER_TEXT + 10), "A".repeat(RemoteCompanion.MAX_OUTCOME + 10), "succeeded", note = "N"))
        val turn = reader.conversation(id, 0, 10)!!.turns.single()
        assertTrue(turn.truncated)
        assertTrue(turn.userText.endsWith("…"))
        assertTrue(turn.outcome.endsWith("…"))
        assertEquals("N", turn.note)
    }

    @Test fun runningIsEmptyWithoutTasks() {
        assertTrue(reader.running().isEmpty())
    }
}

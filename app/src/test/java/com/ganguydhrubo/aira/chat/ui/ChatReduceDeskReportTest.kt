package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.core.agent.DeskTurn
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.frontdesk.DeskNotifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A turn the foreground wrote into the conversation, read back: the foreground question and answer carry the tasks it dispatched, and a report is an ordinary reply, not a failure. */
class ChatReduceDeskReportTest {
    @Test fun deskReportRowRendersAsAReply() {
        val exchange = ChatReduce.fromTurn(Turn(userText = "", outcome = "Book tickets: done: 8 am tomorrow", status = DeskNotifier.STATUS))
        val status = exchange.status
        assertTrue("desk_report must not be shown as a failure: $status", status is ExchangeStatus.Done)
        assertEquals("Book tickets: done: 8 am tomorrow", (status as ExchangeStatus.Done).answer)
        assertEquals("", exchange.goal)
        // Drawn as one foreground reply
        assertEquals("Book tickets: done: 8 am tomorrow", exchange.deskReply)
    }

    @Test fun deskTurnRestoresBubbleReplyAndCards() {
        val ex = ChatReduce.fromTurn(Turn("Book Japanese food, and check the exchange rate", "OK, both are handed over to the back.", DeskTurn.STATUS, runId = "desk:1",
            deskTasks = listOf("c1", "c2")))
        assertEquals("Book Japanese food, and check the exchange rate", ex.goal)
        assertEquals("OK, both are handed over to the back.", ex.deskReply)
        assertEquals(listOf("c1", "c2"), ex.deskTasks)
        assertTrue(ex.status is ExchangeStatus.Done)
        assertEquals("desk:1", ex.runId)
        assertEquals(null, ex.recordedRun)
    }

    @Test fun restoredDeskRowsKeepOrderAndNoEmptyDoneBubble() {
        val turns = listOf(
            Turn("Book Japanese food", "OK, I will have the back book it.", DeskTurn.STATUS, runId = "desk:1", deskTasks = listOf("c1")),
            // Only dispatched tasks and the foreground said nothing (common in calls): there is only the user bubble, and no empty "Done" is drawn
            Turn("Also check the exchange rate", "", DeskTurn.STATUS, deskTasks = listOf("c2")),
            Turn("", "Book Japanese food: done", DeskTurn.REPORT_STATUS, deskTasks = listOf("c1")),
            Turn("Thanks", "You are welcome.", DeskTurn.STATUS, runId = "desk:3"),
        )
        val exchanges = turns.map(ChatReduce::fromTurn)
        assertEquals(listOf("OK, I will have the back book it.", "", "Book Japanese food: done", "You are welcome."), exchanges.map { it.deskReply })
        assertTrue(exchanges.all { it.status is ExchangeStatus.Done })
        assertTrue(deskReplyShown(exchanges[0]))
        assertTrue(!deskReplyShown(exchanges[1]))
        // The report line refers to the task that was dispatched and does not count as a new dispatch (it is not listed twice under "Tasks in this conversation"); no task card is mixed into the conversation
        assertEquals(emptyList<String>(), exchanges[2].deskCards)
        assertEquals("c1", exchanges[2].deskRef)
        assertEquals(
            listOf("u0", "r0", "u1", "r1", "r2", "u3", "r3"),
            chatItemKeys(exchanges, kept = null, phoneSetupRow = null, hasBlocked = false),
        )
    }
}

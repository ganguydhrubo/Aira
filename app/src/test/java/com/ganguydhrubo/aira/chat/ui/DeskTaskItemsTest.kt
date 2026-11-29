package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.core.agent.DeskTurn
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskPhase
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "Tasks in this conversation": every task the foreground dispatched, newest first; the task being reported in a report turn is not counted twice. */
class DeskTaskItemsTest {
    private val exchanges = listOf(
        Turn("Book Japanese food, and check the exchange rate", "OK, both are handed over to the back.", DeskTurn.STATUS, deskTasks = listOf("c1", "c2")),
        Turn("", "Book Japanese food: done", DeskTurn.REPORT_STATUS, deskTasks = listOf("c1")),
        Turn("Check tomorrow weather", "OK.", DeskTurn.STATUS, deskTasks = listOf("c3")),
    ).map(ChatReduce::fromTurn)

    @Test fun listsEveryDispatchedTaskNewestFirstWithItsWords() {
        val items = deskTaskItems(exchanges, emptyList())
        assertEquals(listOf("c3", "c2", "c1"), items.map { it.taskId })
        assertEquals("Check tomorrow weather", items[0].goal)
        assertEquals("Book Japanese food, and check the exchange rate", items[2].goal)
        assertNull(items[0].view)
    }

    @Test fun activeTasksCarryTheirViewAndOwnWords() {
        val view = DeskTaskView("c2", "Exchange rate", DeskTaskPhase.Running, line = null, position = null, goal = "Check the dollar exchange rate")
        val late = DeskTaskView("c9", "Sent elsewhere", DeskTaskPhase.Queued, line = null, position = 1)
        val items = deskTaskItems(exchanges, listOf(view, late))
        assertEquals(listOf("c9", "c3", "c2", "c1"), items.map { it.taskId })
        assertEquals(view, items[2].view)
        assertEquals("Check the dollar exchange rate", items[2].goal)
        assertEquals("", items[0].goal)
    }
}

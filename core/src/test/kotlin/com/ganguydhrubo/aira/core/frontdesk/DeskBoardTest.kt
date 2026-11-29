package com.ganguydhrubo.aira.core.frontdesk

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskBoardTest {
    @Test
    fun rendersEachPhaseOnItsOwnLine() {
        val views = listOf(
            DeskTaskView("t1", "Book meeting room", DeskTaskPhase.Running, "Finding the schedule", null, listOf("Open calendar", "Finding the schedule")),
            DeskTaskView("t2", "Track parcel", DeskTaskPhase.Queued, null, 2),
            DeskTaskView("t3", "Book a table", DeskTaskPhase.NeedsYou, "Which one should I book?", null, listOf("a", "b", "Which one should I book?")),
            DeskTaskView("t4", "Call a cab", DeskTaskPhase.Done, "Booked room A", null, listOf("Calling a cab", "Booked room A")),
            DeskTaskView("t5", "Buy tickets", DeskTaskPhase.Failed, "All meeting rooms are full", null),
            DeskTaskView("t6", "Send email", DeskTaskPhase.Cancelled, null, null),
        )
        assertEquals(
            listOf(
                "- task_id t1 · Book meeting room · running · Open calendar → Finding the schedule",
                "- task_id t2 · Track parcel · queued (position 2)",
                "- task_id t3 · Book a table · needs_you · a → b → Which one should I book?",
                "- task_id t4 · Call a cab · done · Booked room A",
                "- task_id t5 · Buy tickets · failed · All meeting rooms are full",
                "- task_id t6 · Send email · cancelled",
            ).joinToString("\n"),
            DeskBoard.render(views),
        )
    }

    @Test
    fun runningWithoutRecentFallsBackToLine() {
        assertEquals(
            "- task_id t1 · Book meeting room · running · Open calendar",
            DeskBoard.render(listOf(DeskTaskView("t1", "Book meeting room", DeskTaskPhase.Running, "Open calendar", null))),
        )
    }

    @Test
    fun tasksHeadingPointsToTaskCard() {
        assertTrue(DeskBackground.TASKS_HEADING.contains("task card"))
    }

    @Test
    fun memoryLookedUpOncePerUserText() = runBlocking {
        var views = listOf(DeskTaskView("t1", "Book meeting room", DeskTaskPhase.Running, null, null))
        val asked = mutableListOf<String>()
        val background = deskBackground({ views }, { asked += it; "memory ${asked.size}" })
        val first = background.render("Help me book a seat")!!
        views = listOf(DeskTaskView("t1", "Book meeting room", DeskTaskPhase.Done, "Booked", null))
        val second = background.render("Help me book a seat")!!
        assertEquals(listOf("Help me book a seat"), asked)
        assertTrue(first.contains("memory 1") && second.contains("memory 1"))
        // The task board is redrawn each time: the second one is already done.
        assertTrue(second.contains("· done · Booked"))
        assertTrue(background.render("What time?")!!.contains("memory 2"))
        assertEquals(listOf("Help me book a seat", "What time?"), asked)
    }

    @Test
    fun queuedWithoutKnownPositionSaysQueued() {
        assertEquals("- task_id t1 · Track parcel · queued", DeskBoard.render(listOf(DeskTaskView("t1", "Track parcel", DeskTaskPhase.Queued, null, null))))
    }

    @Test
    fun emptyBoardIsNull() {
        assertNull(DeskBoard.render(emptyList()))
    }

    @Test
    fun backgroundJoinsBoardAndMemory() = runBlocking {
        val views = listOf(DeskTaskView("t1", "Book meeting room", DeskTaskPhase.Running, null, null))
        val asked = mutableListOf<String>()
        val both = deskBackground({ views }, { asked += it; "Likes a window seat" }).render("Help me book a seat")!!
        assertEquals(listOf("Help me book a seat"), asked)
        assertEquals(
            DeskBackground.TASKS_HEADING + "\n- task_id t1 · Book meeting room · running\n\n" + DeskBackground.MEMORY_HEADING + "\nLikes a window seat",
            both,
        )
        assertEquals(DeskBackground.MEMORY_HEADING + "\nLikes a window seat", deskBackground({ emptyList() }, { "Likes a window seat" }).render("x"))
        assertNull(deskBackground({ emptyList() }, { null }).render("x"))
        assertNull(deskBackground({ emptyList() }, { " " }).render("x"))
    }

    @Test
    fun failingMemoryLeavesBoard() = runBlocking {
        val views = listOf(DeskTaskView("t1", "Book meeting room", DeskTaskPhase.Running, null, null))
        assertEquals(
            DeskBackground.TASKS_HEADING + "\n- task_id t1 · Book meeting room · running",
            deskBackground({ views }, { error("index broken") }).render("Help me book a seat"),
        )
    }

    @Test
    fun noMemoryLookupWithoutUserWords() = runBlocking {
        var asked = false
        assertNull(deskBackground({ emptyList() }, { asked = true; "x" }).render(""))
        assertEquals(false, asked)
    }
}

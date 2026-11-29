package com.ganguydhrubo.aira.voicecall

import com.ganguydhrubo.aira.voicecall.VoiceCallFeedItem.Said
import com.ganguydhrubo.aira.voicecall.VoiceCallFeedItem.Speaker
import com.ganguydhrubo.aira.voicecall.VoiceCallFeedItem.Task
import com.ganguydhrubo.aira.core.frontdesk.DeskStep
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskPhase
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCallFeedTest {

    private fun VoiceCallFeed.said() = items.value.filterIsInstance<Said>().map { Triple(it.speaker, it.text, it.partial) }

    @Test fun `partial user speech is replaced in place and settles on final`() {
        val feed = VoiceCallFeed()
        feed.onUser("check", isFinal = false)
        feed.onUser("check the weather", isFinal = false)
        assertEquals(listOf(Triple(Speaker.User, "check the weather", true)), feed.said())
        feed.onUser("check the weather.", isFinal = true)
        assertEquals(listOf(Triple(Speaker.User, "check the weather.", false)), feed.said())
        feed.onUser("set another alarm", isFinal = true)
        assertEquals(2, feed.items.value.size)
    }

    @Test fun `assistant draft grows in one bubble and an interruption keeps what was said`() {
        val feed = VoiceCallFeed()
        feed.onUser("weather", isFinal = true)
        feed.onAssistantDraft("Look")
        feed.onAssistantDraft("Looking now")
        assertEquals(Triple(Speaker.Aira, "Looking now", true), feed.said().last())
        feed.onAssistant("Looking now", isFinal = false)
        assertEquals(Triple(Speaker.Aira, "Looking now", false), feed.said().last())
        feed.onAssistantDraft("Cloudy tomorrow")
        assertEquals("a new segment after an interruption starts a new item", 3, feed.items.value.size)
    }

    @Test fun `blank text is ignored`() {
        val feed = VoiceCallFeed()
        feed.onUser("  ", isFinal = true)
        feed.onAssistant("", isFinal = true)
        assertTrue(feed.items.value.isEmpty())
    }

    private fun view(
        id: String,
        phase: DeskTaskPhase,
        line: String?,
        recent: List<String> = emptyList(),
        steps: List<String> = emptyList(),
    ) = DeskTaskView(id, "Title $id", phase, line, null, recent, steps = steps.map { DeskStep(it, 0L) })

    @Test fun `each desk task gets one card that collects its progress`() {
        val feed = VoiceCallFeed()
        // Tasks already finished when the call opens were dispatched earlier and get no card; tasks still running get a card as usual.
        feed.onTasks(listOf(view("old", DeskTaskPhase.Done, "Finished last time"), view("t0", DeskTaskPhase.Running, "Open the calendar")))
        assertEquals(listOf("t0"), feed.items.value.filterIsInstance<Task>().map { it.taskId })
        feed.onTasks(
            listOf(
                view("old", DeskTaskPhase.Done, "Finished last time"),
                view("t0", DeskTaskPhase.Running, "Read the schedule", listOf("Open the calendar", "Read the schedule")),
                view("t1", DeskTaskPhase.Queued, null),
            ),
        )
        var cards = feed.items.value.filterIsInstance<Task>()
        assertEquals(listOf("t0", "t1"), cards.map { it.taskId })
        assertEquals(listOf("Open the calendar", "Read the schedule"), cards[0].steps)
        assertTrue(cards[1].running)
        feed.onTasks(listOf(view("t0", DeskTaskPhase.Done, "Done", listOf("Open the calendar", "Read the schedule")), view("t1", DeskTaskPhase.Running, "Open the weather")))
        cards = feed.items.value.filterIsInstance<Task>()
        assertEquals(listOf("Open the calendar", "Read the schedule", "Done"), cards[0].steps)
        assertFalse(cards[0].running)
        assertEquals("Title t0", cards[0].title)
        assertEquals(listOf("Open the weather"), cards[1].steps)
        assertEquals("the same task does not open a card twice", 2, cards.size)
    }

    @Test fun `a new call starts empty and a task that ended before it gets no card`() {
        val feed = VoiceCallFeed()
        assertTrue(feed.items.value.isEmpty())
        // Tasks already finished on the task board when the call opens were dispatched earlier: no card; only tasks dispatched afterwards get a card
        feed.onTasks(listOf(view("old", DeskTaskPhase.Done, "Booked")))
        assertTrue(feed.items.value.isEmpty())
        feed.onTasks(listOf(view("old", DeskTaskPhase.Done, "Booked"), view("t1", DeskTaskPhase.Running, "Open the weather")))
        assertEquals(listOf("t1"), feed.items.value.filterIsInstance<Task>().map { it.taskId })
    }

    @Test fun `a step that scrolled out of the recent window is still kept from the full history`() {
        val feed = VoiceCallFeed()
        feed.onTasks(listOf(view("t0", DeskTaskPhase.Running, "b", recent = listOf("a", "b"), steps = listOf("a", "b"))))
        // The collector merged two batches of progress: the recent window (3 items) has already rolled past c, but the snapshot's full steps still carry it
        feed.onTasks(
            listOf(
                view(
                    "t0", DeskTaskPhase.Running, "f",
                    recent = listOf("d", "e", "f"),
                    steps = listOf("a", "b", "c", "d", "e", "f"),
                ),
            ),
        )
        val task = feed.items.value.single() as Task
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), task.steps)
    }

    @Test fun `a task first seen mid-run seeds its card with the steps it already has`() {
        val feed = VoiceCallFeed()
        feed.onTasks(listOf(view("t0", DeskTaskPhase.Running, "c", recent = listOf("c"), steps = listOf("a", "b", "c"))))
        val task = feed.items.value.single() as Task
        assertEquals(listOf("a", "b", "c"), task.steps)
    }

    @Test fun `a repeated update with no new lines adds no step`() {
        val feed = VoiceCallFeed()
        val snapshot = listOf(view("t0", DeskTaskPhase.Running, "Open the weather", recent = listOf("Open the weather"), steps = listOf("Open the weather")))
        feed.onTasks(snapshot)
        feed.onTasks(snapshot)
        val task = feed.items.value.single() as Task
        assertEquals(listOf("Open the weather"), task.steps)
        assertTrue(task.running)
    }

    @Test fun `the feed keeps only the latest items`() {
        val feed = VoiceCallFeed(maxItems = 3)
        repeat(5) { feed.onUser("sentence $it", isFinal = true) }
        assertEquals(listOf("sentence 2", "sentence 3", "sentence 4"), feed.said().map { it.second })
    }
}

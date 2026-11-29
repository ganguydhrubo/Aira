package com.ganguydhrubo.aira.frontdesk

import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.frontdesk.ActionKind
import com.ganguydhrubo.aira.core.frontdesk.DeskEvent
import com.ganguydhrubo.aira.core.frontdesk.DeskReport
import com.ganguydhrubo.aira.i18n.PlainTexts
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeskNotifierTest {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val texts = PlainTexts()

    @Test fun sinkAppendsTurnAndNotifies() = runBlocking {
        val store = ConversationStore(tmp.newFolder())
        store.append("p", Turn("Book me a ticket", "OK", "desk", deskTasks = listOf("c1")))
        val notices = mutableListOf<DeskNotice>()
        val notifier = DeskNotifier(store) { notices += it }

        notifier.record("p", DeskReport(DeskEvent.Succeeded("c1", "Booked the 8 am ticket for tomorrow morning"), "Book ticket"))

        val last = store.turns("p").last()
        assertEquals(DeskNotifier.STATUS, last.status)
        assertEquals("", last.userText)
        assertEquals(listOf("c1"), last.deskTasks)
        // When done, the result text the background gave is written as it is, without the task name and without truncation
        assertEquals("Booked the 8 am ticket for tomorrow morning", last.outcome)
        val notice = notices.single()
        assertEquals("p", notice.conversationId)
        assertEquals("Book ticket", notice.title)
        assertFalse(notice.needsYou)
    }

    // For ones needing an answer, confirmation or takeover: the task itself sends the "needs your attention" notification with buttons; the front desk fallback writes no line (the chat page has a question card at the end of the conversation) and sends no second one.
    @Test fun needsYouWritesNoRowAndNoSecondNotification() = runBlocking {
        val store = ConversationStore(tmp.newFolder())
        val notices = mutableListOf<DeskNotice>()
        val notifier = DeskNotifier(store) { notices += it }
        notifier.record("p", DeskReport(DeskEvent.NeedsAnswer("c1", "What time should the train be?", null), "Book ticket"))
        notifier.record("p", DeskReport(DeskEvent.NeedsAction("c1", ActionKind.Confirm), "Book ticket"))
        notifier.record("p", DeskReport(DeskEvent.NeedsAction("c1", ActionKind.Takeover), "Book ticket"))
        assertTrue(store.turns("p").isEmpty())
        assertTrue(notices.isEmpty())
    }

    // Precondition not met: the task sends no separate reminder, and this front desk one is the "needs your attention".
    @Test fun prerequisiteStillNotifiesAsNeedsYou() = runBlocking {
        val store = ConversationStore(tmp.newFolder())
        val notices = mutableListOf<DeskNotice>()
        DeskNotifier(store) { notices += it }.record("p", DeskReport(DeskEvent.NeedsAction("c1", ActionKind.Prerequisite), "Book ticket"))
        assertTrue(notices.single().needsYou)
    }

    // Every kind of event has one non-empty sentence (including the queue position).
    @Test fun everyEventHasCopy() {
        val events = listOf(
            DeskEvent.Started("c"), DeskEvent.Queued("c", 2), DeskEvent.Progress("c", "Open calendar"),
            DeskEvent.NeedsAnswer("c", "Which day?", listOf("Today", "Tomorrow")),
            DeskEvent.NeedsAction("c", ActionKind.Confirm),
            DeskEvent.NeedsAction("c", ActionKind.Takeover),
            DeskEvent.NeedsAction("c", ActionKind.Prerequisite),
            DeskEvent.Succeeded("c", "Done"), DeskEvent.Failed("c", "No network"), DeskEvent.Cancelled("c"),
        )
        val lines = events.map(DeskNotifier::line)
        lines.forEach { assertTrue(it.isNotBlank()) }
        assertTrue(lines[1].contains("2"))
        assertEquals(events.size, lines.toSet().size)
    }

    // When the page is not there: queue, start and progress write no line and send no notification (the chat page's progress bar looks at the task's live state).
    @Test fun queueStartAndProgressWriteNothing() = runBlocking {
        val store = ConversationStore(tmp.newFolder())
        val notices = mutableListOf<DeskNotice>()
        val notifier = DeskNotifier(store) { notices += it }
        notifier.record("p", DeskReport(DeskEvent.Queued("c1", 1), "Check weather"))
        notifier.record("p", DeskReport(DeskEvent.Started("c1"), "Check weather"))
        notifier.record("p", DeskReport(DeskEvent.Progress("c1", "Open weather"), "Check weather"))
        assertTrue(store.turns("p").isEmpty())
        assertTrue(notices.isEmpty())
    }

    // From start to finish of one thing, only the final line stays in the conversation: when done it is the original text, when not done it is one line "This one: ...".
    @Test fun onlyTheEndingIsWritten() = runBlocking {
        val store = ConversationStore(tmp.newFolder())
        val notifier = DeskNotifier(store) { }
        notifier.record("p", DeskReport(DeskEvent.Started("c1"), "Book ticket"))
        notifier.record("p", DeskReport(DeskEvent.NeedsAnswer("c1", "What time should the train be?", null), "Book ticket"))
        notifier.record("p", DeskReport(DeskEvent.Progress("c1", "Fill in passenger"), "Book ticket"))
        notifier.record("p", DeskReport(DeskEvent.Succeeded("c1", "Booked"), "Book ticket"))
        notifier.record("p", DeskReport(DeskEvent.Failed("c2", "No network"), "Check exchange rate"))
        val rows = store.turns("p").map { it.outcome }
        assertEquals(2, rows.size)
        assertEquals("Booked", rows[0])
        assertTrue(rows[1], rows[1].contains("Check exchange rate") && rows[1].contains("No network"))
    }

    // The notification body is plain text: Markdown markup in the task's answer does not appear as it is in the notification; the line written back into the conversation keeps it as before (the chat page renders it).
    @Test fun notificationTextHasNoMarkdown() = runBlocking {
        val store = ConversationStore(tmp.newFolder())
        val notices = mutableListOf<DeskNotice>()
        DeskNotifier(store) { notices += it }
            .record("p", DeskReport(DeskEvent.Succeeded("c1", "The Android version is **14**, see `About phone`"), "Check Android version"))
        val text = notices.single().text
        assertTrue(text, text.contains("The Android version is 14, see About phone"))
        assertFalse(text, text.contains("*") || text.contains("`"))
        assertTrue(store.turns("p").last().outcome.contains("**14**"))
    }
}

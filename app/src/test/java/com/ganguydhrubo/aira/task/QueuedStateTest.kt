package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.capsule.CapsuleCards
import com.ganguydhrubo.aira.capsule.CapsuleKind
import com.ganguydhrubo.aira.capsule.CapsuleRun
import com.ganguydhrubo.aira.capsule.CardContent
import com.ganguydhrubo.aira.capsule.CardRun
import com.ganguydhrubo.aira.core.agent.GateReason
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.chat.ui.ChatCopy
import com.ganguydhrubo.aira.chat.ui.ChatViewModel
import com.ganguydhrubo.aira.chat.ui.Exchange
import com.ganguydhrubo.aira.chat.ui.ExchangeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/** A task queued in the start queue that has not started yet: everywhere it says queued, not paused, and it gets no "Continue" (tapping would not start it). */
class QueuedStateTest {
    @get:Rule val texts = PlainTexts()

    private val why = "Queued: 1 task ahead"
    private val queued = TaskState.Held(GateReason.queued(why))

    @Test fun queuedIsNotResumable() {
        assertFalse(queued.reason.resumable)
        assertFalse(queued.reason.needsYou)
    }

    @Test fun chatCardShowsQueuedNotPaused() {
        val ex = ChatViewModel.reduce(Exchange("Book a meeting room", emptyList(), ExchangeStatus.Working, live = true), queued)
        assertEquals(ExchangeStatus.Queued(why), ex.status)
        assertFalse(ChatCopy.paused(ex.status))
        assertEquals("Queued", ChatCopy.progressLine(ex))
        assertEquals("Queued" to ChatCopy.Tone.Accent, ChatCopy.subtitle(ex, null))
    }

    // A wait that cannot be continued (for example waiting for you to pick something on screen) also gets no Continue in the conversation
    @Test fun chatCardOffersContinueOnlyWhenResumable() {
        val ex = Exchange("x", emptyList(), ExchangeStatus.Working, live = true)
        assertEquals(ExchangeStatus.Paused("moved away", true), ChatViewModel.reduce(ex, TaskState.Held(TaskGate.paused("moved away"))).status)
        assertEquals(ExchangeStatus.Paused("pick one", false), ChatViewModel.reduce(ex, TaskState.Held(TaskGate.userStep("pick one"))).status)
    }

    @Test fun notificationSaysQueued() {
        assertEquals("Queued" to why, TaskService.describe(queued))
        assertEquals("Paused" to "moved away", TaskService.describe(TaskState.Held(TaskGate.paused("moved away"))))
    }

    @Test fun capsuleCardHasNoContinue() {
        assertEquals(CardContent.Held(why, false), CapsuleCards.content(CardRun(CapsuleRun("a", "c-a", queued, goal = "Book a meeting room"), CapsuleKind.Held, "")))
    }
}

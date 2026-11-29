package com.ganguydhrubo.aira.capsule

import org.junit.Rule
import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.chat.ui.ScreenCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Double tap or single tap, which conversation the screenshot preview is sent to, and how a message with a screen is described in the list. */
class ScreenSendTest {
    @get:Rule val texts = PlainTexts()

    private fun taps() = DoubleTap(300, slopPx = 20f)

    @Test fun secondTapWithinTimeoutIsDouble() {
        val t = taps()
        assertEquals(DoubleTap.Tap.First, t.tap(1_000, 100f, 200f, source = 1))
        assertEquals(DoubleTap.Tap.Double, t.tap(1_250, 110f, 210f, source = 1))
        // After a double tap, time running out no longer counts as a single tap
        assertFalse(t.settle(1_400))
    }

    @Test fun distantSecondTapStartsANewSingleTap() {
        val t = taps()
        t.tap(1_000, 100f, 200f, source = 1)
        assertEquals(DoubleTap.Tap.First, t.tap(1_250, 140f, 200f, source = 1))
        assertEquals(DoubleTap.Tap.Double, t.tap(1_400, 135f, 205f, source = 1))
    }

    @Test fun secondTapFromAnotherSourceStartsANewSingleTap() {
        val t = taps()
        t.tap(1_000, 100f, 200f, source = 1)
        assertEquals(DoubleTap.Tap.First, t.tap(1_250, 100f, 200f, source = 2))
        assertEquals(DoubleTap.Tap.Double, t.tap(1_400, 105f, 200f, source = 2))
    }

    @Test fun singleTapSettlesAfterTimeout() {
        val t = taps()
        assertEquals(DoubleTap.Tap.First, t.tap(1_000, 0f, 0f, source = 1))
        assertFalse(t.settle(1_200))
        assertTrue(t.settle(1_300))
        assertFalse("Counts only once", t.settle(1_400))
    }

    @Test fun lateSecondTapStartsOver() {
        val t = taps()
        t.tap(1_000, 0f, 0f, source = 1)
        assertEquals(DoubleTap.Tap.First, t.tap(1_400, 0f, 0f, source = 1))
        assertEquals(DoubleTap.Tap.Double, t.tap(1_600, 0f, 0f, source = 1))
    }

    @Test fun clockGoingBackStartsOver() {
        val t = taps()
        t.tap(1_000, 0f, 0f, source = 1)
        assertEquals(DoubleTap.Tap.First, t.tap(900, 0f, 0f, source = 1))
    }

    @Test fun resetForgetsTheFirstTap() {
        val t = taps()
        t.tap(1_000, 0f, 0f, source = 1)
        t.reset()
        assertFalse(t.settle(2_000))
        assertEquals(DoubleTap.Tap.First, t.tap(2_100, 0f, 0f, source = 1))
    }

    private fun run(key: String, conversation: String, state: TaskState, kind: CapsuleKind, onScreen: Boolean = false) =
        CardRun(CapsuleRun(key, conversation, state, goal = "g", onScreen = onScreen), kind, "")

    @Test fun screenGoesToTheConversationTheCardShows() {
        val running = run("a", "c1", TaskState.Running(1, ""), CapsuleKind.Running, onScreen = true)
        val done = run("b", "c2", TaskState.Succeeded("Good"), CapsuleKind.Done)
        assertEquals("c1", CapsuleCards.conversationOf(CapsuleCards.of(listOf(running), null)!!))
        assertEquals("c2", CapsuleCards.conversationOf(CapsuleCards.of(listOf(done), null)!!))
        // Idle card: continues the most recent conversation; when a new conversation is chosen the caller opens a new one
        assertEquals("c9", CapsuleCards.conversationOf(CardView.Chat("c9", title = "t")))
        assertNull(CapsuleCards.conversationOf(CardView.Chat("c9", fresh = true)))
        assertNull(CapsuleCards.conversationOf(CardView.Chat(null)))
        // With several tasks the card speaks only for the first one, and the screen is sent to the conversation it belongs to
        val several = CapsuleCards.of(listOf(running, done))!!
        assertEquals(CardInputKind.Steer, CapsuleCards.input(several)?.kind)
        assertEquals("c1", CapsuleCards.conversationOf(several))
    }

    @Test fun inputKindDecidesHowTheScreenIsSent() {
        val running = run("a", "c1", TaskState.Running(1, ""), CapsuleKind.Running, onScreen = true)
        assertEquals(CardInputKind.Steer, CapsuleCards.input(CapsuleCards.of(listOf(running), null)!!)!!.kind)
        val asking = run("b", "c2", TaskState.WaitingInput("Log an entry?", listOf("Log it", "No need")), CapsuleKind.NeedAnswer)
        assertEquals(CardInputKind.Answer, CapsuleCards.input(CapsuleCards.of(listOf(asking), null)!!)!!.kind)
        assertEquals(CardInputKind.Start, CapsuleCards.input(CardView.Chat(null))!!.kind)
    }

    @Test fun plainTitles() {
        assertEquals("Is the third item a trap?", ScreenCopy.plain("[[screen:s1]]\nIs the third item a trap?"))
        assertEquals(ScreenCopy.TAG, ScreenCopy.plain("[[screen:s1]]"))
        assertEquals("An ordinary sentence", ScreenCopy.plain("An ordinary sentence"))
    }
}

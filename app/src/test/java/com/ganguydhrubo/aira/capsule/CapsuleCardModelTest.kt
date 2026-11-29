package com.ganguydhrubo.aira.capsule

import org.junit.Rule
import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.cap.web.KeptPage
import com.ganguydhrubo.aira.task.ConfirmationNotifier
import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.GateReason
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.safety.gate.ConfirmationRequest
import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import com.ganguydhrubo.aira.chat.ui.Exchange
import com.ganguydhrubo.aira.chat.ui.ExchangeStatus
import com.ganguydhrubo.aira.chat.ui.StepRow
import com.ganguydhrubo.aira.chat.ui.StepState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsuleCardModelTest {
    @get:Rule val texts = PlainTexts()

    private fun card(
        key: String, state: TaskState, kind: CapsuleKind = CapsuleKind.Running, line: String = "", ahead: Int = 0, behind: Int = 0,
        exchange: Exchange? = null, onScreen: Boolean = true,
    ) = CardRun(CapsuleRun(key, "c-$key", state, goal = "goal$key", exchange = exchange, onScreen = onScreen), kind, line, ahead = ahead, behind = behind)

    /** Which item the card is talking about (task card or chat card). */
    private fun keyOf(v: CardView?): String? = when (v) {
        is CardView.Detail -> v.run.run.key
        is CardView.Chat -> v.run?.run?.key
        else -> null
    }

    private val running = TaskState.Running(2, "note", "tap")

    // ---------- Only one item ----------

    @Test fun keptPageCardWhenNothingElse() {
        val kept = KeptPage(3, "c-k", "r-k", "Play course", "course.example.com", null, null, 0, 7_200_000)
        val v = CapsuleCards.of(emptyList(), null, idle = CardView.Chat("c-x"), kept = kept)
        assertEquals(CardView.Kept(kept), v)
        // The card has no input box and no stop; "Open conversation" goes to the conversation it came from
        assertNull(CapsuleCards.input(v!!))
        assertNull(CapsuleCards.stopKey(v))
        assertEquals("c-k", CapsuleCards.conversationOf(v))
        // When there is a task (in progress or just finished) it still talks about the task
        assertEquals("a", keyOf(CapsuleCards.of(listOf(card("a", running)), null, kept = kept)))
    }

    @Test fun oneRunOpensItsDetailDirectly() {
        val v = CapsuleCards.of(listOf(card("a", running)), null) as CardView.Detail
        assertEquals("a", v.run.run.key)
    }

    @Test fun severalRunsShowOnlyTheFirstInImportanceOrder() {
        // In the order of cardRuns (needs you, in progress, just finished) take only the first, no list
        val need = card("n", TaskState.WaitingInput("What time?"), CapsuleKind.NeedAnswer)
        val done = card("d", TaskState.Succeeded("All done"), CapsuleKind.Done)
        assertEquals("n", keyOf(CapsuleCards.of(listOf(need, card("a", running), done))))
        assertEquals("a", keyOf(CapsuleCards.of(listOf(card("a", running), done))))
        // Only the just-finished one is left: also one item, not a list
        assertEquals("d", keyOf(CapsuleCards.of(listOf(done, card("e", TaskState.Cancelled, CapsuleKind.Cancelled)))))
        assertNull(CapsuleCards.of(emptyList(), "c-a"))
    }

    // ---------- Task card or chat card ----------

    @Test fun taskCardOnlyWhileOperatingAScreenNow() {
        val waits = listOf(
            running to CapsuleKind.Running,
            TaskState.Held(GateReason("q")) to CapsuleKind.Held,
            TaskState.WaitingTakeover("login", "Sign in") to CapsuleKind.NeedTakeover,
            TaskState.WaitingInput("What time?") to CapsuleKind.NeedAnswer,
            TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.send, "Alice", "See you tomorrow", null, "com.chat")) to CapsuleKind.NeedConfirm,
        )
        for ((s, k) in waits) {
            assertTrue("$s on screen", CapsuleCards.of(listOf(card("a", s, k)), null) is CardView.Detail)
            // Plain chat (no virtual screen, no web page open) in the same state is a chat card
            val chat = CapsuleCards.of(listOf(card("a", s, k, onScreen = false)), null) as CardView.Chat
            assertEquals("c-a", chat.target)
            assertEquals(CapsuleCards.content(card("a", s, k)), chat.content)
        }
    }

    @Test fun finishedAppTaskIsAChatCard() {
        // Operated an app and replied when done: by the current state it is a chat card (even if the picture is not yet released)
        for ((s, k) in listOf(
            TaskState.Succeeded("All done") to CapsuleKind.Done,
            TaskState.Failed("Not found", FailKind.GaveUp) to CapsuleKind.Failed,
            TaskState.Cancelled to CapsuleKind.Cancelled,
        )) {
            assertTrue("$s", CapsuleCards.of(listOf(card("a", s, k, onScreen = true)), null) is CardView.Chat)
            assertTrue(!CapsuleCards.taskCard(card("a", s, k, onScreen = true)))
        }
        // The item being operated becomes plain chat (the picture was released): switch to a chat card at once
        assertTrue(CapsuleCards.taskCard(card("a", running)))
        assertTrue(!CapsuleCards.taskCard(card("a", running, onScreen = false)))
    }

    @Test fun stopKeyWhileStillGoing() {
        assertEquals("a", CapsuleCards.stopKey(CapsuleCards.of(listOf(card("a", running)), null)!!))
        assertEquals("a", CapsuleCards.stopKey(CapsuleCards.of(listOf(card("a", running, onScreen = false)), null)!!))
        assertEquals("a", CapsuleCards.stopKey(CapsuleCards.of(listOf(card("a", TaskState.WaitingInput("What time?"), CapsuleKind.NeedAnswer, onScreen = false)), null)!!))
        assertNull(CapsuleCards.stopKey(CapsuleCards.of(listOf(card("a", TaskState.Succeeded("All done"), CapsuleKind.Done)), null)!!))
        assertNull(CapsuleCards.stopKey(CapsuleCards.of(listOf(card("a", TaskState.WaitingTakeover("login", "Sign in"), CapsuleKind.NeedTakeover)), null)!!))
        assertNull(CapsuleCards.stopKey(CardView.Chat("c1")))
    }

    // ---------- What each state shows ----------

    @Test fun workingListsAllStepsEndingWithTheCurrentLine() {
        val ex = Exchange("g", listOf("Open shop", "Tap search box", "Type toothpaste", "Check results").map { StepRow(1, it, "", StepState.Ok) }, ExchangeStatus.Working, live = true)
        assertEquals(listOf("Open shop", "Tap search box", "Type toothpaste", "Check results", "Pick best sellers"), CapsuleCards.steps(ex, "Pick best sellers"))
        // The sentence being done now is the last step: no repeat
        assertEquals(listOf("Open shop", "Tap search box", "Type toothpaste", "Check results"), CapsuleCards.steps(ex, "Check results"))
        assertEquals(listOf("Thinking about next step"), CapsuleCards.steps(null, "Thinking about next step"))
        assertEquals(CardContent.Working(listOf("Thinking")), CapsuleCards.content(card("a", running, line = "Thinking")))
    }

    @Test fun takeoverSaysWhyWithPaymentAndQueue() {
        val s = TaskState.WaitingTakeover("payment", "Enter payment password", item = "toothpaste", amount = "¥19.9", address = "Home")
        val first = CapsuleCards.content(card("a", s, CapsuleKind.NeedTakeover, "Needs you: payment", behind = 2)) as CardContent.Takeover
        assertEquals("Needs you: payment", first.need)
        assertEquals("Enter payment password\nItem: toothpaste\nAmount: ¥19.9\nAddress: Home", first.body)
        assertEquals("After this, 2 more are waiting for you", first.queueLine)
        assertTrue(first.canTakeOver)
        val queued = CapsuleCards.content(card("b", s, CapsuleKind.NeedTakeover, ahead = 1)) as CardContent.Takeover
        assertEquals(CapsuleCards.QUEUED_AHEAD, queued.queueLine)
        assertTrue(!queued.canTakeOver)
        assertNull((CapsuleCards.content(card("c", s, CapsuleKind.NeedTakeover)) as CardContent.Takeover).queueLine)
    }

    @Test fun confirmUsesTheChatCardCopy() {
        val s = TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.order, "Shop", "Two tubes of toothpaste", "¥19.9", "com.shop"))
        val ex = Exchange("g", emptyList(), ExchangeStatus.NeedsConfirmation("Needs your approval: place order", "In Shop\nAmount: ¥19.9", 42), live = true)
        assertEquals(CardContent.Confirm("Needs your approval: place order", "In Shop\nAmount: ¥19.9", 42), CapsuleCards.content(card("a", s, CapsuleKind.NeedConfirm, exchange = ex)))
        // It can also be approved when this exchange does not exist yet: the id is the same one the conversation page and the notification use
        val raw = CapsuleCards.content(card("a", s, CapsuleKind.NeedConfirm)) as CardContent.Confirm
        assertEquals(ConfirmationNotifier.requestKey(s), raw.key)
        assertTrue(raw.body.contains("Amount: ¥19.9"))
    }

    @Test fun questionHeldAndResults() {
        assertEquals(CardContent.Question("Which one?", listOf("Large", "Small")), CapsuleCards.content(card("a", TaskState.WaitingInput(" Which one? ", listOf("Large", "", "Small")))))
        assertEquals(CardContent.Question("What time?", emptyList()), CapsuleCards.content(card("a", TaskState.WaitingInput("What time?"))))
        assertEquals(CardContent.Held("In queue", true), CapsuleCards.content(card("a", TaskState.Held(GateReason("q", "In queue", resumable = true)))))
        assertEquals(CardContent.Held("On hold", false), CapsuleCards.content(card("a", TaskState.Held(GateReason("q")))))
        assertEquals(CardContent.Result(CapsuleKind.Done), CapsuleCards.content(card("a", TaskState.Succeeded("Order placed"))))
        assertEquals(CardContent.Result(CapsuleKind.Failed), CapsuleCards.content(card("a", TaskState.Failed("Not found", FailKind.GaveUp))))
        assertEquals(CardContent.Result(CapsuleKind.Cancelled), CapsuleCards.content(card("a", TaskState.Cancelled)))
    }

    @Test fun workingStepsAreCappedKeepingTheNewest() {
        val ex = Exchange("g", (1..80).map { StepRow(1, "Step $it", "", StepState.Ok) }, ExchangeStatus.Working, live = true)
        val steps = CapsuleCards.steps(ex, "Thinking about next step")
        assertEquals(CapsuleCards.STEPS, steps.size)
        assertEquals("Step 32", steps.first())
        assertEquals("Thinking about next step", steps.last())
    }

    @Test fun screenOnlyBesideWorkTakeoverAndHeld() {
        assertTrue(CapsuleCards.showsScreen(CardContent.Working(emptyList())))
        assertTrue(CapsuleCards.showsScreen(CardContent.Takeover("", "", null, true)))
        assertTrue(CapsuleCards.showsScreen(CardContent.Held("", false)))
        assertTrue(!CapsuleCards.showsScreen(CardContent.Question("", emptyList())))
        assertTrue(!CapsuleCards.showsScreen(CardContent.Result(CapsuleKind.Done)))
    }

    // ---------- Input box ----------

    @Test fun inputGoesToTheRightPlace() {
        fun inputOf(state: TaskState, kind: CapsuleKind) = CapsuleCards.input(CapsuleCards.of(listOf(card("a", state, kind)), null)!!)?.kind
        assertEquals(CardInputKind.Steer, inputOf(running, CapsuleKind.Running))
        assertEquals(CardInputKind.Steer, inputOf(TaskState.Held(GateReason("q")), CapsuleKind.Held))
        assertEquals(CardInputKind.Answer, inputOf(TaskState.WaitingInput("What time?", listOf("8 pm")), CapsuleKind.NeedAnswer))
        assertEquals(CardInputKind.Continue, inputOf(TaskState.Succeeded("All done"), CapsuleKind.Done))
        assertEquals(CardInputKind.Continue, inputOf(TaskState.Failed("x", FailKind.Model), CapsuleKind.Failed))
        // When it needs takeover or approval, handle that first and give no input box
        assertNull(inputOf(TaskState.WaitingTakeover("login", "Sign in"), CapsuleKind.NeedTakeover))
        val confirm = TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.send, "Alice", "See you tomorrow", null, "com.chat"))
        assertNull(inputOf(confirm, CapsuleKind.NeedConfirm))
        assertEquals(CardInput(CapsuleCards.HINT_START, CardInputKind.Start), CapsuleCards.input(CardView.Chat(null)))
        assertEquals(CardInput(CapsuleCards.HINT_CONTINUE, CardInputKind.Continue), CapsuleCards.input(CapsuleCards.of(listOf(card("a", TaskState.Succeeded("All done"), CapsuleKind.Done)), null)!!))
        // Plain chat can also take an interjection while answering; when it needs approval handle that first
        assertEquals(CardInputKind.Steer, CapsuleCards.input(CapsuleCards.of(listOf(card("a", running, onScreen = false)), null)!!)?.kind)
        assertNull(CapsuleCards.input(CapsuleCards.of(listOf(card("a", confirm, CapsuleKind.NeedConfirm, onScreen = false)), null)!!))
    }

    @Test fun afterSendingTheCardFollowsThatConversation() {
        val done = card("a", TaskState.Succeeded("All done"), CapsuleKind.Done)
        val other = card("b", running)
        // After speaking, with the new task not yet started: the followed conversation has only the finished item
        assertEquals("a", keyOf(CapsuleCards.of(listOf(other, done), follow = "c-a")))
        // The new task started: the in-progress one first
        val again = card("a2", running).let { it.copy(run = it.run.copy(conversationId = "c-a")) }
        assertEquals("a2", keyOf(CapsuleCards.of(listOf(other, done, again), follow = "c-a")))
        // The followed conversation has no tasks left: take the first by order
        assertEquals("b", keyOf(CapsuleCards.of(listOf(other, done), follow = "c-gone")))
    }

    @Test fun idleCardWhenNoRuns() {
        val idle = CardView.Chat("c1", title = "Buy toothpaste")
        assertEquals(idle, CapsuleCards.of(emptyList(), null, idle = idle))
        assertEquals("c1", idle.target)
        assertNull(idle.copy(fresh = true).target)
        // With a task the idle card is not shown
        assertTrue(CapsuleCards.of(listOf(card("a", running)), null, idle = idle) is CardView.Detail)
    }

    /**
     * The conversation the user is in right now takes priority over a finished item still lingering in another conversation: otherwise after starting a new conversation on the conversation page, tapping the capsule would still show the old conversation result card.
     * An item just finished in the same conversation still counts as its own, and an in-progress task still takes priority.
     */
    @Test fun idleCardOfTheConversationOnScreenBeatsAnEndedRunFromAnother() {
        val ended = card("a", TaskState.Succeeded("All done"), CapsuleKind.Done)
        val fresh = CardView.Chat(null, fresh = true, current = true)
        assertEquals(fresh, CapsuleCards.of(listOf(ended), null, idle = fresh))
        // The new conversation was sent and is running: the task card as before
        assertTrue(CapsuleCards.of(listOf(card("r", running)), null, idle = fresh) is CardView.Detail)
        // The item just finished in the same conversation: show it (with its result), do not swap for an empty card
        assertEquals("a", keyOf(CapsuleCards.of(listOf(ended), null, idle = CardView.Chat("c-a", current = true))))
        // The fallback "recent conversation" card does not take over: it is not the one the user is in right now
        assertEquals("a", keyOf(CapsuleCards.of(listOf(ended), null, idle = CardView.Chat("c-z", title = "other"))))
        // No task and a page left running in the background: as before it is that page card, and not displaced by the idle card
        val kept = KeptPage(3, "c-k", "r-k", "Play course", "course.example.com", null, null, 0, 7_200_000)
        assertEquals(CardView.Kept(kept), CapsuleCards.of(emptyList(), null, idle = fresh, kept = kept))
    }
}

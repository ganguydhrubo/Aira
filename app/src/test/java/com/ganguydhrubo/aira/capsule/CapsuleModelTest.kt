package com.ganguydhrubo.aira.capsule

import org.junit.Rule
import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.cap.web.KeptPage
import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.GateReason
import com.ganguydhrubo.aira.core.agent.RunProgress
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.safety.gate.ConfirmationRequest
import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import com.ganguydhrubo.aira.takeover.Takeover
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsuleModelTest {
    @get:Rule val texts = PlainTexts()

    private val model = CapsuleModel(reasonLabel = { if (it == "payment") "Payment" else null })

    private fun inputs(
        vararg runs: CapsuleRun,
        mode: CapsuleMode = CapsuleMode.DuringTasks,
        foreground: Boolean = false,
        interactive: Boolean = true,
        service: Boolean = true,
        cardOpen: Boolean = false,
        kept: KeptPage? = null,
    ) = CapsuleInputs(runs.toList(), mode, foreground, interactive, service, cardOpen, kept)

    private val kept = KeptPage(1, "c-k", "r-k", "Open this course and keep it running", "course.example.com", null, null, 0, 7_200_000)

    private fun run(key: String, state: TaskState, stage: Takeover.Stage = Takeover.Stage.None) = CapsuleRun(key, "c-$key", state, stage)
    private fun running(said: String? = null, step: Int = 3, reason: String? = null, progress: RunProgress? = null) =
        TaskState.Running(step, "note", "tap", progress, reason, narration = said)
    private val takeover = TaskState.WaitingTakeover("payment", "Enter payment password")
    private val confirm = TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.send, "Alice", "See you tomorrow", null, "com.chat"))

    private fun shown(v: CapsuleView): CapsuleView.Shown = v as? CapsuleView.Shown ?: error("expected shown, got $v")

    // ---------- When it is not shown ----------

    @Test fun hiddenWhenOffForegroundLockedOrNoService() {
        val r = run("a", running("Searching toothpaste"))
        assertEquals(CapsuleView.Hidden, model.update(inputs(r, mode = CapsuleMode.Off), 0))
        assertEquals(CapsuleView.Hidden, model.update(inputs(r, foreground = true), 0))
        assertEquals(CapsuleView.Hidden, model.update(inputs(r, interactive = false), 0))
        assertEquals(CapsuleView.Hidden, model.update(inputs(r, service = false), 0))
        assertEquals("Searching toothpaste", shown(model.update(inputs(r), 0)).text)
    }

    @Test fun noTasksHiddenDuringTasksIdleIconWhenAlways() {
        assertEquals(CapsuleView.Hidden, model.update(inputs(), 0))
        assertEquals(CapsuleKind.Idle, shown(model.update(inputs(mode = CapsuleMode.Always), 0)).kind)
        // Even with always-show it is not shown inside the Aira UI or when the screen is locked
        assertEquals(CapsuleView.Hidden, model.update(inputs(mode = CapsuleMode.Always, foreground = true), 0))
        assertEquals(CapsuleView.Hidden, model.update(inputs(mode = CapsuleMode.Always, interactive = false), 0))
    }

    // ---------- The page left running in the background ----------

    @Test fun keptPageStaysShownWhenNoTaskRuns() {
        // No task: expands into "Background page running", talking about the conversation it came from; with "always show" it is also this one, not the idle icon
        for (mode in listOf(CapsuleMode.DuringTasks, CapsuleMode.Always)) {
            val v = shown(model.update(inputs(mode = mode, kept = kept), 0))
            assertEquals(CapsuleKind.KeptPage, v.kind)
            assertEquals("Background page running", v.text)
            assertEquals("c-k", v.conversationId)
            assertTrue(v.pill)
        }
        // With the switch at "never show", inside Aira, or with the screen locked it is still not shown (relying on notifications)
        assertEquals(CapsuleView.Hidden, model.update(inputs(mode = CapsuleMode.Off, kept = kept), 0))
        assertEquals(CapsuleView.Hidden, model.update(inputs(foreground = true, kept = kept), 0))
        assertEquals(CapsuleView.Hidden, model.update(inputs(interactive = false, kept = kept), 0))
    }

    @Test fun runningTaskAndFreshResultComeBeforeKeptPage() {
        assertEquals(CapsuleKind.Running, shown(model.update(inputs(run("a", running("Searching")), kept = kept), 0)).kind)
        // The result of one just finished stays a while first, and only after that is it the page left running
        val done = run("a", TaskState.Succeeded("All done"))
        assertEquals(CapsuleKind.Done, shown(model.update(inputs(done, kept = kept), 10)).kind)
        assertEquals(CapsuleKind.KeptPage, shown(model.update(inputs(done, kept = kept), 10 + CapsuleModel.LINGER_MS)).kind)
        assertTrue(!CapsuleKind.KeptPage.active && !CapsuleKind.KeptPage.needsYou)
    }

    @Test fun modeParsesWithAlwaysDefault() {
        assertEquals(CapsuleMode.Always, CapsuleMode.parse(null))
        assertEquals(CapsuleMode.Always, CapsuleMode.parse("something-old"))
        CapsuleMode.entries.forEach { assertEquals(it, CapsuleMode.parse(it.name)) }
    }

    // ---------- That line of text ----------

    @Test fun runningTextNarrationThenReasonThenFallback() {
        assertEquals("Search toothpaste", CapsuleModel.runningText(running("  Search\ntoothpaste ", reason = "Find search box")))
        assertEquals("Find search box", CapsuleModel.runningText(running(" ", reason = "Find search box")))
        assertEquals(CapsuleModel.THINKING, CapsuleModel.runningText(running()))
        assertEquals(CapsuleModel.PREPARING, CapsuleModel.runningText(running(step = 0)))
        assertEquals("Following a route 3/7", CapsuleModel.runningText(running("Searching toothpaste", progress = RunProgress.Replay(3, 7))))
        assertEquals("4 steps at once", CapsuleModel.runningText(running(progress = RunProgress.Batch(4))))
        assertEquals("Saved · 36/36 · Item 36", CapsuleModel.runningText(running(progress = RunProgress.Task("Saved", 36, 36, "Item 36"))))
    }

    @Test fun eachStateHasItsLine() {
        fun line(state: TaskState, stage: Takeover.Stage = Takeover.Stage.None) =
            shown(CapsuleModel(reasonLabel = { if (it == "payment") "Payment" else null }).update(inputs(run("a", state, stage)), 0))
        assertEquals(CapsuleKind.NeedTakeover to "Needs you: Payment", line(takeover, Takeover.Stage.Waiting).let { it.kind to it.text })
        assertEquals("Needs you: Please sign in", line(TaskState.WaitingTakeover("login", "Please sign in"), Takeover.Stage.Waiting).text)
        assertEquals(CapsuleKind.NeedConfirm to "Needs your OK: Send", line(confirm).let { it.kind to it.text })
        assertEquals(CapsuleKind.NeedAnswer to "Aira asks: Which colour?", line(TaskState.WaitingInput("Which colour?")).let { it.kind to it.text })
        assertEquals(CapsuleKind.Held to "On hold: You opened this app", line(TaskState.Held(GateReason("paused", "You opened this app"))).let { it.kind to it.text })
        // Needs you to do something on the phone (choose one in a system picker): counts as needing you
        val pick = line(TaskState.Held(GateReason("waiting_user", "Chat is asking which to use, please choose on screen", needsYou = true)))
        assertEquals(CapsuleKind.NeedStep to "Needs you: Chat is asking which to use, please choose on screen", pick.kind to pick.text)
        assertTrue(pick.kind.needsYou)
        assertEquals("On hold", line(TaskState.Held(GateReason("waiting_unlock"))).text)
        val bar = line(takeover, Takeover.Stage.HandedOver)
        assertEquals(CapsuleKind.HandedOver, bar.kind)
        assertEquals(CapsuleModel.HANDED_OVER, bar.text)
        assertEquals("Payment · Tap the right side when done", bar.detail)
        // Handed back, the loop has not moved on yet: no longer needs you
        assertEquals(CapsuleKind.Running, line(takeover).kind)
    }

    // ---------- Priority and counts ----------

    @Test fun highestPriorityWinsAndCountsTasks() {
        val v = shown(model.update(inputs(run("a", running("Searching toothpaste")), run("b", TaskState.WaitingInput("Which one?"))), 0))
        assertEquals(CapsuleKind.NeedAnswer, v.kind)
        assertEquals("b", v.runKey)
        assertEquals("c-b", v.conversationId)
        assertEquals(2, v.count)
        assertEquals(1, v.needCount)
        assertEquals("1 need you · 2 in total", v.text)
    }

    @Test fun severalRunningAddCount() {
        val v = shown(model.update(inputs(run("a", running("Searching toothpaste")), run("b", running("Checking weather"))), 0))
        // When equally urgent, talk about the one that started first
        assertEquals("a", v.runKey)
        assertEquals("Searching toothpaste · 2 in total", v.text)
        assertEquals(0, v.needCount)
    }

    @Test fun priorityOrder() {
        val held = TaskState.Held(GateReason("paused", "Wait a moment"))
        val all = listOf(
            run("run", running("x")), run("held", held), run("ask", TaskState.WaitingInput("?")), run("ok", confirm),
            run("need", takeover, Takeover.Stage.Waiting), run("hand", TaskState.WaitingTakeover("login", "Sign in"), Takeover.Stage.HandedOver),
        )
        val expected = listOf("hand", "need", "ok", "ask", "held", "run")
        for (i in expected.indices) {
            val left = all.filter { it.key in expected.drop(i) }
            assertEquals(expected[i], shown(CapsuleModel().update(inputs(*left.toTypedArray()), 0)).runKey)
        }
    }

    @Test fun handedOverBarSaysWhoIsWaitingBehind() {
        val v = shown(model.update(inputs(
            run("a", takeover, Takeover.Stage.HandedOver), run("b", TaskState.WaitingTakeover("login", "Sign in"), Takeover.Stage.Waiting),
        ), 0))
        assertEquals(CapsuleKind.HandedOver, v.kind)
        assertEquals("After this, 1 more is waiting for you", v.detail)
    }

    // ---------- Each sentence stays at least 1.5 seconds ----------

    @Test fun sentenceStaysAtLeastMinimumAndLatestWins() {
        assertEquals("one", shown(model.update(inputs(run("a", running("one"))), 0)).text)
        assertEquals("one", shown(model.update(inputs(run("a", running("two"))), 500)).text)
        val v = shown(model.update(inputs(run("a", running("three"))), 900))
        assertEquals("one", v.text)
        assertEquals(CapsuleModel.MIN_SENTENCE_MS, model.nextChangeAt)
        // When time is up switch to the latest one at that time; the one in between never appears
        assertEquals("three", shown(model.update(inputs(run("a", running("three"))), CapsuleModel.MIN_SENTENCE_MS)).text)
        assertNull(model.nextChangeAt)
    }

    @Test fun stateChangeSwitchesAtOnce() {
        model.update(inputs(run("a", running("one"))), 0)
        val v = shown(model.update(inputs(run("a", TaskState.WaitingInput("Which one?"))), 100))
        assertEquals("Aira asks: Which one?", v.text)
    }

    // ---------- Only widens, never narrows ----------

    @Test fun widthEpochHoldsWithinStateAndRenewsOnChange() {
        val first = shown(model.update(inputs(run("a", running("one"))), 0)).widthEpoch
        assertEquals(first, shown(model.update(inputs(run("a", running("a much longer sentence"))), 2_000)).widthEpoch)
        assertEquals(first, shown(model.update(inputs(run("a", running("short"))), 4_000)).widthEpoch)
        val need = shown(model.update(inputs(run("a", TaskState.WaitingInput("?"))), 5_000)).widthEpoch
        assertNotEquals(first, need)
        val back = shown(model.update(inputs(run("a", running("one"))), 6_000)).widthEpoch
        assertNotEquals(need, back)
        // A different item also sets the width again
        assertNotEquals(back, shown(model.update(inputs(run("b", running("one"))), 7_000)).widthEpoch)
    }

    // ---------- A dot or expanded ----------

    @Test fun runningRestsAsBallAndStepsNeverExpandIt() {
        val first = shown(model.update(inputs(run("a", running("Searching toothpaste"))), 0))
        assertEquals(CapsuleKind.Running to false, first.kind to first.pill)
        // Several steps passed: still a dot
        for ((t, said) in listOf(2_000L to "Comparing prices", 4_000L to "Checking shipping", 6_000L to "Placing order")) {
            assertTrue(!shown(model.update(inputs(run("a", running(said))), t)).pill)
        }
        assertTrue(!shown(model.update(inputs(run("a", TaskState.Held(GateReason("paused", "Wait a moment")))), 7_000)).pill)
    }

    @Test fun severalRunsCountOnTheBall() {
        val v = shown(model.update(inputs(run("a", running("x")), run("b", running("y")), run("c", TaskState.Held(GateReason("paused")))), 0))
        assertEquals(3, v.count)
        assertTrue(!v.pill)
    }

    @Test fun needYouStaysAPillUntilTheCardIsOpened() {
        model.update(inputs(run("a", running("x"))), 0)
        val need = shown(model.update(inputs(run("a", confirm)), 100))
        assertEquals(CapsuleKind.NeedConfirm to true, need.kind to need.pill)
        // It does not shrink back by itself, and no next change is scheduled
        assertNull(model.nextChangeAt)
        assertTrue(shown(model.update(inputs(run("a", confirm)), 600_000)).pill)
        // After the card was opened and seen, when collapsed it is a dot (still orange)
        model.update(inputs(run("a", confirm), cardOpen = true), 600_100)
        val ball = shown(model.update(inputs(run("a", confirm)), 600_200))
        assertEquals(CapsuleKind.NeedConfirm to false, ball.kind to ball.pill)
    }

    @Test fun aNewNeedExpandsAgain() {
        model.update(inputs(run("a", confirm)), 0)
        model.update(inputs(run("a", confirm), cardOpen = true), 10)
        assertTrue(!shown(model.update(inputs(run("a", confirm)), 20)).pill)
        // The same item changes to another wait: expand
        val ask = TaskState.WaitingInput("Which colour?")
        assertTrue(shown(model.update(inputs(run("a", ask)), 30)).pill)
        model.update(inputs(run("a", ask), cardOpen = true), 40)
        assertTrue(!shown(model.update(inputs(run("a", ask)), 50)).pill)
        // Another item also needs you: expand, and write "2 need you"
        val two = shown(model.update(inputs(run("a", ask), run("b", takeover, Takeover.Stage.Waiting)), 60))
        assertEquals("2 need you · 2 in total" to true, two.text to two.pill)
    }

    @Test fun aNeedThatComesBackAfterBeingResolvedExpandsAgain() {
        model.update(inputs(run("a", confirm)), 0)
        model.update(inputs(run("a", confirm), cardOpen = true), 10)
        model.update(inputs(run("a", running("x"))), 20)
        assertTrue(shown(model.update(inputs(run("a", confirm)), 30)).pill)
    }

    // ---------- After it is done ----------

    @Test fun doneExpandsThenBallWithBadgeThenGone() {
        model.update(inputs(run("a", running("x"))), 0)
        val done = shown(model.update(inputs(run("a", TaskState.Succeeded("All done"))), 1_000))
        assertEquals(CapsuleKind.Done to true, done.kind to done.pill)
        assertEquals("c-a", done.conversationId)
        assertEquals(1_000 + CapsuleModel.PILL_MS, model.nextChangeAt)
        // The task has been removed from the list and the model remembers it itself; shrinks back to a dot, still done (badge)
        val ball = shown(model.update(inputs(), 1_000 + CapsuleModel.PILL_MS))
        assertEquals(CapsuleKind.Done to false, ball.kind to ball.pill)
        assertEquals(1_000 + CapsuleModel.LINGER_MS, model.nextChangeAt)
        assertEquals(CapsuleView.Hidden, model.update(inputs(), 1_000 + CapsuleModel.LINGER_MS))
    }

    @Test fun afterLingerAlwaysModeReturnsToIdle() {
        model.update(inputs(run("a", TaskState.Failed("Not found", FailKind.GaveUp)), mode = CapsuleMode.Always), 0)
        assertEquals(CapsuleKind.Idle, shown(model.update(inputs(mode = CapsuleMode.Always), CapsuleModel.LINGER_MS)).kind)
    }

    @Test fun endedRunStaysGoneThoughStillListed() {
        // When the task list does not change again, the caller keeps listing that stopped task
        val a = run("a", TaskState.Cancelled)
        assertTrue(shown(model.update(inputs(a), 0)).pill)
        assertEquals(CapsuleView.Hidden, model.update(inputs(a), CapsuleModel.LINGER_MS))
        // Go into Aira and come out again: "Stopped" no longer expands
        assertEquals(CapsuleView.Hidden, model.update(inputs(a, foreground = true), CapsuleModel.LINGER_MS + 1_000))
        assertEquals(CapsuleView.Hidden, model.update(inputs(a), CapsuleModel.LINGER_MS + 2_000))
        assertNull(model.nextChangeAt)
    }

    @Test fun endedWhileHiddenCountsItsTimeToo() {
        // Finished in Aira, and only returned to another app after 10 seconds: no longer appears
        val a = run("a", TaskState.Succeeded("All done"))
        assertEquals(CapsuleView.Hidden, model.update(inputs(a, foreground = true), 0))
        assertEquals(CapsuleView.Hidden, model.update(inputs(a), 60_000))
        assertEquals(CapsuleView.Hidden, model.update(inputs(a), 60_100))
        // The same for one that finished while the screen was off or locked
        val b = run("b", TaskState.Cancelled)
        assertEquals(CapsuleView.Hidden, model.update(inputs(b, interactive = false), 100_000))
        assertEquals(CapsuleView.Hidden, model.update(inputs(b), 200_000))
        assertEquals(CapsuleView.Hidden, model.update(inputs(b), 200_100))
    }

    @Test fun failedAndCancelledHaveTheirLines() {
        assertEquals(CapsuleKind.Failed, shown(CapsuleModel().update(inputs(run("a", TaskState.Failed("x", FailKind.Model))), 0)).kind)
        val stopped = shown(CapsuleModel().update(inputs(run("a", TaskState.Cancelled)), 0))
        assertEquals(CapsuleKind.Cancelled to "Stopped", stopped.kind to stopped.text)
    }

    @Test fun activeTaskOutranksLingeringDone() {
        model.update(inputs(run("a", TaskState.Succeeded("All done"))), 0)
        val v = shown(model.update(inputs(run("b", running("Checking weather"))), 100))
        assertEquals(CapsuleKind.Running, v.kind)
        assertEquals("b", v.runKey)
        // Finished ones do not count in "N in total"
        assertEquals(1, v.count)
    }

    // ---------- While the card is expanded ----------

    @Test fun openCardStopsTheClockForEndedRuns() {
        model.update(inputs(run("a", running("x"))), 0)
        model.update(inputs(run("a", TaskState.Succeeded("All done")), cardOpen = true), 1_000)
        // While expanded: it does not disappear even after a long time, and no next change is scheduled
        val v = shown(model.update(inputs(cardOpen = true), 100_000))
        assertEquals(CapsuleKind.Done, v.kind)
        assertNull(model.nextChangeAt)
        assertEquals(listOf("a"), model.cardRuns().map { it.run.key })
        // After collapsing: seen, so straight away a dot with a badge, and it continues with the remaining time
        val after = shown(model.update(inputs(), 200_000))
        assertEquals(CapsuleKind.Done to false, after.kind to after.pill)
        assertEquals(200_000 + CapsuleModel.LINGER_MS, model.nextChangeAt)
        assertEquals(CapsuleView.Hidden, model.update(inputs(), 200_000 + CapsuleModel.LINGER_MS))
    }

    @Test fun openCardKeepsAlreadyLingeringRunsUntilClosed() {
        model.update(inputs(run("a", TaskState.Succeeded("All done"))), 0)
        model.update(inputs(cardOpen = true), 5_000)
        assertEquals(1, model.cardRuns().size)
        model.update(inputs(cardOpen = true), 1_000_000)
        assertEquals(1, model.cardRuns().size)
        // Time already passed before expanding still counts: after collapsing only LINGER_MS - 5_000 remains
        assertTrue(!shown(model.update(inputs(), 1_000_000)).pill)
        assertEquals(CapsuleView.Hidden, model.update(inputs(), 1_000_000 + CapsuleModel.LINGER_MS - 5_000))
    }

    @Test fun idleIconOpensTheIdleCardAfterAResultHasGone() {
        val a = run("a", TaskState.Cancelled)
        model.update(inputs(a, mode = CapsuleMode.Always), 0)
        assertEquals(CapsuleKind.Idle, shown(model.update(inputs(a, mode = CapsuleMode.Always), CapsuleModel.LINGER_MS)).kind)
        // Opening the idle icon while the caller still lists that stopped task: it is an idle card, not that task
        val v = shown(model.update(inputs(a, mode = CapsuleMode.Always, cardOpen = true), CapsuleModel.LINGER_MS + 60_000))
        assertEquals(CapsuleKind.Idle, v.kind)
        val idle = CardView.Chat("c-b", title = "Book tickets")
        assertEquals(idle, CapsuleCards.of(model.cardRuns(), idle = idle))
    }

    @Test fun deletedConversationsEndedRunsLeaveAtOnce() {
        val a = run("a", TaskState.Cancelled)
        val a2 = CapsuleRun("a2", "c-a", TaskState.Succeeded("All done"))
        val b = run("b", TaskState.Succeeded("All done"))
        val r = run("r", running("Searching"))
        model.update(inputs(a, a2, b, r), 0)
        // All the finished items in this conversation are removed
        model.forget("c-a")
        // In-progress ones stay as before
        model.forget("c-r")
        // They do not come back even if the caller still lists them
        model.update(inputs(a, a2, b, r), 100)
        assertEquals(listOf("r", "b"), model.cardRuns().map { it.run.key })
        model.forget("c-b")
        // One still in progress at deletion shows as usual when it finishes later (when deleting a conversation cannot wait for it to wrap up, the turn it saves on wrap-up would rebuild the conversation)
        val v = shown(model.update(inputs(a, a2, b, run("r", TaskState.Cancelled)), 200))
        assertEquals(CapsuleKind.Cancelled to "c-r", v.kind to v.conversationId)
        assertEquals(listOf("r"), model.cardRuns().map { it.run.key })
    }

    @Test fun deletedConversationLeavesTheOpenCardToo() {
        val a = run("a", TaskState.Cancelled)
        model.update(inputs(a), 0)
        model.update(inputs(a, cardOpen = true), 1_000)
        // Deleted while the card is expanded (clock paused): removed at once, and does not come back after collapsing
        model.forget("c-a")
        assertTrue(model.cardRuns().isEmpty())
        model.update(inputs(a, cardOpen = true), 1_100)
        assertTrue(model.cardRuns().isEmpty())
        assertEquals(CapsuleView.Hidden, model.update(inputs(a), 5_000))
        assertNull(model.nextChangeAt)
    }

    @Test fun cardRunsActiveByPriorityThenEndedNewestFirst() {
        model.update(inputs(run("old", TaskState.Succeeded("a")), run("r", running("Searching"))), 0)
        model.update(inputs(run("new", TaskState.Failed("x", FailKind.Model)), run("r", running("Searching")), run("q", TaskState.WaitingInput("Which one?"))), 10)
        val rows = model.cardRuns()
        assertEquals(listOf("q", "r", "new", "old"), rows.map { it.run.key })
        assertEquals(CapsuleKind.NeedAnswer to "Aira asks: Which one?", rows[0].kind to rows[0].line)
        assertEquals(0L, rows[1].startedAt)
        assertNull(rows[0].startedAt)
        assertEquals(CapsuleKind.Failed, rows[2].kind)
    }

    @Test fun cardRunsKnowTakeoverQueueOrder() {
        model.update(inputs(run("a", takeover, Takeover.Stage.Waiting)), 0)
        model.update(inputs(run("a", takeover, Takeover.Stage.Waiting), run("b", takeover, Takeover.Stage.Waiting)), 10)
        val rows = model.cardRuns().associateBy { it.run.key }
        assertEquals(0 to 1, rows.getValue("a").ahead to rows.getValue("a").behind)
        assertEquals(1 to 0, rows.getValue("b").ahead to rows.getValue("b").behind)
        // The one ahead was handed back: the next one moves to the front
        model.update(inputs(run("a", running("Carry on")), run("b", takeover, Takeover.Stage.Waiting)), 20)
        assertEquals(0, model.cardRuns().first { it.run.key == "b" }.ahead)
    }

    // ---------- Takeover queue ----------

    private fun queued(key: String, ahead: Int, behind: Int, stage: Takeover.Stage = Takeover.Stage.Waiting) =
        run(key, takeover, stage).copy(queueAhead = ahead, queueBehind = behind)

    @Test fun realQueueOrderBeatsFirstSeen() {
        // a appeared first, but b is ahead in the queue: the capsule and the card both talk about b first
        model.update(inputs(queued("a", 1, 0)), 0)
        val v = shown(model.update(inputs(queued("a", 1, 0), queued("b", 0, 1)), 10))
        assertEquals("b", v.runKey)
        val rows = model.cardRuns()
        assertEquals(listOf("b", "a"), rows.map { it.run.key })
        assertEquals(0 to 1, rows[0].ahead to rows[0].behind)
        assertEquals(1 to 0, rows[1].ahead to rows[1].behind)
    }

    @Test fun barCountsWhoIsBehindInTheRealQueue() {
        val v = shown(model.update(inputs(queued("a", 0, 2, Takeover.Stage.HandedOver), queued("b", 1, 1)), 0))
        assertEquals("After this, 2 more are waiting for you", v.detail)
    }

    @Test fun afterHandBackTheNextOneNeedsYouAtOnce() {
        model.update(inputs(queued("a", 0, 1, Takeover.Stage.HandedOver), queued("b", 1, 0)), 0)
        // a is handed back and carries on: b moves to the front and at once becomes "Needs you" (not waiting for the sentence throttle)
        val v = shown(model.update(inputs(run("a", running("Carry on")), queued("b", 0, 0)), 100))
        assertEquals(CapsuleKind.NeedTakeover to "b", v.kind to v.runKey)
        assertEquals(0, model.cardRuns().first { it.run.key == "b" }.ahead)
    }

    // ---------- Translucency ----------

    @Test fun ballFadesAfterIdleButNeverWhenNeedingYouOrExpanded() {
        assertEquals(1f, CapsuleFade.alpha(CapsuleKind.Running, 0, pill = false, idleFor = CapsuleFade.IDLE_MS - 1))
        assertEquals(CapsuleFade.BALL, CapsuleFade.alpha(CapsuleKind.Running, 0, pill = false, idleFor = CapsuleFade.IDLE_MS))
        assertEquals(CapsuleFade.BALL, CapsuleFade.alpha(CapsuleKind.Done, 0, pill = false, idleFor = 60_000))
        // While expanded, needs you, some of the others need you, the "Your turn" bar: does not fade
        assertEquals(1f, CapsuleFade.alpha(CapsuleKind.Done, 0, pill = true, idleFor = 60_000))
        assertEquals(1f, CapsuleFade.alpha(CapsuleKind.NeedConfirm, 1, pill = false, idleFor = 60_000))
        assertEquals(1f, CapsuleFade.alpha(CapsuleKind.Running, 1, pill = false, idleFor = 60_000))
        assertEquals(1f, CapsuleFade.alpha(CapsuleKind.HandedOver, 0, pill = false, idleFor = 60_000))
    }

    @Test fun configuredIdleOpacityNeverDimsAttentionStates() {
        for (opacity in CapsuleIdleOpacity.entries) {
            assertEquals(opacity.alpha, CapsuleFade.alpha(CapsuleKind.Idle, 0, false, 60_000, opacity.alpha))
            assertEquals(opacity.alpha, CapsuleFade.alpha(CapsuleKind.Running, 0, false, 60_000, opacity.alpha))
            assertEquals(1f, CapsuleFade.alpha(CapsuleKind.NeedConfirm, 1, false, 60_000, opacity.alpha))
            assertEquals(1f, CapsuleFade.alpha(CapsuleKind.NeedAnswer, 0, true, 60_000, opacity.alpha))
            assertEquals(1f, CapsuleFade.alpha(CapsuleKind.HandedOver, 0, false, 60_000, opacity.alpha))
        }
    }

    // ---------- Screen reader ----------

    @Test fun ballDescribesItsStatus() {
        assertEquals("Aira is working: Searching toothpaste · 2 in total, tap for details", CapsuleCopy.describe(CapsuleView.Shown(CapsuleKind.Running, "Searching toothpaste · 2 in total", count = 2)))
        assertEquals("Needs your OK: Send, tap to handle", CapsuleCopy.describe(CapsuleView.Shown(CapsuleKind.NeedConfirm, "Needs your OK: Send")))
        assertEquals("Aira: Wait a moment: In queue, tap for details", CapsuleCopy.describe(CapsuleView.Shown(CapsuleKind.Held, "Wait a moment: In queue")))
        assertEquals("Aira Done · tap to see the result", CapsuleCopy.describe(CapsuleView.Shown(CapsuleKind.Done, "Done · tap to see the result")))
        assertEquals(CapsuleCopy.IDLE, CapsuleCopy.describe(CapsuleView.Shown(CapsuleKind.Idle, "")))
    }

    // ---------- Worth a reminder ----------

    private fun notices(n: Int, vararg runs: CapsuleRun, mode: CapsuleMode = CapsuleMode.Always, kept: KeptPage? = null,
        foreground: Boolean = false, interactive: Boolean = true, service: Boolean = true) =
        inputs(*runs, mode = mode, foreground = foreground, interactive = interactive, service = service, kept = kept).copy(notices = n)

    @Test fun noticeShowsOnlyCountOnTheIcon() {
        val v = shown(model.update(notices(3), 0))
        assertEquals(CapsuleKind.Notice, v.kind)
        assertEquals(3, v.count)
        // Nothing is written on the capsule (still less any text from a notification), no expansion, and no timed change
        assertEquals("", v.text)
        assertNull(v.detail)
        assertTrue(!v.pill)
        assertNull(v.runKey)
        assertNull(v.conversationId)
        assertNull(model.nextChangeAt)
        assertTrue(!CapsuleKind.Notice.active && !CapsuleKind.Notice.needsYou)
        // The screen reader says only the count
        assertEquals("Aira, 3 notifications worth a look", CapsuleCopy.describe(v))
        // Back to the idle icon when there are none
        assertEquals(CapsuleKind.Idle, shown(model.update(notices(0), 1)).kind)
    }

    @Test fun noticeRanksAboveIdleBelowEverythingElse() {
        val live = listOf(
            run("a", running("Searching")) to CapsuleKind.Running,
            run("a", takeover, Takeover.Stage.Waiting) to CapsuleKind.NeedTakeover,
            run("a", takeover, Takeover.Stage.HandedOver) to CapsuleKind.HandedOver,
            run("a", confirm) to CapsuleKind.NeedConfirm,
            run("a", TaskState.WaitingInput("Which?", null)) to CapsuleKind.NeedAnswer,
            run("a", TaskState.Held(GateReason("queue", "In queue"))) to CapsuleKind.Held,
            run("a", TaskState.Held(GateReason("pick", "Pick one", needsYou = true))) to CapsuleKind.NeedStep,
        )
        for (mode in listOf(CapsuleMode.Always, CapsuleMode.DuringTasks)) for ((r, kind) in live) {
            assertEquals(kind, shown(CapsuleModel().update(notices(2, r, mode = mode), 0)).kind)
        }
        // Just-finished results (done, failed, stopped) stay first, and only after that is it a reminder
        for (end in listOf(TaskState.Succeeded("All done"), TaskState.Failed("Cannot do", FailKind.Model), TaskState.Cancelled)) {
            val m = CapsuleModel()
            val done = run("a", end)
            assertNotEquals(CapsuleKind.Notice, shown(m.update(notices(2, done), 10)).kind)
            assertEquals(CapsuleKind.Notice, shown(m.update(notices(2, done), 10 + CapsuleModel.LINGER_MS)).kind)
        }
        // The page left running comes before it
        assertEquals(CapsuleKind.KeptPage, shown(CapsuleModel().update(notices(2, kept = kept), 0)).kind)
        assertTrue(CapsuleKind.KeptPage.ordinal < CapsuleKind.Notice.ordinal && CapsuleKind.Notice.ordinal < CapsuleKind.Idle.ordinal)
    }

    @Test fun noticeOnlyWhenAlwaysAndHiddenUnderEveryHideRule() {
        // "Show during tasks" covers only tasks: with no task it does not appear for reminders (the list is reached from the proactive-capability page)
        assertEquals(CapsuleView.Hidden, model.update(notices(2, mode = CapsuleMode.DuringTasks), 0))
        assertEquals(CapsuleView.Hidden, model.update(notices(2, mode = CapsuleMode.Off), 0))
        assertEquals(CapsuleView.Hidden, model.update(notices(2, foreground = true), 0))
        assertEquals(CapsuleView.Hidden, model.update(notices(2, interactive = false), 0))
        assertEquals(CapsuleView.Hidden, model.update(notices(2, service = false), 0))
        assertNull(model.nextChangeAt)
        // With a task it is a task as before
        assertEquals(CapsuleKind.Running, shown(model.update(notices(2, run("a", running("Searching")), mode = CapsuleMode.DuringTasks), 0)).kind)
    }
}

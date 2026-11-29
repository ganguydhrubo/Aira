package com.ganguydhrubo.aira.capsule

import org.junit.Rule
import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.core.agent.DeskTurn
import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.task.SteerNote
import com.ganguydhrubo.aira.task.SteerState
import com.ganguydhrubo.aira.chat.ui.Exchange
import com.ganguydhrubo.aira.chat.ui.ExchangeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsuleThreadTest {
    @get:Rule val texts = PlainTexts()

    private fun turn(user: String, outcome: String, status: String = "succeeded", runId: String? = null, steers: List<String> = emptyList()) =
        Turn(user, outcome, status, runId = runId, steers = steers)

    private fun live(key: String, state: TaskState, kind: CapsuleKind, runId: String? = null, draft: String? = null, line: String = "") = CardRun(
        CapsuleRun(key, "c1", state, goal = "Question $key", runId = runId,
            exchange = Exchange("Question $key", emptyList(), ExchangeStatus.Working, live = true, draft = draft)),
        kind, line,
    )

    private fun texts(t: ChatThread) = t.items.map {
        when (it) {
            is ThreadItem.User -> "You:${it.text}"
            is ThreadItem.Note -> "Note:${it.text}"
            is ThreadItem.Answer -> if (it.cut) "Cut:${it.text}" else "Reply:${it.text}"
        }
    }

    // ---------- How one turn is laid out ----------

    @Test fun chatTurnIsBubbleAndFullAnswer() {
        // The answer keeps its Markdown as is, and the card lays it out
        val t = CapsuleThreads.build(listOf(PastTurn(turn("Are you there", "# Here\n\n**Yes** go ahead\n\n| Item | Value |\n|---|---|\n| a | 1 |\n"))), 10, emptyList())
        assertEquals(listOf("You:Are you there", "Reply:# Here\n\n**Yes** go ahead\n\n| Item | Value |\n|---|---|\n| a | 1 |"), texts(t))
        assertEquals("Are you there", t.title)
    }

    @Test fun appTurnCollapsesToOneLineThenItsAnswer() {
        val past = listOf(
            PastTurn(turn("Buy toothpaste", "Order placed, total ¥19.9", runId = "r1"), places = listOf("Shop")),
            PastTurn(turn("Check train tickets", "No tickets left", status = "failed", runId = "r2"), places = listOf("12306", "Browser", "Map")),
            PastTurn(turn("Send message", "Cancelled", status = "cancelled"), places = listOf("Chat")),
        )
        assertEquals(listOf(
            "You:Buy toothpaste", "Note:✓ Shop · Done", "Reply:Order placed, total ¥19.9",
            "You:Check train tickets", "Note:12306, Browser and more · Didn’t work out", "Reply:No tickets left",
            "You:Send message", "Note:Chat · Stopped",
        ), texts(CapsuleThreads.build(past, 10, emptyList())))
    }

    @Test fun plainChatFailuresSayItAndSteersAreBubbles() {
        val past = listOf(
            PastTurn(turn("Calculate", "Model gave no reply", status = "failed")),
            PastTurn(turn("Write a poem", "Cancelled", status = "cancelled", steers = listOf("Shorter"))),
        )
        assertEquals(listOf("You:Calculate", "Note:Didn’t work out", "Reply:Model gave no reply", "You:Write a poem", "You:Shorter", "Note:Stopped"), texts(CapsuleThreads.build(past, 10, emptyList())))
    }

    // A stopped turn: under the "Stopped" line is the wrap-up; while the wrap-up is still being written it is "Wrapping up what was done..."
    @Test fun deskRepliesAndReportsReadAsRepliesNotFailures() {
        // A reply spoken in the foreground and a foreground report are both normal replies; a report turn has no user message, so no user bubble is drawn; a turn that only dispatched a job and gave no reply leaves no empty answer
        val past = listOf(
            PastTurn(turn("Check the weather", "OK, I will check in the background", status = DeskTurn.STATUS, runId = "desk:1")),
            PastTurn(turn("", "Weather checked: sunny", status = DeskTurn.REPORT_STATUS, runId = "desk:2")),
            PastTurn(turn("Set an alarm", "", status = DeskTurn.STATUS, runId = "desk:3")),
        )
        val t = CapsuleThreads.build(past, 10, emptyList())
        assertEquals(listOf("You:Check the weather", "Reply:OK, I will check in the background", "Reply:Weather checked: sunny", "You:Set an alarm"), texts(t))
        assertTrue(t.items.none { it is ThreadItem.Note })
    }

    @Test fun deskTurnThatCouldNotReplyShowsItsReason() {
        val failed = Turn("Look at this file", "", DeskTurn.STATUS, note = "File not ready", runId = "desk:1")
        assertEquals(listOf("You:Look at this file", "Note:Didn’t work out", "Reply:File not ready"), texts(CapsuleThreads.build(listOf(PastTurn(failed)), 10, emptyList())))
    }

    @Test fun stoppedTurnShowsItsSummaryUnderTheNote() {
        val past = listOf(
            PastTurn(turn("Check settings", "Before stopping I checked network and Bluetooth; display and sound not yet.", status = "cancelled", runId = "r1"), places = listOf("Settings")),
            PastTurn(turn("Write a poem", "Cancelled", status = "cancelled", runId = "r2")),
        )
        assertEquals(listOf(
            "You:Check settings", "Note:Settings · Stopped", "Reply:Before stopping I checked network and Bluetooth; display and sound not yet.",
            "You:Write a poem", "Note:Stopped", "Note:Wrapping up what was done…",
        ), texts(CapsuleThreads.build(past, 10, emptyList(), summarizing = setOf("r2"))))
        // Cannot be written: only that one line is kept
        assertEquals(listOf("You:Write a poem", "Note:Stopped"), texts(CapsuleThreads.build(past.drop(1), 10, emptyList())))
        // The same for an item not yet recorded in the conversation
        val r = live("a", TaskState.Cancelled, CapsuleKind.Cancelled, runId = "r3")
        assertEquals(listOf("You:Question a", "Note:Stopped", "Note:Wrapping up what was done…"),
            texts(CapsuleThreads.build(emptyList(), 10, listOf(r), summarizing = setOf("r3"))))
    }

    @Test fun oldEvidenceSectionIsDropped() {
        val t = CapsuleThreads.build(listOf(PastTurn(turn("When does it open", "Opens at nine\nEvidence: official site"))), 10, emptyList())
        assertEquals(listOf("You:When does it open", "Reply:Opens at nine"), texts(t))
    }

    @Test fun placesAreAppsAndSitesInOrder() {
        fun act(target: String?) = RunEvent.Activity(0, 1, "act", "tap", target)
        val acts = listOf(act("com.shop.app"), act("Site example.com"), act("com.shop.app"), act("ls -l"), act(null), act("/workspace/a.txt"))
        assertEquals(listOf("Shop", "example.com"), CapsuleThreads.places(acts) { if (it == "com.shop.app") "Shop" else it })
    }

    // ---------- The item in progress ----------

    @Test fun streamingAnswerGrowsAfterTheQuestion() {
        val r = live("a", TaskState.Running(1, "n"), CapsuleKind.Running, runId = "ra", draft = "**Today** sunny")
        val t = CapsuleThreads.build(listOf(PastTurn(turn("Hi", "Good morning", runId = "r0"))), 10, listOf(r))
        assertEquals(listOf("You:Hi", "Reply:Good morning", "You:Question a", "Reply:**Today** sunny"), texts(t))
        assertTrue((t.items.last() as ThreadItem.Answer).streaming)
        // No text written yet: say what is being done now
        val thinking = live("a", TaskState.Running(1, "n"), CapsuleKind.Running, line = "Thinking about next step")
        assertEquals(listOf("You:Question a", "Note:Thinking about next step"), texts(CapsuleThreads.build(emptyList(), 10, listOf(thinking))))
    }

    @Test fun liveWaitsShowTheQuestionAndAppLine() {
        val ask = live("a", TaskState.WaitingInput("Large or small?"), CapsuleKind.NeedAnswer)
        assertEquals(listOf("You:Question a", "Reply:Large or small?"), texts(CapsuleThreads.build(emptyList(), 10, listOf(ask))))
        val inApp = live("b", TaskState.Running(2, "n"), CapsuleKind.Running, draft = "Looking")
        assertEquals(listOf("You:Question b", "Note:Shop · Working", "Reply:Looking"),
            texts(CapsuleThreads.build(emptyList(), 10, listOf(inApp)) { listOf("Shop") }))
        val done = live("c", TaskState.Succeeded("All done"), CapsuleKind.Done)
        assertEquals(listOf("You:Question c", "Note:✓ Shop · Done", "Reply:All done"),
            texts(CapsuleThreads.build(emptyList(), 10, listOf(done)) { listOf("Shop") }))
    }

    @Test fun liveTailSkipsWhatIsAlreadyRecorded() {
        val recorded = live("a", TaskState.Succeeded("All done"), CapsuleKind.Done, runId = "r1")
        val notYet = live("b", TaskState.Failed("x", FailKind.Model), CapsuleKind.Failed, runId = "r2")
        val queuedCancel = live("c", TaskState.Cancelled, CapsuleKind.Cancelled)
        val going = live("d", TaskState.Running(1, "n"), CapsuleKind.Running)
        val other = live("e", TaskState.Running(1, "n"), CapsuleKind.Running).let { it.copy(run = it.run.copy(conversationId = "c2")) }
        // Items finished in the card are ordered most recent first; in the exchange the earlier-finished is on top and the in-progress one last
        val tail = CapsuleThreads.liveTail(listOf(going, other, notYet, recorded, queuedCancel), "c1", setOf("r1"))
        assertEquals(listOf("b", "d"), tail.map { it.run.key })
    }

    @Test fun keysStayWhenTheLiveTurnGetsRecorded() {
        val r = live("a", TaskState.Succeeded("All done"), CapsuleKind.Done, runId = "r9")
        val before = CapsuleThreads.build(emptyList(), 10, listOf(r)).items.map { it.key }
        val after = CapsuleThreads.build(listOf(PastTurn(turn("Question a", "All done", runId = "r9"))), 10, emptyList()).items.map { it.key }
        assertEquals(before, after)
    }

    // ---------- Paging and where it rests on opening ----------

    @Test fun latestTenTurnsFirstThenEarlier() {
        val past = (1..25).map { PastTurn(turn("Q$it", "A$it", runId = "r$it")) }
        val first = CapsuleThreads.build(past, CapsuleThreads.PAGE, emptyList())
        assertTrue(first.hasEarlier)
        assertEquals("You:Q16", texts(first).first())
        assertEquals("Q1", first.title)
        val more = CapsuleThreads.build(past, CapsuleThreads.PAGE * 2, emptyList())
        assertEquals("You:Q6", texts(more).first())
        // The turns added at the front are all before: the keys of the original ones do not change, so the list rests where it was
        assertEquals(first.items.map { it.key }, more.items.takeLast(first.items.size).map { it.key })
        val all = CapsuleThreads.build(past, CapsuleThreads.PAGE * 3, emptyList())
        assertTrue(!all.hasEarlier)
        assertEquals(50, all.items.size)
    }

    @Test fun anchorIsTheLatestQuestion() {
        val past = listOf(PastTurn(turn("One", "Alpha")), PastTurn(turn("Two", "Beta\nA very long answer")))
        val t = CapsuleThreads.build(past, 10, emptyList())
        assertEquals(2, t.anchor)
        assertEquals(ThreadItem.User("p1-u0", "Two"), t.items[t.anchor])
        // The in-progress question is last: read from it
        val going = CapsuleThreads.build(past, 10, listOf(live("a", TaskState.Running(1, "n"), CapsuleKind.Running, draft = "Writing")))
        assertEquals("You:Question a", texts(going)[going.anchor])
        assertEquals(0, ChatThread(emptyList()).anchor)
    }

    // Messages interjected while in progress follow the original message, with where they went written below (the same wording as the conversation page); the latest one is where it lands on opening
    @Test fun liveSteersFollowTheGoalWithWhereTheyWent() {
        val base = live("a", TaskState.Running(1, "n"), CapsuleKind.Running, draft = "Writing")
        val run = base.copy(run = base.run.copy(steers = listOf(
            SteerNote("s1", "Change to the day after tomorrow", SteerState.Joined),
            SteerNote("s2", "Also book lunch", SteerState.Received),
        )))
        val t = CapsuleThreads.build(emptyList(), 10, listOf(run))
        val users = t.items.filterIsInstance<ThreadItem.User>()
        assertEquals(listOf("Question a", "Change to the day after tomorrow", "Also book lunch"), users.map { it.text })
        assertEquals(listOf(null, "Added to the current task", "Got it — the next step will adjust the current task"), users.map { it.note })
        assertEquals("You:Also book lunch", texts(t)[t.anchor])
        assertEquals(t.items.size, t.items.map { it.key }.toSet().size)
    }

    @Test fun withdrawnSteersAreNotShown() {
        val base = live("a", TaskState.Running(1, "n"), CapsuleKind.Running)
        val run = base.copy(run = base.run.copy(steers = listOf(
            SteerNote("s1", "Withdrawn message", SteerState.Withdrawn),
            SteerNote("s2", "Kept message", SteerState.Received),
        )))
        val t = CapsuleThreads.build(emptyList(), 10, listOf(run))
        assertEquals(listOf("Question a", "Kept message"), t.items.filterIsInstance<ThreadItem.User>().map { it.text })
    }

    // The reply cut off by an interjection comes before that interjection (as on the conversation page); a recorded turn and an in-progress item are ordered the same way, with no duplicate keys
    @Test fun interruptedReplySitsAboveItsSteer() {
        val past = listOf(PastTurn(Turn("Check weather", "Cloudy tomorrow", "succeeded", runId = "r1",
            steers = listOf("Change to tomorrow", "Also check the day after"), interruptedReplies = listOf("Sunny today, high", ""))))
        assertEquals(listOf("You:Check weather", "Cut:Sunny today, high", "You:Change to tomorrow", "You:Also check the day after", "Reply:Cloudy tomorrow"),
            texts(CapsuleThreads.build(past, 10, emptyList())))

        val base = live("a", TaskState.Running(2, "n"), CapsuleKind.Running, draft = "Tomorrow")
        val run = base.copy(run = base.run.copy(steers = listOf(SteerNote("s1", "Change to tomorrow", SteerState.Joined, interrupted = "Sunny today, high"))))
        val t = CapsuleThreads.build(emptyList(), 10, listOf(run))
        assertEquals(listOf("You:Question a", "Cut:Sunny today, high", "You:Change to tomorrow", "Reply:Tomorrow"), texts(t))
        assertEquals(t.items.size, t.items.map { it.key }.toSet().size)
        assertEquals("You:Change to tomorrow", texts(t)[t.anchor])
    }

    // A reply already finished before the interjection comes before that interjection, in the form of an answer; an interjection not yet handed to the model comes after the answer being written
    @Test fun finishedReplyAndWaitingSteerOrder() {
        val past = listOf(PastTurn(Turn("Check weather", "Cloudy tomorrow", "succeeded", runId = "r1",
            steers = listOf("Change to tomorrow"), finishedReplies = listOf("Sunny today, high 25 degrees."))))
        assertEquals(listOf("You:Check weather", "Reply:Sunny today, high 25 degrees.", "You:Change to tomorrow", "Reply:Cloudy tomorrow"),
            texts(CapsuleThreads.build(past, 10, emptyList())))

        val base = live("a", TaskState.Running(2, "n"), CapsuleKind.Running, draft = "Cloudy")
        val run = base.copy(run = base.run.copy(steers = listOf(
            SteerNote("s1", "Change to tomorrow", SteerState.Joined, finished = "Sunny today"),
            SteerNote("s2", "Keep it short", SteerState.Received),
        )))
        val t = CapsuleThreads.build(emptyList(), 10, listOf(run))
        assertEquals(listOf("You:Question a", "Reply:Sunny today", "You:Change to tomorrow", "Reply:Cloudy", "You:Keep it short"), texts(t))
        assertEquals(t.items.size, t.items.map { it.key }.toSet().size)
        assertEquals("You:Keep it short", texts(t)[t.anchor])
    }
}

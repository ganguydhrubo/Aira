package com.ganguydhrubo.aira.core.frontdesk

import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.GateReason
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.safety.gate.ConfirmationRequest
import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FrontDeskTest {
    /** A fake port that gives only state and queue position; the front desk does not use dispatch, add and the like here. */
    private class FakePort : DeskTaskPort {
        val states = HashMap<String, MutableStateFlow<TaskState>>()
        val positions = HashMap<String, Int>()

        fun add(taskId: String, state: TaskState = TaskState.Idle) = MutableStateFlow(state).also { states[taskId] = it }

        override fun dispatch(words: String, note: String, parentConversation: String): DispatchOutcome = error("unused")
        override fun state(taskId: String): StateFlow<TaskState>? = states[taskId]
        override fun queuePosition(taskId: String): Int? = positions[taskId]
        override fun steer(taskId: String, words: String) = false
        override fun answer(taskId: String, words: String) = false
        override fun cancel(taskId: String) = false
    }

    /** Records the reports received; [online] false means offline; when [gate] is not null every delivery suspends until it lets go (simulating speaking). */
    private class FakeSurface(var online: Boolean = true) : DeskSurface {
        val delivered = mutableListOf<DeskReport>()
        val gates = ArrayDeque<CompletableDeferred<Unit>>()
        var hold = false

        override suspend fun deliver(report: DeskReport): Boolean {
            if (hold) CompletableDeferred<Unit>().also { gates.addLast(it) }.await()
            if (online) delivered += report
            return online
        }
    }

    private class FakeSink : DeskSink {
        val recorded = mutableListOf<Pair<String, DeskReport>>()
        override suspend fun record(conversationId: String, report: DeskReport) {
            recorded += conversationId to report
        }
    }

    private val port = FakePort()
    private val ledger = DeskLedger()
    private val sink = FakeSink()
    private var now = 0L

    private fun TestScope.desk() = FrontDesk("c1", backgroundScope, port, ledger, ReportPolicy(clock = { now }), sink, clock = { now })

    private fun running(narration: String? = null) = TaskState.Running(step = 1, note = "", narration = narration)

    @Test
    fun trackSubscribesAndEmitsReportsToSurface() = runTest {
        val state = port.add("t1")
        val desk = desk()
        val surface = FakeSurface()
        desk.attach(surface)
        desk.track("t1", "Book meeting room")
        runCurrent()

        state.value = TaskState.WaitingInput("What time should I book?", listOf("10 am", "11 am"))
        runCurrent()

        assertEquals(listOf(DeskReport(DeskEvent.NeedsAnswer("t1", "What time should I book?", listOf("10 am", "11 am")), "Book meeting room")), surface.delivered)
        assertTrue(sink.recorded.isEmpty())
        assertEquals(DeskTaskPhase.NeedsYou, desk.active.value.single().state)
    }

    @Test
    fun reportsFallBackToSinkWhenNoSurface() = runTest {
        val state = port.add("t1")
        val desk = desk()
        desk.track("t1", "Book meeting room")
        runCurrent()
        state.value = TaskState.WaitingInput("What time should I book?")
        runCurrent()

        val offline = FakeSurface(online = false)
        desk.attach(offline)
        state.value = TaskState.Failed("All meeting rooms are full", FailKind.GaveUp)
        runCurrent()

        assertEquals(
            listOf(
                "c1" to DeskReport(DeskEvent.NeedsAnswer("t1", "What time should I book?", null), "Book meeting room"),
                "c1" to DeskReport(DeskEvent.Failed("t1", "All meeting rooms are full"), "Book meeting room"),
            ),
            sink.recorded,
        )
        assertTrue(offline.delivered.isEmpty())
    }

    @Test
    fun reportWaitsForCurrentReplyAndIsDeliveredOnce() = runTest {
        val state = port.add("t1")
        val desk = desk()
        val first = FakeSurface().apply { hold = true }
        desk.attach(first)
        desk.track("t1", "Book meeting room")
        runCurrent()

        state.value = running()
        runCurrent()
        state.value = TaskState.WaitingInput("What time should I book?")
        runCurrent()
        state.value = TaskState.WaitingConfirmation(confirmation())
        runCurrent()
        // The first is being said, the other two are queued, and none has been delivered yet.
        assertEquals(1, first.gates.size)
        assertTrue(first.delivered.isEmpty())

        first.gates.removeFirst().complete(Unit)
        runCurrent()
        first.gates.removeFirst().complete(Unit)
        runCurrent()
        assertEquals(
            listOf(DeskEvent.Started("t1"), DeskEvent.NeedsAnswer("t1", "What time should I book?", null)),
            first.delivered.map { it.event },
        )

        // The third is interrupted partway: the entry point that takes over receives it again, and neither the original entry point nor the sink receives it any more.
        val second = FakeSurface()
        desk.attach(second)
        first.gates.removeFirst().completeExceptionally(CancellationException("the user started speaking"))
        runCurrent()
        assertEquals(listOf(DeskEvent.NeedsAction("t1", ActionKind.Confirm)), second.delivered.map { it.event })
        assertEquals(2, first.delivered.size)
        assertTrue(sink.recorded.isEmpty())

        // When interrupted with no new entry point attached, it goes to the sink, likewise only once.
        second.hold = true
        state.value = TaskState.Succeeded("Booked the 10 am meeting room")
        runCurrent()
        desk.attach(FakeSurface(online = false)).close()
        second.gates.removeFirst().completeExceptionally(CancellationException("the user started speaking"))
        runCurrent()
        assertEquals(listOf(DeskEvent.Succeeded("t1", "Booked the 10 am meeting room")), sink.recorded.map { it.second.event })
        assertEquals(1, second.delivered.size)
    }

    // Can see who is attached right now: a newly attached entry point displaces the previous one; the previous one closing its own handle does not affect the new one, and the new one closing frees it up.
    @Test
    fun attachedShowsWhoHoldsTheDesk() = runTest {
        val desk = desk()
        val first = FakeSurface()
        val second = FakeSurface()
        assertEquals(null, desk.attached.value)
        val a = desk.attach(first)
        assertTrue(desk.attached.value === first)
        val b = desk.attach(second)
        a.close()
        assertTrue(desk.attached.value === second)
        b.close()
        assertEquals(null, desk.attached.value)
    }

    @Test
    fun terminalStopsSubscriptionAndActiveDropsAfterDone() = runTest {
        val state = port.add("t1", running("Open calendar"))
        val desk = desk()
        val surface = FakeSurface()
        desk.attach(surface)
        desk.track("t1", "Book meeting room")
        runCurrent()
        assertEquals(DeskTaskView("t1", "Book meeting room", DeskTaskPhase.Running, "Open calendar", null, listOf("Open calendar"), startedAt = 0L, steps = listOf(DeskStep("Open calendar", 0L))), desk.active.value.single())

        state.value = TaskState.Succeeded("Booked")
        runCurrent()
        state.value = TaskState.Failed("Should not be seen again", FailKind.GaveUp)
        runCurrent()

        assertEquals(listOf(DeskEvent.Started("t1"), DeskEvent.Succeeded("t1", "Booked")), surface.delivered.map { it.event })
        assertEquals(DeskTaskPhase.Done, desk.active.value.single().state)
    }

    @Test
    fun activeKeepsLastThreeDistinctCleanedProgressLines() = runTest {
        val state = port.add("t1", running("Open \"Calendar\" [10,20]"))
        val desk = desk()
        desk.track("t1", "Book meeting room")
        runCurrent()
        assertEquals(listOf("Open"), desk.active.value.single().recent)

        // A difference only in coordinates or quoted details is not a new line; a repeated one moves to the end and is not recorded twice.
        for (narration in listOf("Open \"Schedule\" [1,2]", "Find schedule", "Pick a time", "Find schedule", "Fill in title")) {
            state.value = running(narration)
            runCurrent()
        }
        val view = desk.active.value.single()
        assertEquals(listOf("Pick a time", "Find schedule", "Fill in title"), view.recent)
        assertEquals("Fill in title", view.line)

        state.value = TaskState.WaitingInput("Which one should I book?", null)
        runCurrent()
        assertEquals(listOf("Find schedule", "Fill in title", "Which one should I book?"), desk.active.value.single().recent)
    }

    @Test
    fun activeKeepsEveryStepWithItsTimeAndWhatItWaitsOn() = runTest {
        ledger.add(DeskTaskEntry("t1", "Book meeting room", "Book the meeting room for 10 am tomorrow", 0L))
        now = 1_000L
        val state = port.add("t1", running("Open \"Calendar\" [10,20]"))
        val desk = desk()
        desk.track("t1", "Book meeting room")
        runCurrent()
        for ((at, narration) in listOf(3_000L to "Open \"Schedule\" [1,2]", 5_000L to "Find schedule", 9_000L to "Pick a time", 12_000L to "Find schedule")) {
            now = at
            state.value = running(narration)
            runCurrent()
        }
        now = 15_000L
        state.value = TaskState.WaitingInput("Book the \"third floor\" or the \"fifth floor\" room?", listOf("Third floor", "Fifth floor"))
        runCurrent()

        val view = desk.active.value.single()
        assertEquals("Book the meeting room for 10 am tomorrow", view.goal)
        assertEquals(1_000L, view.startedAt)
        // A difference only in details is not a new step; one that comes back after something in between is a new step
        assertEquals(
            listOf(DeskStep("Open", 1_000L), DeskStep("Find schedule", 5_000L), DeskStep("Pick a time", 9_000L), DeskStep("Find schedule", 12_000L),
                DeskStep("Book the or the room?", 15_000L)),
            view.steps,
        )
        assertEquals(DeskNeed("Book the \"third floor\" or the \"fifth floor\" room?", listOf("Third floor", "Fifth floor")), view.need)
        assertEquals(15_000L, view.updatedAt)

        now = 20_000L
        state.value = TaskState.WaitingTakeover("pay", "Please confirm the payment yourself")
        runCurrent()
        assertEquals(DeskNeed("Please confirm the payment yourself", action = ActionKind.Takeover), desk.active.value.single().need)

        state.value = TaskState.Succeeded("x".repeat(DESK_RESULT_MAX_CHARS + 5))
        runCurrent()
        val done = desk.active.value.single()
        assertEquals(null, done.need)
        assertEquals(6, done.steps.size)
    }

    @Test
    fun queuedTaskShowsPositionAndReportsStartWhenItsTurnComes() = runTest {
        val state = port.add("t2", TaskState.Held(GateReason.queued("1 ahead")))
        port.positions["t2"] = 1
        val desk = desk()
        val surface = FakeSurface()
        desk.attach(surface)
        desk.track("t2", "Track parcel")
        runCurrent()
        assertEquals(DeskTaskView("t2", "Track parcel", DeskTaskPhase.Queued, null, 1), desk.active.value.single().copy(line = null))

        port.positions.remove("t2")
        state.value = running()
        runCurrent()
        assertEquals(listOf(DeskEvent.Started("t2")), surface.delivered.map { it.event })
        assertEquals(DeskTaskView("t2", "Track parcel", DeskTaskPhase.Running, null, null, startedAt = 0L), desk.active.value.single())
    }

    /**
     * One just dispatched, not yet taken over by the task service (state still Idle) and not in the start queue: it is starting, not queued.
     * If recorded as queued, the card would first flash "Queued", and the front desk looking at the task board would also tell the user "still queued".
     */
    @Test
    fun startingTaskIsNotShownAsQueued() = runTest {
        val state = port.add("t1")
        val desk = desk()
        desk.track("t1", "View settings home")
        runCurrent()
        assertEquals(DeskTaskView("t1", "View settings home", DeskTaskPhase.Running, null, null, startedAt = 0L), desk.active.value.single())

        state.value = running()
        runCurrent()
        assertEquals(DeskTaskPhase.Running, desk.active.value.single().state)
    }

    /** For a task in the follow-up (dispatched or picked back up) [FrontDesk.tracks] is true; false for one the port does not recognise or that was never handed to it. */
    @Test
    fun tracksOnlyTasksItFollows() = runTest {
        port.add("t1")
        val desk = desk()
        assertFalse(desk.tracks("t1"))
        desk.track("t1", "View settings home")
        desk.track("nope", "Unknown")
        assertTrue(desk.tracks("t1"))
        assertFalse(desk.tracks("nope"))
    }

    /** One predicted to be queued right at dispatch (the port gave its position): while Idle it is still queued, with its position. */
    @Test
    fun idleTaskWithAQueuePositionIsQueued() = runTest {
        port.add("t2")
        port.positions["t2"] = 2
        val desk = desk()
        desk.track("t2", "Track parcel")
        runCurrent()
        assertEquals(DeskTaskView("t2", "Track parcel", DeskTaskPhase.Queued, null, 2), desk.active.value.single())
    }

    @Test
    fun restoreResubscribesRunningTasks() = runTest {
        val live = port.add("t1", running("Open calendar"))
        port.add("t2", TaskState.Succeeded("Found it"))
        port.add("t3", TaskState.Failed("No network", FailKind.GaveUp))
        val entries = listOf(
            DeskTaskEntry("t1", "Book meeting room", "Book me a meeting room", 1),
            DeskTaskEntry("t2", "Track parcel", "Check my parcel", 2),
            DeskTaskEntry("t3", "Check weather", "Tomorrow's weather", 3),
        )
        val desk = desk()
        val surface = FakeSurface()
        desk.attach(surface)
        desk.restore(entries)
        runCurrent()

        assertEquals(
            listOf(DeskTaskPhase.Running, DeskTaskPhase.Done, DeskTaskPhase.Failed),
            desk.active.value.map { it.state },
        )
        assertEquals(listOf("t1", "t2", "t3"), desk.active.value.map { it.taskId })
        assertTrue(surface.delivered.isEmpty())
        assertTrue(sink.recorded.isEmpty())
        assertEquals(entries, ledger.all())

        live.value = TaskState.WaitingInput("What time should I book?")
        runCurrent()
        assertEquals(listOf(DeskReport(DeskEvent.NeedsAnswer("t1", "What time should I book?", null), "Book meeting room")), surface.delivered)
    }

    @Test
    fun trackingATaskThatAlreadyEndedStillReportsItsResult() = runTest {
        port.add("t1", TaskState.Failed("No network", FailKind.GaveUp))
        val desk = desk()
        val surface = FakeSurface()
        desk.attach(surface)
        desk.track("t1", "Check weather")
        runCurrent()

        assertEquals(listOf(DeskReport(DeskEvent.Failed("t1", "No network"), "Check weather")), surface.delivered)
        assertEquals(DeskTaskPhase.Failed, desk.active.value.single().state)
    }

    @Test
    fun trackingTheSameTaskTwiceSubscribesOnce() = runTest {
        val state = port.add("t1")
        val desk = desk()
        val surface = FakeSurface()
        desk.attach(surface)
        desk.track("t1", "Book meeting room")
        desk.track("t1", "Book meeting room")
        runCurrent()
        state.value = TaskState.WaitingInput("What time should I book?")
        runCurrent()

        assertEquals(1, surface.delivered.size)
        assertEquals(1, desk.active.value.size)
        assertTrue(ledger.all().isEmpty())
    }

    private fun confirmation() = ConfirmationRequest(IrrevAction.order, target = "meeting room", content = "10 am", amount = null, app = "chat")
}

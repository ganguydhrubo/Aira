package com.ganguydhrubo.aira.voicecall.ui

import androidx.compose.ui.test.assertCountEquals
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.calls.CallRealtimeSession
import com.ganguydhrubo.aira.calls.VolcRealtimeEvent
import com.ganguydhrubo.aira.calls.VolcRealtimeException
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.voicecall.EndReason
import com.ganguydhrubo.aira.voicecall.VoiceCallAudio
import com.ganguydhrubo.aira.voicecall.VoiceCallAudioRoute
import com.ganguydhrubo.aira.voicecall.VoiceCallError
import com.ganguydhrubo.aira.voicecall.VoiceCallFeed
import com.ganguydhrubo.aira.voicecall.VoiceCallSession
import com.ganguydhrubo.aira.voicecall.VoiceCallState
import com.ganguydhrubo.aira.voicecall.VoiceCallTranscript
import com.ganguydhrubo.aira.voicecall.ECHO_WINDOW_CAPACITY_CHARS
import com.ganguydhrubo.aira.voicecall.RingBuffer
import com.ganguydhrubo.aira.voicecall.VoiceCallRequest
import com.ganguydhrubo.aira.voicecall.VoiceDeskBridge
import com.ganguydhrubo.aira.voicecall.typedDeskResult
import com.ganguydhrubo.aira.core.frontdesk.DeskLedger
import com.ganguydhrubo.aira.core.frontdesk.DeskReport
import com.ganguydhrubo.aira.core.frontdesk.DeskSink
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskPhase
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskPort
import com.ganguydhrubo.aira.core.frontdesk.DeskToolExecutor
import com.ganguydhrubo.aira.core.frontdesk.DispatchOutcome
import com.ganguydhrubo.aira.core.frontdesk.FrontDesk
import com.ganguydhrubo.aira.core.frontdesk.ReportPolicy
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Call page smoke test: a fake audio + fake real-time session are injected (following the hand-written fake pattern of VoiceHoldTest), with no real microphone or real service.
 * The chain: connect -> listen (waveform) -> playback animation -> barge-in -> hang up -> retry -> limit; permission denied -> go to settings; missing credentials -> go to configuration.
 */
@RunWith(AndroidJUnit4::class)
class VoiceCallPageTest {

    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var scope: CoroutineScope

    @Before fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After fun tearDown() {
        scope.cancel()
    }

    /** A fake audio device: an all-green channel, capture blocks fed by the test, recording the number of barge-ins / starts and stops. */
    private class FakeAudio : VoiceCallAudio {
        override val micSilenced = MutableStateFlow(false)
        private val capture = Channel<ShortArray>(Channel.UNLIMITED)
        override val captureChunks: ReceiveChannel<ShortArray> get() = capture
        @Volatile override var onFocusLost: (() -> Unit)? = null
        @Volatile var interruptCount = 0
        @Volatile var focusAbandons = 0

        fun offerChunk(amplitude: Short = 500) {
            check(capture.trySend(ShortArray(320) { amplitude }).isSuccess)
        }

        override fun isTelephonyBusy() = false
        override fun requestCallAudio() = true
        override fun abandonCallAudio() { focusAbandons++ }
        override fun startCapture(inputSource: Int) = true
        override fun stopCapture() {}
        override fun startPlayback() = true
        override suspend fun writePlayback(pcm: ByteArray, byteCount: Int) {}
        override fun interruptPlayback() { interruptCount++ }
        override fun stopPlayback() {}
    }

    /** A fake real-time session: events fed by the test; records tool results. */
    private class FakeRealtime : CallRealtimeSession {
        private val incoming = Channel<VolcRealtimeEvent>(Channel.UNLIMITED)
        override val events: Flow<VolcRealtimeEvent> = flow { for (event in incoming) emit(event) }
        val toolResults = mutableListOf<Pair<String, JsonObject>>()

        fun emit(event: VolcRealtimeEvent) { check(incoming.trySend(event).isSuccess) }
        override fun sendPcm16(bytes: ByteArray, byteCount: Int) = true
        override fun sendGreeting(text: String) = true
        override fun setMuted(muted: Boolean) = true
        override fun sendToolResult(callId: String, result: JsonObject): Boolean {
            toolResults += callId to result
            return true
        }
        override fun close() {}
    }

    /** A fake back office: the Nth dispatch opens tN, the state is taken from the flow of the same name in [flows]; records cancels. */
    private class FakePort(private val flows: Map<String, MutableStateFlow<TaskState>>) : DeskTaskPort {
        private var count = 0
        val cancelled = mutableListOf<String>()
        @Synchronized
        override fun dispatch(words: String, note: String, parentConversation: String): DispatchOutcome =
            DispatchOutcome.Started("t${++count}")
        override fun state(taskId: String): StateFlow<TaskState>? = flows[taskId]
        override fun queuePosition(taskId: String): Int? = null
        override fun steer(taskId: String, words: String) = true
        override fun answer(taskId: String, words: String) = true
        override fun cancel(taskId: String): Boolean { cancelled += taskId; return true }
    }

    /**
     * One fake call: the real session connected to fake devices; [connect] decides whether the connection succeeds or fails (may be called several times, to go with retry).
     * The front desk, bridge and conversation stream are wired just as in production assembly (the back office replaced by [FakePort]).
     * The session starts connecting as soon as it is built, when the test's variables are not assigned yet: [connect] takes this call as the receiver and connects its own [rt], without going through outside variables.
     */
    private inner class Call(
        flows: Map<String, MutableStateFlow<TaskState>> = emptyMap(),
        connect: suspend Call.(Int) -> CallRealtimeSession,
        idleMs: Long? = 600_000L,
    ) {
        val audio = FakeAudio()
        val rt = FakeRealtime()
        val feed = VoiceCallFeed()
        val port = FakePort(flows)
        val transcript = VoiceCallTranscript(
            conversationId = { null },
            appendTurn = { _, _ -> },
        )
        private val ledger = DeskLedger()
        val desk = FrontDesk("conv-1", scope, port, ledger, ReportPolicy(System::currentTimeMillis), object : DeskSink {
            override suspend fun record(conversationId: String, report: DeskReport) {}
        })
        private val echoWindow = RingBuffer<String>(ECHO_WINDOW_CAPACITY_CHARS)
        private val gate = VoiceCallRequest(echoWindow)
        private val executor = DeskToolExecutor(port, ledger, gate, System::currentTimeMillis, "conv-1") {
            desk.track(it.taskId, it.title)
        }
        private val bridge = VoiceDeskBridge(desk, executor, { rt }, { it.title }, echoWindow::append)
        val busy = desk.active.map { views -> views.any { it.state == DeskTaskPhase.Running || it.state == DeskTaskPhase.Queued } }
            .stateIn(scope, SharingStarted.Eagerly, false)
        lateinit var session: VoiceCallSession

        init {
            session = VoiceCallSession(
                scope = scope,
                audio = audio,
                foregroundResumed = MutableStateFlow(true),
                connect = { attempt -> connect(attempt) },
                greeting = "Hello",
                echoWindow = echoWindow,
                requestGate = gate,
                onDeskCall = { callId, name, args -> scope.launch { bridge.onFunctionCall(callId, name, args) } },
                onTypedText = { text ->
                    scope.launch {
                        typedDeskResult(bridge.dispatchTyped(text)).let {
                            transcript.onAssistant(it)
                            feed.onAssistant(it, isFinal = true)
                        }
                        session.onLocalReply()
                    }
                },
                onUserTranscript = { text, isFinal ->
                    feed.onUser(text, isFinal)
                    if (isFinal) transcript.onUser(text)
                },
                onAssistantTranscript = { text, isFinal ->
                    feed.onAssistant(text, isFinal)
                    if (isFinal) transcript.onAssistant(text)
                },
                onAssistantDraft = feed::onAssistantDraft,
                idleMs = idleMs,
            )
            bridge.attach()
            scope.launch { desk.active.collect(feed::onTasks) }
        }
    }

    /**
     * Draw after turning animation off: when the dot ball has animation on every frame asks for the next frame, and a UI test never sees idle (ComposeNotIdle);
     * after it is off the ball is drawn still by form and level, and the form's testTag does not change.
     */
    @androidx.compose.runtime.Composable
    private fun StillTheme(content: @androidx.compose.runtime.Composable () -> Unit) = AiraTheme(reduceMotion = true, content = content)

    private fun show(
        call: Call,
        onCollapse: () -> Unit = {},
        screens: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
        frames: (String) -> StateFlow<android.graphics.Bitmap?>? = { null },
        onOpenTask: (String) -> Unit = {},
        calls: List<com.ganguydhrubo.aira.chat.ConversationCall> = emptyList(),
        onOpenRecord: (String) -> Unit = {},
    ) {
        val audioRoute = VoiceCallAudioRoute(InstrumentationRegistry.getInstrumentation().targetContext)
        val holder = VoiceCallHolder(call.session, call.busy, audioRoute, call.transcript, call.feed, screens, frames)
        compose.setContent {
            StillTheme {
                VoiceCallPage(holder, onCollapse, { onOpenTask(it.taskId) }, calls, onOpenRecord)
            }
        }
    }

    private fun awaitState(session: VoiceCallSession, timeoutMs: Long = 5_000, pred: (VoiceCallState) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (!pred(session.state.value) && SystemClock.uptimeMillis() < deadline) Thread.sleep(20)
        assertTrue("state is ${session.state.value}", pred(session.state.value))
    }

    private fun awaitValue(timeoutMs: Long = 5_000, pred: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (!pred() && SystemClock.uptimeMillis() < deadline) Thread.sleep(20)
        assertTrue(pred())
    }

    /** Waits for a text node to appear (the conversation stream updates asynchronously through the front desk -> feed, and asserting directly may miss it). */
    private fun awaitText(text: String, timeoutMs: Long = 5_000) {
        compose.waitUntil(timeoutMs) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    /** The ball's form is read from the testTag (the dot ball no longer reads English enum names to TalkBack). */
    private fun ballMode(): String? {
        for (mode in listOf("Web", "Globe", "Wave", "Orbits")) {
            if (compose.onAllNodesWithTag("voicecall-ball-" + mode).fetchSemanticsNodes().isNotEmpty()) return mode
        }
        return null
    }

    private fun awaitBall(mode: String) {
        compose.waitUntil(5_000) { ballMode() == mode }
        assertEquals(mode, ballMode())
    }

    /** Connect: feed a quiet first block and wait until Active. */
    private fun reachActive(call: Call) {
        call.audio.offerChunk(amplitude = 100)
        awaitState(call.session) { it is VoiceCallState.Active }
    }

    private fun pcm(sample: Short, bytes: Int): ByteArray {
        val out = ByteArray(bytes)
        for (i in 0 until bytes / 2) {
            out[2 * i] = (sample.toInt() and 0xFF).toByte()
            out[2 * i + 1] = (sample.toInt() shr 8 and 0xFF).toByte()
        }
        return out
    }

    // ---------- connect -> listen -> playback animation -> barge-in -> hang up -> retry -> limit ----------

    @Test fun connectingShowsStatusAndWebBallThenActiveShowsClockAndGlobe() {
        val gate = kotlinx.coroutines.CompletableDeferred<CallRealtimeSession>()
        val call = Call(connect = { gate.await() })
        show(call)
        // Connecting: status word + Web-form ball; the timer has not started
        compose.onNodeWithText("Connecting…").assertIsDisplayed()
        awaitBall("Web")

        // The service connected: check the microphone -> connected
        gate.complete(call.rt)
        reachActive(call)
        compose.onNodeWithText("Listening").assertIsDisplayed()
        // The timer is in the hang-up button and has merged into the button's semantics, so look in the unmerged tree
        compose.onNodeWithTag("voicecall-clock", useUnmergedTree = true).assertTextEquals("0:00")
        awaitBall("Globe")
        call.session.end(EndReason.Hangup)
    }

    @Test fun micLevelSwitchesBallToWave() {
        val call = Call(connect = { rt })
        show(call)
        reachActive(call)
        awaitBall("Globe")
        // The user speaks: a loud capture block comes in, and the ball changes to Wave
        repeat(3) { call.audio.offerChunk(amplitude = 4_000) }
        awaitBall("Wave")
        call.session.end(EndReason.Hangup)
    }

    @Test fun cloudAudioDrivesSpeakerLevelAndWave() {
        val call = Call(connect = { rt })
        show(call)
        reachActive(call)
        awaitBall("Globe")
        // The assistant plays: cloud audio goes into the playback queue, the level rises, and the ball changes to Wave
        call.rt.emit(VolcRealtimeEvent.Audio(pcm(4_000, 4_800)))
        awaitBall("Wave")
        call.session.end(EndReason.Hangup)
    }

    @Test fun workingTaskShowsTaskCardAndStatusLines() {
        // The progress on a task card takes the sentence the task shows to people (narration), not the step note
        val flow = MutableStateFlow<TaskState>(TaskState.Running(1, "open_app", narration = "Opening Settings"))
        val call = Call(mapOf("t1" to flow), connect = { rt })
        show(call)
        reachActive(call)
        // Typed task: first tap the keyboard to expand the input row, and after sending it is dispatched directly, and the task card comes up
        compose.onNodeWithTag("voicecall-keyboard").performClick()
        compose.onNodeWithTag("voicecall-input").performTextInput("turn on dark mode for me")
        compose.onNodeWithTag("voicecall-send").performClick()
        awaitText("Opening Settings")
        // When done: the card wraps up and is marked "Done"
        flow.value = TaskState.Succeeded("Dark mode is on")
        awaitText("Done")
        compose.onNodeWithTag("voicecall-input").assertTextEquals("")
        call.session.end(EndReason.Hangup)
    }

    @Test fun tappingATaskCardOpensItAndViewScreenShowsTheScreenOnTheCallPage() {
        val flow = MutableStateFlow<TaskState>(TaskState.Running(1, "open_app", narration = "Opening Settings"))
        val call = Call(mapOf("t1" to flow), connect = { rt })
        val screens = MutableStateFlow<Set<String>>(emptySet())
        val frame = MutableStateFlow<android.graphics.Bitmap?>(android.graphics.Bitmap.createBitmap(90, 160, android.graphics.Bitmap.Config.ARGB_8888))
        val opened = mutableListOf<String>()
        show(call, screens = screens, frames = { frame }, onOpenTask = { opened += it })
        reachActive(call)
        compose.onNodeWithTag("voicecall-keyboard").performClick()
        compose.onNodeWithTag("voicecall-input").performTextInput("turn on dark mode for me")
        compose.onNodeWithTag("voicecall-send").performClick()
        awaitText("Opening Settings")
        // The screen is not built yet: there is no "View screen"; when it is built it appears
        compose.onAllNodesWithTag("voicecall-task-screen").assertCountEquals(0)
        val taskId = call.feed.items.value.filterIsInstance<com.ganguydhrubo.aira.voicecall.VoiceCallFeedItem.Task>().single().taskId
        screens.value = setOf(taskId)
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("voicecall-task-screen").fetchSemanticsNodes().isNotEmpty() }
        // Tap "View screen": the picture appears on the call page without leaving the call; x closes it
        compose.onNodeWithTag("voicecall-task-screen").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("voicecall-screen-panel").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(opened.isEmpty())
        compose.onNodeWithTag("voicecall-screen-close").performClick()
        compose.onAllNodesWithTag("voicecall-screen-panel").assertCountEquals(0)
        // Tap the card: handed to the host to open that task
        compose.onNodeWithTag("voicecall-task").performClick()
        assertEquals(listOf(taskId), opened)
        // When done "View screen" is no longer shown
        flow.value = TaskState.Succeeded("Dark mode is on")
        awaitText("Done")
        compose.onAllNodesWithTag("voicecall-task-screen").assertCountEquals(0)
        call.session.end(EndReason.Hangup)
    }

    @Test fun bargeInInterruptsPlaybackButNeverCancelsTheRunningTask() {
        // The progress on a task card takes the sentence the task shows to people (narration), not the step note
        val flow = MutableStateFlow<TaskState>(TaskState.Running(1, "open_app", narration = "Opening Settings"))
        val call = Call(mapOf("t1" to flow), connect = { rt })
        show(call)
        reachActive(call)
        compose.onNodeWithTag("voicecall-keyboard").performClick()
        compose.onNodeWithTag("voicecall-input").performTextInput("turn on dark mode for me")
        compose.onNodeWithTag("voicecall-send").performClick()
        awaitText("Opening Settings")
        // The user speaks and interrupts: only playback stops, and the background task runs as usual
        call.rt.emit(VolcRealtimeEvent.UserSpeaking)
        awaitValue { call.audio.interruptCount == 1 }
        assertTrue(call.port.cancelled.isEmpty())
        assertTrue(flow.value is TaskState.Running)
        compose.onAllNodesWithText("Opening Settings").fetchSemanticsNodes().isNotEmpty().let(::assertTrue)
        call.session.end(EndReason.Hangup)
    }

    @Test fun hangupShowsEndedCopy() {
        val call = Call(connect = { rt })
        show(call)
        reachActive(call)
        compose.onNodeWithTag("voicecall-hangup").performClick()
        compose.onNodeWithText("The call has ended").assertIsDisplayed()
        assertTrue(call.session.state.value is VoiceCallState.Ended)
        assertEquals(1, call.audio.focusAbandons)
    }

    @Test fun failureShowsErrorCopyAndRetryRerunsTheFlow() {
        val attempts = AtomicInteger(0)
        val call = Call(connect = {
            if (attempts.incrementAndGet() == 1) throw VolcRealtimeException(VolcRealtimeException.Kind.TIMEOUT) else rt
        })
        show(call)
        // First failure: the error text (one in the top bar status + one in the error card) + retry in place
        awaitText("Connection timed out — try again")
        compose.onNodeWithTag("voicecall-retry").performClick()
        reachActive(call)
        compose.onNodeWithText("Listening").assertIsDisplayed()
        assertEquals(2, attempts.get())
        call.session.end(EndReason.Hangup)
    }

    @Test fun aQuietCallEndsWithItsOwnCopy() {
        val call = Call(connect = { rt }, idleMs = 300L)
        show(call)
        reachActive(call)
        awaitState(call.session) { it == VoiceCallState.Ended(EndReason.Idle, idleMinutes = 1) }
        compose.onNodeWithText("No activity for 1 min — call ended", substring = true).assertIsDisplayed()
    }

    @Test fun collapseInvokesCallback() {
        val collapses = AtomicInteger(0)
        val call = Call(connect = { rt })
        show(call, onCollapse = { collapses.incrementAndGet() })
        reachActive(call)
        compose.onNodeWithTag("voicecall-collapse").performClick()
        assertEquals(1, collapses.get())
        call.session.end(EndReason.Hangup)
    }

    @Test fun theLastCallLinkJumpsToItAndThePageHasNoMenu() {
        val picked = mutableListOf<String>()
        val earlier = com.ganguydhrubo.aira.chat.ConversationCall("old", 1_000L, 61_000L, spoke = true)
        val call = Call(connect = { rt })
        show(call, calls = listOf(earlier), onOpenRecord = { picked += it })
        reachActive(call)
        compose.onNodeWithTag("voicecall-last-call").performClick()
        assertEquals(listOf("old"), picked)
        // The call records and call settings are entered from the top-right "..." of the chat page, and the call page no longer holds "..."
        compose.onNodeWithTag("voicecall-more").assertDoesNotExist()
        call.session.end(EndReason.Hangup)
    }

    // ---------- Permission / credentials gate ----------

    @Test fun permissionGateRequestsThenPointsToSettings() {
        val requests = AtomicInteger(0)
        val settings = AtomicInteger(0)
        var stage by mutableStateOf(VoiceCallGateStage.NeedPermission)
        compose.setContent {
            StillTheme {
                VoiceCallGate(
                    stage,
                    onRequestPermission = { requests.incrementAndGet() },
                    onOpenSettings = { settings.incrementAndGet() },
                    onGoConfigure = {},
                    onCollapse = {},
                )
            }
        }
        compose.onNodeWithText("Voice chat needs the microphone").assertIsDisplayed()
        compose.onNodeWithText("Allow microphone").performClick()
        assertEquals(1, requests.get())
        // The user denied it before: point to system settings instead
        stage = VoiceCallGateStage.PermissionDenied
        compose.onNodeWithText("Open settings").performClick()
        assertEquals(1, settings.get())
    }

    @Test fun credentialsGatePointsToSetup() {
        val setups = AtomicInteger(0)
        compose.setContent {
            StillTheme {
                VoiceCallGate(
                    VoiceCallGateStage.NeedCredentials,
                    onRequestPermission = {},
                    onOpenSettings = {},
                    onGoConfigure = { setups.incrementAndGet() },
                    onCollapse = {},
                )
            }
        }
        compose.onNodeWithText("Set up realtime voice first").assertIsDisplayed()
        compose.onNodeWithText("Set up").performClick()
        assertEquals(1, setups.get())
    }

    @Test fun unsupportedProtocolGateExplainsAndPointsToSetup() {
        val setups = AtomicInteger(0)
        compose.setContent {
            StillTheme {
                VoiceCallGate(
                    VoiceCallGateStage.UnsupportedProtocol,
                    onRequestPermission = {},
                    onOpenSettings = {},
                    onGoConfigure = { setups.incrementAndGet() },
                    onCollapse = {},
                )
            }
        }
        compose.onNodeWithText("Voice chat needs a compatible setup").assertIsDisplayed()
        compose.onNodeWithText("Set up").performClick()
        assertEquals(1, setups.get())
    }
}

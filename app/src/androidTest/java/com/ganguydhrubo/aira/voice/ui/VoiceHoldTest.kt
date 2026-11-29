package com.ganguydhrubo.aira.voice.ui

import android.Manifest
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.voice.SpeechEngineSpec
import com.ganguydhrubo.aira.voice.SpeechEvent
import com.ganguydhrubo.aira.voice.SpeechSession
import com.ganguydhrubo.aira.voice.VoiceSource
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import com.ganguydhrubo.aira.voice.SpeechFailure
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.ganguydhrubo.aira.chat.ui.Composer
import com.ganguydhrubo.aira.chat.ui.ComposerMode

/** Hold to talk on the chat input bar: a long press on the input field raises the "listening" card, and after release the words follow in the input field; swiping up to cancel fills nothing. Uses a fake voice source, not the microphone. */
@RunWith(AndroidJUnit4::class)
class VoiceHoldTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** A fake session: events fed by the test; records the number of releases and cancels. */
    private class FakeSession : SpeechSession {
        val out = Channel<SpeechEvent>(Channel.UNLIMITED)
        override val events: Flow<SpeechEvent> = out.receiveAsFlow()
        override val live = true
        @Volatile var released = 0
        @Volatile var cancelled = 0
        override fun release() { released++ }
        override fun cancel() { cancelled++; out.close() }
    }

    private class FakeVoice : VoiceSource {
        val sessions = mutableListOf<FakeSession>()
        override fun spec(): SpeechEngineSpec = SpeechEngineSpec.System(onDevice = true)
        override fun start(language: String?): SpeechSession = FakeSession().also { sessions += it }
    }

    /** A fake source with an unavailable engine (system recognition not responding); nobody should start a session. */
    private class UnavailableVoice : VoiceSource {
        override fun spec(): SpeechEngineSpec = SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.SystemNoResponse)
        override fun start(language: String?): SpeechSession = error("an unavailable engine must not start a session")
    }

    private val voice = FakeVoice()

    @Before fun grantMic() {
        val inst = InstrumentationRegistry.getInstrumentation()
        inst.uiAutomation.grantRuntimePermission(inst.targetContext.packageName, Manifest.permission.RECORD_AUDIO)
    }

    /** The words sent by "Let go to send"; this path exists only when [composer] is given sendVoice = true. */
    private val voiceSent = mutableListOf<String>()

    private fun composer(text: String = "", sendVoice: Boolean = false, source: VoiceSource = voice) = compose.setContent {
        AiraTheme {
            var t by remember { mutableStateOf(text) }
            Box(Modifier.fillMaxSize()) {
                Composer(
                    Modifier, t, { t = it }, ComposerMode.Idle, hasHistory = false, onSend = {}, onStop = {},
                    voice = source,
                    onVoiceText = { t = com.ganguydhrubo.aira.voice.HoldToTalk.join(t, it) },
                    onVoiceSend = if (sendVoice) ({ voiceSent += com.ganguydhrubo.aira.voice.HoldToTalk.join(t, it); t = "" }) else null,
                )
            }
        }
    }

    private fun waitTag(tag: String) = compose.waitUntil(5_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun waitNoTag(tag: String) = compose.waitUntil(5_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty() }

    /** How far up the finger pressed in the middle of the input field must move to reach inside the "listening" card, y = the card's top edge + [intoCard] (negative means above the card's top edge). */
    private fun liftTo(intoCard: Float): Float {
        val card = compose.onNodeWithTag("voice-listen").fetchSemanticsNode().boundsInRoot
        val field = compose.onNodeWithTag("composer-field").fetchSemanticsNode().boundsInRoot
        return (card.top + intoCard) - field.center.y
    }

    @Test fun holdShowsTheListenCardAndReleaseFillsTheField() {
        composer("Book")
        compose.onNodeWithTag("composer-field").performTouchInput { down(center) }
        waitTag("voice-listen")
        val session = voice.sessions.single()
        session.out.trySend(SpeechEvent.Partial("a ticket", " for tomorrow"))
        // Holding for more than half a second does not count as an accidental touch
        Thread.sleep(700)
        compose.onNodeWithTag("composer-field").performTouchInput { up() }
        compose.waitUntil(5_000) { session.released == 1 }
        session.out.trySend(SpeechEvent.Final("a ticket for tomorrow"))
        session.out.close()
        waitNoTag("voice-listen")
        compose.onNodeWithTag("composer-field").assertTextEquals("Book a ticket for tomorrow")
    }

    @Test fun focusedFieldKeepsLongPressForTheSystem() {
        composer("Book a ticket")
        // A tap: focus and type
        compose.onNodeWithTag("composer-field").performClick()
        compose.onNodeWithTag("composer-field").assertIsFocused()
        // A long press after focusing is the system's text selection and paste, and does not start listening
        compose.onNodeWithTag("composer-field").performTouchInput { down(center) }
        Thread.sleep(800)
        compose.waitForIdle()
        compose.onNodeWithTag("composer-field").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(0, voice.sessions.size)
        assertEquals(0, compose.onAllNodesWithTag("voice-listen").fetchSemanticsNodes().size)
    }

    @Test fun focusedMicButtonFillsTheField() {
        composer("Book")
        compose.onNodeWithTag("composer-field").performClick()
        compose.onNodeWithTag("composer-field").assertIsFocused()
        waitTag("composer-mic")
        compose.onNodeWithTag("composer-mic").performTouchInput { down(center) }
        waitTag("voice-listen")
        val session = voice.sessions.single()
        session.out.trySend(SpeechEvent.Partial("a ticket", " for tomorrow"))
        Thread.sleep(700)
        compose.onNodeWithTag("composer-mic").performTouchInput { up() }
        compose.waitUntil(5_000) { session.released == 1 }
        session.out.trySend(SpeechEvent.Final("a ticket for tomorrow"))
        session.out.close()
        waitNoTag("voice-listen")
        compose.onNodeWithTag("composer-field").assertTextEquals("Book a ticket for tomorrow")
    }

    /** Recording is already allowed but the recognition service still reports a recording error: an explanation pops up (microphone master switch, permission manager); other cases where the microphone cannot start still get one hint as before. */
    @Test fun audioErrorExplainsWhereToCheckButClientErrorKeepsTheOldHint() {
        composer()
        fun failWith(why: SpeechFailure) {
            compose.onNodeWithTag("composer-field").performTouchInput { down(center) }
            waitTag("voice-listen")
            voice.sessions.last().out.trySend(SpeechEvent.Failed(why))
            compose.onNodeWithTag("composer-field").performTouchInput { up() }
        }
        failWith(SpeechFailure.MicUnavailable)
        waitTag("voice-toast")
        compose.onNodeWithText("The microphone isn’t available. Another app may be using it").assertExists()
        assertEquals(0, compose.onAllNodesWithTag("voice-sheet").fetchSemanticsNodes().size)
        failWith(SpeechFailure.AudioError)
        waitTag("voice-sheet")
        compose.onNodeWithText("The microphone still isn’t available").assertExists()
    }

    @Test fun slidingUpCancels() {
        composer()
        compose.onNodeWithTag("composer-field").performTouchInput { down(center) }
        waitTag("voice-listen")
        val session = voice.sessions.single()
        Thread.sleep(700)
        // Only sliding past the card's top edge is cancel (sliding into the card is send directly)
        val dy = liftTo(-40f)
        compose.onNodeWithTag("composer-field").performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, dy)) }
        // Both the input bar and the small capsule above say "Let go to cancel"
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Let go to cancel", useUnmergedTree = true).fetchSemanticsNodes().size == 2 }
        compose.onNodeWithTag("composer-field").performTouchInput { up() }
        compose.waitUntil(5_000) { session.cancelled == 1 }
        assertEquals(0, session.released)
        waitNoTag("voice-listen")
        compose.onNodeWithTag("composer-field").assertTextEquals("")
    }

    @Test fun slidingIntoTheCardSendsWithWhatWasTyped() {
        composer("Book", sendVoice = true)
        compose.onNodeWithTag("composer-field").performTouchInput { down(center) }
        waitTag("voice-listen")
        val session = voice.sessions.single()
        session.out.trySend(SpeechEvent.Partial("a ticket", " for tomorrow"))
        Thread.sleep(700)
        val card = compose.onNodeWithTag("voice-listen").fetchSemanticsNode().boundsInRoot
        val dy = liftTo(card.height / 2)
        compose.onNodeWithTag("composer-field").performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, dy)) }
        compose.onNodeWithText("Let go to send", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("composer-field").performTouchInput { up() }
        compose.waitUntil(5_000) { session.released == 1 }
        session.out.trySend(SpeechEvent.Final("a ticket for tomorrow"))
        session.out.close()
        compose.waitUntil(5_000) { voiceSent.isNotEmpty() }
        assertEquals(listOf("Book a ticket for tomorrow"), voiceSent)
        compose.onNodeWithTag("composer-field").assertTextEquals("")
    }

    @Test fun withoutASendPathTheCardOnlyFills() {
        composer()
        compose.onNodeWithTag("composer-field").performTouchInput { down(center) }
        waitTag("voice-listen")
        val session = voice.sessions.single()
        Thread.sleep(700)
        val card = compose.onNodeWithTag("voice-listen").fetchSemanticsNode().boundsInRoot
        val dy = liftTo(card.height / 2)
        compose.onNodeWithTag("composer-field").performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, dy)) }
        compose.onNodeWithText("Let go to fill in", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("composer-field").performTouchInput { up() }
        compose.waitUntil(5_000) { session.released == 1 }
        session.out.trySend(SpeechEvent.Final("a ticket for tomorrow"))
        session.out.close()
        waitNoTag("voice-listen")
        compose.onNodeWithTag("composer-field").assertTextEquals("a ticket for tomorrow")
    }

    /** The engine is unavailable and the feature still does not disappear: holding as usual pops up the "Voice input isn't ready" explanation page (the reason + the way to choose an engine), and holding keeps the explanation page. */
    @Test fun unavailableEngineHoldShowsTheExplanationSheet() {
        composer(source = UnavailableVoice())
        compose.onNodeWithTag("composer-field").performTouchInput { down(center) }
        waitTag("voice-sheet")
        compose.onNodeWithText("Voice input isn’t ready").assertExists()
        // Holding for more than half a second is a deliberate hold: the explanation page stays and is not dismissed
        Thread.sleep(700)
        compose.onNodeWithTag("composer-field").performTouchInput { up() }
        compose.waitForIdle()
        compose.onNodeWithTag("voice-sheet").assertExists()
    }

    /** When the engine is unavailable a short press is still a tap: even if the explanation page popped up it is dismissed and the input field is focused for typing (plan A holds for the explanation page too). */
    @Test fun unavailableEngineShortHoldFallsBackToTap() {
        composer(source = UnavailableVoice())
        compose.onNodeWithTag("composer-field").performTouchInput { down(center) }
        // 350ms: past the 300ms to start listening (the explanation page has popped up) but under half a second, so releasing must fall back to a tap
        Thread.sleep(350)
        compose.onNodeWithTag("composer-field").performTouchInput { up() }
        waitNoTag("voice-sheet")
        compose.onNodeWithTag("composer-field").assertIsFocused()
    }

    /** Tapping the microphone when the engine is unavailable: the explanation page pops up directly, without the misleading "Hold to talk" hint. */
    @Test fun unavailableEngineMicTapOpensTheSheet() {
        composer(source = UnavailableVoice())
        waitTag("composer-mic")
        compose.onNodeWithTag("composer-mic").performClick()
        waitTag("voice-sheet")
        compose.onNodeWithText("Voice input isn’t ready").assertExists()
    }
}

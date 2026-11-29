package com.ganguydhrubo.aira.voicecall

import com.ganguydhrubo.aira.core.frontdesk.DESK_RESULT_MAX_CHARS
import com.ganguydhrubo.aira.core.frontdesk.DeskEvent
import com.ganguydhrubo.aira.core.frontdesk.DeskReport
import com.ganguydhrubo.aira.i18n.PlainTexts
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Mapping of the call page's error / end / status texts: 8+1 error types and 5 end reasons each get one entry; the Ended(Background) set by a RESUMED timeout also has its own wording. */
class VoiceCallCopyTest {

    @get:Rule val texts = PlainTexts()

    @Test
    fun `each error type has its own text`() {
        assertEquals("The voice credentials were rejected — check the setup", voiceCallErrorText(VoiceCallError.Auth))
        assertEquals("Connection timed out — try again", voiceCallErrorText(VoiceCallError.ConnectTimeout))
        assertEquals("The connection dropped", voiceCallErrorText(VoiceCallError.Disconnected))
        assertEquals("Too many requests — try again shortly", voiceCallErrorText(VoiceCallError.RateLimited))
        assertEquals("The voice service ran into an error", voiceCallErrorText(VoiceCallError.Provider))
        assertEquals("No sound from the microphone", voiceCallErrorText(VoiceCallError.MicSilent))
        assertEquals("Another app is using the audio channel", voiceCallErrorText(VoiceCallError.AudioFocus))
        assertEquals("Playback failed", voiceCallErrorText(VoiceCallError.Playback))
        assertEquals("A phone call is in progress — try again after it ends", voiceCallErrorText(VoiceCallError.Busy))
        assertEquals(VoiceCallError.entries.size, VoiceCallError.entries.map(::voiceCallErrorText).distinct().size)
    }

    @Test
    fun `each end reason has its own text`() {
        assertEquals("Call ended", voiceCallEndText(EndReason.Hangup))
        assertEquals("Ended from the notification", voiceCallEndText(EndReason.Notification))
        assertEquals("A phone call came in — call ended", voiceCallEndText(EndReason.IncomingCall))
        assertEquals("No activity for 5 min — call ended", voiceCallEndText(EndReason.Idle, idleMinutes = 5))
        assertEquals("No activity for 5 min — call ended", voiceCallStatusText(VoiceCallState.Ended(EndReason.Idle, idleMinutes = 5)))
        assertEquals("Return to Aira to continue", voiceCallEndText(EndReason.Background))
        assertEquals(EndReason.entries.size, EndReason.entries.map { voiceCallEndText(it, 5) }.distinct().size)
    }

    @Test
    fun `the in-progress status words`() {
        assertEquals("Connecting…", voiceCallStatusText(VoiceCallState.Connecting))
        assertEquals("Checking the microphone…", voiceCallStatusText(VoiceCallState.MicCheck))
        assertEquals("Connected", voiceCallStatusText(VoiceCallState.Active(1_000L)))
        // The status word of a final state is the end / error text
        assertEquals("Call ended", voiceCallStatusText(VoiceCallState.Ended(EndReason.Hangup)))
        assertEquals("Connection timed out — try again", voiceCallStatusText(VoiceCallState.Failed(VoiceCallError.ConnectTimeout, 1)))
    }

    @Test
    fun `a front-desk report is spoken as one sentence, with the body cut to the limit`() {
        assertEquals("About sushi booking: Done: six, two people", deskReportSpeech(DeskReport(DeskEvent.Succeeded("t1", "six, two people"), "sushi booking")))
        assertEquals("About sushi booking: Asking you: What time?", deskReportSpeech(DeskReport(DeskEvent.NeedsAnswer("t1", "What time?", null), "sushi booking")))
        val long = deskReportSpeech(DeskReport(DeskEvent.Succeeded("t1", "x".repeat(DESK_RESULT_MAX_CHARS)), "sushi booking"))
        assertTrue(long.length <= "About sushi booking: ".length + DESK_RESULT_MAX_CHARS)
    }

    @Test
    fun `the result of a typed dispatch comes back locally`() {
        fun result(status: String) = buildJsonObject { put("status", status) }
        assertEquals("Working on it", typedDeskResult(result("started")))
        assertEquals("Working on it", typedDeskResult(result("queued")))
        assertEquals("Working on it", typedDeskResult(result("already_dispatched")))
        assertEquals("Could not finish it", typedDeskResult(result("failed")))
        assertEquals("Could not finish it", typedDeskResult(result("rejected")))
    }
}

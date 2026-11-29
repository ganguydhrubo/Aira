package com.ganguydhrubo.aira.voicecall

import com.ganguydhrubo.aira.core.agent.Turn as ChatTurn
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCallTaskLinkTest {
    private val saved = listOf(
        ChatTurn("open settings", "opened", "succeeded", runId = "run-1"),
        ChatTurn("check bluetooth too", "checked", "succeeded", runId = "run-2"),
        ChatTurn("thanks", "", "desk"),
    )

    @Test fun `an active task opens the run that is running`() {
        assertEquals("run-3", VoiceCallTaskLink.runFor(DeskTaskPhase.Running, "run-3") { saved })
        assertEquals("run-3", VoiceCallTaskLink.runFor(DeskTaskPhase.NeedsYou, "run-3") { saved })
    }

    @Test fun `an active task with no run yet does not pass off the previous one`() {
        assertNull(VoiceCallTaskLink.runFor(DeskTaskPhase.Running, null) { saved })
    }

    @Test fun `a queued task has not started running, so fall back to the session`() {
        assertNull(VoiceCallTaskLink.runFor(DeskTaskPhase.Queued, "run-3") { saved })
    }

    @Test fun `a finished task opens the most recent run in the session`() {
        assertEquals("run-2", VoiceCallTaskLink.runFor(DeskTaskPhase.Done, null) { saved })
        assertEquals("run-2", VoiceCallTaskLink.runFor(DeskTaskPhase.Failed, null) { saved })
        assertEquals("run-3", VoiceCallTaskLink.runFor(DeskTaskPhase.Cancelled, "run-3") { error("the running one is still there, no need to read storage") })
        assertNull(VoiceCallTaskLink.runFor(DeskTaskPhase.Done, null) { emptyList() })
    }
}

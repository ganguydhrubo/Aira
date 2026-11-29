package com.ganguydhrubo.aira.voice

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HoldToTalkTest {
    /** A fake session: only records how many times release and cancel were called; events are fed by the test directly to [HoldToTalk.onEvent]. */
    private class FakeSession(override val live: Boolean = true, override val unlimited: Boolean = false) : SpeechSession {
        override val events: Flow<SpeechEvent> = emptyFlow()
        var released = 0
        var cancelled = 0
        override fun release() { released++ }
        override fun cancel() { cancelled++ }
    }

    private var now = 0L
    private val hold = HoldToTalk(clock = { now })

    private fun pressed(live: Boolean = true): FakeSession = FakeSession(live).also { hold.press(it) }

    @Test
    fun partialShowsLive() {
        pressed()
        hold.onEvent(SpeechEvent.Partial("ぁあ", "ぃい"))
        val s = hold.state.value as HoldToTalk.State.Listening
        assertEquals("ぁあ", s.stable)
        assertEquals("ぃい", s.tail)
        assertTrue(s.live)
    }

    @Test
    fun releaseGivesDone() {
        val session = pressed()
        now = 2_000
        hold.release()
        assertEquals(1, session.released)
        hold.onEvent(SpeechEvent.Final("ぁあぃい"))
        assertEquals(HoldToTalk.State.Done("ぁあぃい"), hold.state.value)
    }

    @Test
    fun cancelArmedDropsText() {
        val session = pressed()
        now = 2_000
        hold.onEvent(SpeechEvent.Partial("ぁあ", "ぃい"))
        hold.drag(100f, 80f)
        assertTrue((hold.state.value as HoldToTalk.State.Listening).cancelArmed)
        hold.release()
        assertEquals(HoldToTalk.State.Idle, hold.state.value)
        assertEquals(1, session.cancelled)
        assertEquals(0, session.released)
        // A result that arrives late after cancel no longer pops up
        hold.onEvent(SpeechEvent.Final("ぁあぃい"))
        assertEquals(HoldToTalk.State.Idle, hold.state.value)
    }

    @Test
    fun dragBackDisarms() {
        pressed()
        hold.drag(100f, 80f)
        hold.drag(10f, 80f)
        assertFalse((hold.state.value as HoldToTalk.State.Listening).cancelArmed)
    }

    @Test
    fun tooShortIsNoMatch() {
        val session = pressed()
        now = 300
        hold.release()
        // Too short is not handed to the session to convert (a provider's would cost quota): dropped directly and treated as not understood
        assertEquals(0, session.released)
        assertEquals(1, session.cancelled)
        assertEquals(HoldToTalk.State.Problem(null), hold.state.value)
        // A result that arrives late from the session does not overwrite "not understood"
        hold.onEvent(SpeechEvent.Final("ぁあ"))
        assertEquals(HoldToTalk.State.Problem(null), hold.state.value)
    }

    @Test
    fun blankFinalIsNoMatch() {
        val session = pressed()
        now = 2_000
        hold.release()
        assertEquals(1, session.released)
        assertTrue(hold.state.value is HoldToTalk.State.Listening)
        hold.onEvent(SpeechEvent.Final("  "))
        assertEquals(HoldToTalk.State.Problem(null), hold.state.value)
    }

    @Test
    fun minimumIsConfigurable() {
        // When the input bar starts listening the finger has already been down 300ms, so only another 200ms is counted: together under half a second counts as too short
        val short = HoldToTalk(clock = { now }, minMs = 200)
        val session = FakeSession().also { short.press(it) }
        now = 250
        short.release()
        assertEquals(1, session.released)
        assertEquals(0, session.cancelled)
    }

    @Test
    fun maxDurationReleases() {
        val session = pressed()
        now = 30_000
        hold.tick()
        assertEquals(0, session.released)
        assertEquals(30_000L, (hold.state.value as HoldToTalk.State.Listening).elapsedMs)
        now = 60_000
        hold.tick()
        assertEquals(1, session.released)
        // After the limit another tick does not finish again
        now = 61_000
        hold.tick()
        assertEquals(1, session.released)
    }

    // Streaming recognition has no cap: past 60 seconds it keeps listening, does not finish, and finishes only on release
    @Test
    fun unlimitedSessionKeepsListeningPastTheCap() {
        val session = FakeSession(unlimited = true).also { hold.press(it) }
        assertTrue((hold.state.value as HoldToTalk.State.Listening).unlimited)
        now = 180_000
        hold.tick()
        assertEquals(0, session.released)
        assertEquals(180_000L, (hold.state.value as HoldToTalk.State.Listening).elapsedMs)
        hold.release()
        assertEquals(1, session.released)
    }

    @Test
    fun providerShowsConverting() {
        pressed(live = false)
        now = 2_000
        hold.release()
        hold.onEvent(SpeechEvent.Converting)
        assertEquals(HoldToTalk.State.Converting, hold.state.value)
        // A provider's engine may deliver one more volume late: after converting to text it no longer goes back to listening
        hold.onEvent(SpeechEvent.Level(0.5f))
        assertEquals(HoldToTalk.State.Converting, hold.state.value)
        hold.onEvent(SpeechEvent.Final("Hello"))
        assertEquals(HoldToTalk.State.Done("Hello"), hold.state.value)
    }

    @Test
    fun providerConvertsRightOnRelease() {
        val session = pressed(live = false)
        now = 2_000
        hold.release()
        // The recorder takes a short while to stop and the Converting event arrives late; at the moment of release converting to text should already show, without flashing back to the placeholder
        assertEquals(HoldToTalk.State.Converting, hold.state.value)
        assertEquals(1, session.released)
        hold.tick()
        assertEquals(HoldToTalk.State.Converting, hold.state.value)
        hold.onEvent(SpeechEvent.Final(""))
        assertEquals(HoldToTalk.State.Problem(null), hold.state.value)
    }

    @Test
    fun failureSurfaces() {
        pressed()
        hold.onEvent(SpeechEvent.Failed(SpeechFailure.Busy))
        assertEquals(HoldToTalk.State.Problem(SpeechFailure.Busy), hold.state.value)
    }

    @Test
    fun disposeCancels() {
        val session = pressed()
        hold.dispose()
        hold.dispose()
        assertEquals(1, session.cancelled)
        assertEquals(HoldToTalk.State.Idle, hold.state.value)
    }

    @Test
    fun levelMovesWhileListening() {
        pressed()
        hold.onEvent(SpeechEvent.Level(0.7f))
        assertEquals(0.7f, (hold.state.value as HoldToTalk.State.Listening).level, 0.0001f)
    }

    @Test
    fun resetAfterDoneGoesIdle() {
        pressed()
        now = 2_000
        hold.release()
        hold.onEvent(SpeechEvent.Final("ok"))
        hold.reset()
        assertEquals(HoldToTalk.State.Idle, hold.state.value)
    }

    @Test
    fun pressAgainDropsTheOldSession() {
        val first = pressed()
        val second = pressed()
        assertEquals(1, first.cancelled)
        assertEquals(0, second.cancelled)
        assertTrue(hold.state.value is HoldToTalk.State.Listening)
    }

    @Test
    fun earlyFinalWaitsForReleaseThenAppliesOnce() {
        // The phone's built-in recognition ended by itself while the finger is still down: it is not handed out first, and counts only when the finger leaves
        val session = pressed()
        now = 2_000
        hold.onEvent(SpeechEvent.Final("ぁあぃい"))
        val s = hold.state.value as HoldToTalk.State.Listening
        assertTrue(s.ended)
        assertEquals("ぁあぃい", s.stable)
        now = 3_000
        hold.tick()
        assertTrue(hold.state.value is HoldToTalk.State.Listening)
        hold.release()
        assertEquals(HoldToTalk.State.Done("ぁあぃい"), hold.state.value)
        // The session has already ended and no longer finishes; releasing once more does not hand it out again
        assertEquals(0, session.released)
        hold.reset()
        hold.release()
        assertEquals(HoldToTalk.State.Idle, hold.state.value)
    }

    @Test
    fun earlyFinalWithCancelArmedIsDropped() {
        val session = pressed()
        now = 2_000
        hold.drag(100f, 80f)
        hold.onEvent(SpeechEvent.Final("ぁあぃい"))
        assertTrue(hold.state.value is HoldToTalk.State.Listening)
        hold.release()
        assertEquals(HoldToTalk.State.Idle, hold.state.value)
        assertEquals(0, session.released)
    }

    @Test
    fun earlyFinalThenDragToCancelIsDropped() {
        pressed()
        now = 2_000
        hold.onEvent(SpeechEvent.Final("ぁあぃい"))
        hold.drag(100f, 80f)
        assertTrue((hold.state.value as HoldToTalk.State.Listening).cancelArmed)
        hold.release()
        assertEquals(HoldToTalk.State.Idle, hold.state.value)
    }

    @Test
    fun earlyFinalThenDragBackOffCancelIsApplied() {
        pressed()
        now = 2_000
        hold.drag(100f, 80f)
        hold.onEvent(SpeechEvent.Final("ぁあぃい"))
        hold.drag(10f, 80f)
        hold.release()
        assertEquals(HoldToTalk.State.Done("ぁあぃい"), hold.state.value)
    }

    @Test
    fun earlyFailureWithCancelArmedIsDropped() {
        pressed()
        now = 2_000
        hold.armCancel(true)
        hold.onEvent(SpeechEvent.Failed(SpeechFailure.Busy))
        assertTrue((hold.state.value as HoldToTalk.State.Listening).ended)
        hold.release()
        assertEquals(HoldToTalk.State.Idle, hold.state.value)
    }

    @Test
    fun earlyFinalAppliedWhenTimeRunsOut() {
        pressed()
        now = 2_000
        hold.onEvent(SpeechEvent.Final("ok"))
        now = 60_000
        hold.tick()
        assertEquals(HoldToTalk.State.Done("ok"), hold.state.value)
    }

    @Test
    fun pressWhileConvertingDropsTheOldSession() {
        // When provider transcription is stuck and the user presses again: the old segment is cancelled, and the new one is listened to and gives results as usual
        val first = pressed(live = false)
        now = 2_000
        hold.release()
        assertEquals(HoldToTalk.State.Converting, hold.state.value)
        val second = pressed()
        assertEquals(1, first.cancelled)
        assertEquals(0, second.cancelled)
        assertTrue(hold.state.value is HoldToTalk.State.Listening)
        now = 4_000
        hold.release()
        assertEquals(1, second.released)
        hold.onEvent(SpeechEvent.Final("ぅう"))
        assertEquals(HoldToTalk.State.Done("ぅう"), hold.state.value)
    }

    @Test
    fun joinRules() {
        assertEquals("Hello", HoldToTalk.join("", "Hello"))
        assertEquals("ぁあぃい", HoldToTalk.join("ぁあ", "ぃい"))
        assertEquals("book a train", HoldToTalk.join("book", "a train"))
        assertEquals("ぁあ book", HoldToTalk.join("ぁあ", "book"))
        assertEquals("ぇう\uFF0Cぃい", HoldToTalk.join("ぇう\uFF0C", "ぃい"))
        assertEquals("book ", HoldToTalk.join("book ", ""))
        assertEquals("book a", HoldToTalk.join("book ", "a"))
    }

    @Test
    fun sendArmedGivesDoneToSend() {
        val session = pressed()
        now = 2_000
        hold.aim(cancel = false, send = true)
        assertTrue((hold.state.value as HoldToTalk.State.Listening).sendArmed)
        hold.release()
        assertEquals(1, session.released)
        hold.onEvent(SpeechEvent.Final("ぁあぃい"))
        assertEquals(HoldToTalk.State.Done("ぁあぃい", send = true), hold.state.value)
    }

    @Test
    fun sendDisarmedFillsAsBefore() {
        pressed()
        now = 2_000
        hold.aim(cancel = false, send = true)
        hold.aim(cancel = false, send = false)
        hold.release()
        hold.onEvent(SpeechEvent.Final("ぁあぃい"))
        assertEquals(HoldToTalk.State.Done("ぁあぃい", send = false), hold.state.value)
    }

    @Test
    fun sendArmedKeepsPendingResultAndSendsOnRelease() {
        pressed()
        now = 2_000
        // The session ended first while the finger is still down: kept, and sent directly only when released on "Let go to send"
        hold.onEvent(SpeechEvent.Final("ぁあぃい"))
        hold.aim(cancel = false, send = true)
        hold.release()
        assertEquals(HoldToTalk.State.Done("ぁあぃい", send = true), hold.state.value)
    }

    @Test
    fun sendArmedConvertsThenSends() {
        val session = pressed(live = false)
        now = 2_000
        hold.aim(cancel = false, send = true)
        hold.release()
        assertEquals(HoldToTalk.State.Converting, hold.state.value)
        assertEquals(1, session.released)
        hold.onEvent(SpeechEvent.Final("ぁあぃい"))
        assertEquals(HoldToTalk.State.Done("ぁあぃい", send = true), hold.state.value)
    }

    @Test
    fun sendArmedButTooShortIsNoMatch() {
        val session = pressed()
        now = 300
        hold.aim(cancel = false, send = true)
        hold.release()
        assertEquals(HoldToTalk.State.Problem(null), hold.state.value)
        assertEquals(0, session.released)
    }

    @Test
    fun cancelWinsOverSend() {
        val session = pressed()
        now = 2_000
        hold.aim(cancel = true, send = true)
        val s = hold.state.value as HoldToTalk.State.Listening
        assertTrue(s.cancelArmed)
        assertFalse(s.sendArmed)
        hold.release()
        assertEquals(HoldToTalk.State.Idle, hold.state.value)
        assertEquals(1, session.cancelled)
    }

    @Test
    fun nextPressStartsWithoutSend() {
        pressed()
        now = 2_000
        hold.aim(cancel = false, send = true)
        hold.release()
        hold.onEvent(SpeechEvent.Final("ぁあぃい"))
        hold.reset()
        // The previous segment released on "Let go to send" does not affect the next segment
        pressed()
        now = 4_000
        hold.release()
        hold.onEvent(SpeechEvent.Final("えぃぉお"))
        assertEquals(HoldToTalk.State.Done("えぃぉお", send = false), hold.state.value)
    }
}

package com.ganguydhrubo.aira.cap.phone.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackHealthTest {
    @Test
    fun headStallNeedsFrozenHeadAndLiveAudio() {
        val d = ShellCallAudio.PlaybackDiagnostics()
        // No playback head observation and no data: not counted as dead
        assertFalse(d.headStalled(10_000))

        d.recordWrite(480, 1_000)
        d.recordPlaybackHead(0, 1_000)
        // Data is moving, head frozen for 500 ms: not yet at the threshold
        assertFalse(d.headStalled(1_500))
        // Head frozen for a full 1 s: dead
        assertTrue(d.headStalled(2_100))

        // The head moved again: alive
        d.recordPlaybackHead(240, 2_200)
        assertFalse(d.headStalled(2_600))
    }

    @Test
    fun headStallCoversSilentDeathWithUnplayedAudio() {
        val d = ShellCallAudio.PlaybackDiagnostics()
        d.recordWrite(480, 1_000) // 240 frames went into the track
        d.recordPlaybackHead(240, 1_100) // all played
        d.recordWrite(960, 1_200) // another 480 frames went in
        // The data stopped long ago, but the track still holds 480 unplayed frames and the head does not move: silently dead
        assertTrue(d.headStalled(9_000))
    }

    @Test
    fun headStallClearsWhenTrackDrainsEverything() {
        val d = ShellCallAudio.PlaybackDiagnostics()
        d.recordWrite(480, 1_000)
        d.recordPlaybackHead(240, 1_100)
        // Played out, no new data: normal silence, not dead
        assertFalse(d.headStalled(9_000))
    }

    @Test
    fun headStallResetsAcrossFlushEpochs() {
        val d = ShellCallAudio.PlaybackDiagnostics()
        d.recordWrite(480, 1_000)
        d.recordPlaybackHead(0, 1_000)
        assertTrue(d.headStalled(2_100))
        // Interrupting flush: a new epoch, old observations no longer count
        d.recordTrackFlush()
        assertFalse(d.headStalled(3_000))
    }

    @Test
    fun trackQueueAccountsWrittenPrimeAndHead() {
        val d = ShellCallAudio.PlaybackDiagnostics()
        d.recordWrite(960, 100) // 480 frames of data
        d.recordPrime(480) // 240 frames of lead-in silence
        assertEquals(-1L, d.trackQueuedFrames()) // head unknown
        d.recordPlaybackHead(240, 200)
        assertEquals(480 + 240 - 240L, d.trackQueuedFrames())
    }

    @Test
    fun rebuildPolicyThrottlesAndEventuallyGivesUp() {
        val p = ShellCallAudio.PlaybackRebuildPolicy(maxInWindow = 3, windowMs = 15_000, minIntervalMs = 1_000)
        assertFalse(p.throttled(0))
        assertTrue(p.allow(0))
        assertTrue(p.throttled(500))
        assertFalse(p.throttled(1_000))
        assertTrue(p.allow(1_000))
        assertTrue(p.allow(2_000))
        // The 4th within the window: give up, hand back to the system
        assertFalse(p.allow(3_000))
        // After the window slides on it is possible again
        assertTrue(p.allow(16_500))
    }
}

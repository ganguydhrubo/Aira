package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.GateReason
import com.ganguydhrubo.aira.core.agent.TaskState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class KeepAwakeTest {
    private class FakeLock : WakeLockPort {
        var held = false
        override fun acquire() { held = true }
        override fun release() { held = false }
    }

    @Test
    fun holdsWhileRunningAndReleasesAtEnd() = runTest {
        val lock = FakeLock()
        val awake = KeepAwake(lock, backgroundScope)
        awake.onState(TaskState.Running(1, ""))
        assertTrue(lock.held)
        awake.onState(TaskState.Succeeded("ok"))
        assertFalse(lock.held)
    }

    @Test
    fun waitingKeepsScreenOnForGraceThenReleases() = runTest {
        val lock = FakeLock()
        val awake = KeepAwake(lock, backgroundScope)
        awake.onState(TaskState.Running(1, ""))
        awake.onState(TaskState.WaitingTakeover("login", "Please sign in"))
        advanceTimeBy(KeepAwake.GRACE_MS - 1)
        runCurrent()
        assertTrue(lock.held)
        advanceTimeBy(2)
        runCurrent()
        assertFalse(lock.held)

        // The user has handled it and the task keeps running: keep the screen on again
        awake.onState(TaskState.Running(2, ""))
        assertTrue(lock.held)
    }

    @Test
    fun resumingWithinGraceKeepsHolding() = runTest {
        val lock = FakeLock()
        val awake = KeepAwake(lock, backgroundScope)
        awake.onState(TaskState.Running(1, ""))
        awake.onState(TaskState.Held(TaskGate.paused("x")))
        advanceTimeBy(KeepAwake.GRACE_MS / 2)
        awake.onState(TaskState.Running(2, ""))
        advanceTimeBy(KeepAwake.GRACE_MS)
        runCurrent()
        assertTrue(lock.held)
        awake.onState(TaskState.Cancelled)
        assertFalse(lock.held)
    }

    // Queued behind other tasks waiting for a virtual screen: still working, not released after the wait-for-you grace period
    @Test
    fun queuedForDisplayKeepsHolding() = runTest {
        val lock = FakeLock()
        val awake = KeepAwake(lock, backgroundScope)
        awake.onState(TaskState.Held(GateReason.queued("waiting for a screen")))
        assertTrue(lock.held)
        awake.onState(TaskState.Running(1, ""))
        awake.onState(TaskState.Held(GateReason.queued("waiting for a screen")))
        advanceTimeBy(KeepAwake.GRACE_MS * 2)
        runCurrent()
        assertTrue(lock.held)
        awake.onState(TaskState.Running(2, ""))
        awake.onState(TaskState.Succeeded("ok"))
        assertFalse(lock.held)
    }

    @Test
    fun failureAndCancelRelease() = runTest {
        for (end in listOf(TaskState.Failed("x", FailKind.GaveUp), TaskState.Cancelled)) {
            val lock = FakeLock()
            val awake = KeepAwake(lock, backgroundScope)
            awake.onState(TaskState.Running(1, ""))
            awake.onState(end)
            assertFalse(lock.held)
        }
    }

    @Test
    fun noReacquireAfterClose() = runTest {
        val lock = FakeLock()
        val awake = KeepAwake(lock, backgroundScope)
        awake.onState(TaskState.Running(1, ""))
        awake.close()
        assertFalse(lock.held)
        // A late state publish after the task ends must not take the lock back
        awake.onState(TaskState.Running(2, ""))
        assertFalse(lock.held)
    }

    // Two tasks hold one each: take the lock when the first starts, release only when the last ends
    @Test
    fun refCountedAcrossRuns() = runTest {
        val lock = FakeLock()
        val shared = SharedWakeLock(lock)
        val a = KeepAwake(shared.lease(), backgroundScope)
        val b = KeepAwake(shared.lease(), backgroundScope)
        a.onState(TaskState.Running(1, ""))
        b.onState(TaskState.Running(1, ""))
        assertTrue(lock.held)
        a.onState(TaskState.Succeeded("ok"))
        assertTrue(lock.held)
        a.close()
        assertTrue(lock.held)
        b.onState(TaskState.Cancelled)
        assertFalse(lock.held)
        b.onState(TaskState.Running(2, ""))
        assertTrue(lock.held)
        b.close()
        assertFalse(lock.held)
    }

    // A queued task takes over: when the previous one finishes it first takes a hold for the successor and then releases its own; the successor releases after taking its own, so the screen lock never drops in between
    @Test
    fun handoffBridgesToQueuedRun() = runTest {
        val lock = FakeLock()
        val shared = SharedWakeLock(lock)
        val a = KeepAwake(shared.lease(), backgroundScope)
        a.onState(TaskState.Running(1, ""))
        val handoff = shared.lease().also { it.acquire() }
        a.close()
        assertTrue(lock.held)
        val b = KeepAwake(shared.lease(), backgroundScope)
        b.onState(TaskState.Running(0, ""))
        handoff.release()
        assertTrue(lock.held)
        // Releasing twice (once at start, once when the coroutine ends) is not counted twice
        handoff.release()
        assertTrue(lock.held)
        b.close()
        assertFalse(lock.held)
    }

    /** The screen is only kept on, not locked at full brightness: the system dims it as usual when the user does nothing. */
    @Suppress("DEPRECATION")
    @Test
    fun screenLockLetsTheSystemDim() {
        assertEquals(android.os.PowerManager.SCREEN_DIM_WAKE_LOCK, ScreenWakeLock.LEVEL)
    }

    /** The task's CPU lock: taken before the run starts and held after the final state too (result delivered, ledger written), released after the wait-for-you grace period; only close really releases it. */
    @Test
    fun cpuLeaseHoldsThroughEndButNotWhileWaitingOnUser() = runTest {
        val lock = FakeLock()
        val cpu = KeepAwake(lock, backgroundScope, keepThroughEnd = true)
        cpu.onState(TaskState.Idle)
        assertTrue(lock.held)
        cpu.onState(TaskState.Running(1, ""))
        cpu.onState(TaskState.WaitingInput("Which one?"))
        advanceTimeBy(KeepAwake.GRACE_MS + 1)
        runCurrent()
        assertFalse(lock.held)
        cpu.onState(TaskState.Running(2, ""))
        assertTrue(lock.held)
        cpu.onState(TaskState.Succeeded("ok"))
        assertTrue(lock.held)
        cpu.close()
        assertFalse(lock.held)
        cpu.onState(TaskState.Running(3, ""))
        assertFalse(lock.held)
    }

    /** Each task holds its own: releasing one does not affect the other; only releasing the last one truly releases. */
    @Test
    fun sharedCpuLockReleasesOnlyAfterLastLease() {
        val lock = FakeLock()
        val shared = SharedWakeLock(lock)
        val run = shared.lease().also { it.acquire() }
        val workflow = shared.lease().also { it.acquire() }
        run.release()
        run.release()
        assertTrue(lock.held)
        workflow.release()
        assertFalse(lock.held)
    }
}

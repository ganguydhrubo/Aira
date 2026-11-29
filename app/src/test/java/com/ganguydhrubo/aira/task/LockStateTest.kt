package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.agent.TaskState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LockStateTest {
    private var interactive = false
    private var keyguardLocked = true
    private var deviceLocked = true
    private var reads = 0

    private fun TestScope.lockState() = LockState({ reads++; LockState.Reading(interactive, keyguardLocked, deviceLocked) }, backgroundScope)

    private fun TestScope.tick() {
        advanceTimeBy(DeviceStateWatcher.POLL_MS)
        runCurrent()
    }

    // The unlock broadcast arrives before the lock screen is dismissed: the read still says locked, and with no later broadcast it must notice the unlock itself
    @Test fun unlockSeenWithoutAnotherBroadcast() = runTest {
        val lock = lockState()
        val gate = TaskGate(lock.locked, MutableStateFlow(true)) { true }
        val reported = mutableListOf<TaskState?>()
        var passed = false
        launch { gate.pass { reported += it }; passed = true }
        runCurrent()
        assertEquals(TaskState.Held(TaskGate.LOCKED), reported.last())

        interactive = true
        lock.refresh() // SCREEN_ON or USER_PRESENT: screen on, lock screen still showing
        tick()
        assertFalse(passed)
        deviceLocked = false // the device is really unlocked (lock screen gone), no broadcast
        tick()
        assertTrue(passed)
        assertEquals(null, reported.last())

        // No more reads after the unlock is read
        val unlocked = reads
        repeat(10) { tick() }
        assertEquals(unlocked, reads)
    }

    // #638: polling does not stop while the screen is off; even if the screen-on and unlock broadcasts never arrive, it must continue on its own by polling.
    // The old guard used the snapshot from screen-off time (interactive=false) to block rereads, so one missed SCREEN_ON left it stuck forever on "waiting for you to unlock the phone".
    @Test fun screenOnAndUnlockSeenWithoutAnyBroadcast() = runTest {
        val lock = lockState() // screen off, locked
        val gate = TaskGate(lock.locked, MutableStateFlow(true)) { true }
        val reported = mutableListOf<TaskState?>()
        var passed = false
        launch { gate.pass { reported += it }; passed = true }
        runCurrent()
        assertEquals(TaskState.Held(TaskGate.LOCKED), reported.last())

        val dark = reads
        repeat(5) { tick() } // still reading while the screen is off: no broadcast to rely on after it turns on
        assertTrue(reads > dark)
        assertFalse(passed)

        interactive = true // screen on, SCREEN_ON did not arrive
        tick()
        assertFalse(passed) // the device is still locked, do not let it pass
        deviceLocked = false // unlocked, USER_PRESENT did not arrive either
        tick()
        assertTrue(passed)
        assertEquals(null, reported.last())
    }

    // On some ROMs the lock screen is dismissed first (keyguardLocked is already false) while the device is still not unlocked (deviceLocked still true):
    // polling must not stop just because the lock screen is gone, otherwise deviceLocked is never read as false and the task is stuck on "waiting for you to unlock the phone".
    @Test fun unlockSeenWhenKeyguardClearsBeforeDevice() = runTest {
        interactive = true
        keyguardLocked = true
        deviceLocked = true
        val lock = lockState()
        val gate = TaskGate(lock.locked, MutableStateFlow(true)) { true }
        val reported = mutableListOf<TaskState?>()
        var passed = false
        launch { gate.pass { reported += it }; passed = true }
        runCurrent()
        assertEquals(TaskState.Held(TaskGate.LOCKED), reported.last())

        keyguardLocked = false // lock screen goes away first
        tick()
        assertFalse(passed) // the device is still locked, must not let it pass
        deviceLocked = false // the device is really unlocked, no broadcast
        tick()
        assertTrue(passed)
        assertEquals(null, reported.last())
    }

    // Reread once right after subscribing: a missed screen-on/unlock does not have to wait another polling period
    @Test fun staleLockedHealsOnSubscribe() = runTest {
        val lock = lockState() // read at creation: screen off, locked
        interactive = true
        deviceLocked = false // the system has actually turned on and unlocked, but there was no broadcast and no subscriber was reading

        val gate = TaskGate(lock.locked, MutableStateFlow(true)) { true }
        val reported = mutableListOf<TaskState?>()
        var passed = false
        launch { gate.pass { reported += it }; passed = true }
        runCurrent() // subscription starts, reread immediately without waiting for the first 500ms
        assertTrue(passed)
        assertEquals(null, reported.last())
    }

    // Do not read when nobody is watching this state
    @Test fun noReadsWithoutSubscribers() = runTest {
        interactive = true
        val lock = lockState()
        runCurrent()
        val start = reads
        repeat(10) { tick() }
        assertEquals(start, reads)
        assertTrue(lock.locked.value)
    }
}

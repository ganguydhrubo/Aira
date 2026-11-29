package com.ganguydhrubo.aira.core.device.shell

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
/**
 * Projection of the built-in helper when Aira is paused: the pause flag (the only source of truth) is held by the test, and the engine reads it fresh every time;
 * [BuiltinShellEngine.pauseChanged] only notifies it to project again from the flag.
 */
class BuiltinShellEnginePauseTest {
    private class StubPlatform(
        val helper: MutableStateFlow<Any?>,
        var pairedFlag: Boolean = false,
    ) : BuiltinShellPlatform {
        var usbFlag = false
        var currentTransport: ShellTransport = ShellTransport.Auto
        var shizuku: ShizukuPlatformState = ShizukuPlatformState.Unavailable
        var launchGate: CompletableDeferred<Unit>? = null
        var autoAttachOnLaunch = true
        val calls = mutableListOf<String>()

        override fun paired(): Boolean = pairedFlag
        override fun setPaired(paired: Boolean) { pairedFlag = paired }
        var wireless = true
        override fun wirelessDebugging(): Boolean = wireless
        override fun wifiConnected(): Boolean = true
        override suspend fun findPairingPort(timeoutMs: Long): Int? = null
        override fun pair(port: Int, code: String) { calls += "pair $code" }
        override suspend fun launchHelper() {
            calls += "launch"
            launchGate?.await()
            if (autoAttachOnLaunch) {
                helper.value = "helper-${calls.size}"
            }
        }
        override fun stopHelper() {
            calls += "stop"
            helper.value = null
        }
        override fun forget() { calls += "forget" }
        override fun usbStarted(): Boolean = usbFlag
        override fun setUsbStarted(on: Boolean) { usbFlag = on }
        override fun transport(): ShellTransport = currentTransport
        override fun setTransport(transport: ShellTransport) { currentTransport = transport }
        override fun shizukuState(): ShizukuPlatformState = shizuku
    }

    /** The pause flag, held outside the engine like a persistent switch on a real phone. */
    private var pausedFlag = false

    private fun BuiltinShellEngine.pause() { pausedFlag = true; pauseChanged() }
    private fun BuiltinShellEngine.resume() { pausedFlag = false; pauseChanged() }

    private fun TestScope.makeEngine(paired: Boolean = false, initialHelper: Any? = null, autoOn: ((StubPlatform) -> WirelessDebuggingAutoOn)? = null): Pair<BuiltinShellEngine, StubPlatform> {
        val helper = MutableStateFlow(initialHelper)
        val platform = StubPlatform(helper, pairedFlag = paired)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val engine = BuiltinShellEngine(
            platform = platform,
            helper = helper,
            scope = CoroutineScope(SupervisorJob() + dispatcher),
            io = dispatcher,
            graceMs = 0,
            pausedFlag = { pausedFlag },
            autoOn = autoOn?.invoke(platform),
        )
        return engine to platform
    }

    @Test
    fun pauseStopsHelperAndWatchdogWithoutForgetting() = runTest {
        val (e, platform) = makeEngine(paired = true, initialHelper = "first")
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Running, e.status.value)

        e.pause()
        assertEquals(BuiltinShellStatus.Paused, e.status.value)
        assertTrue(e.paused)
        assertTrue(e.paired)
        assertEquals(listOf("stop"), platform.calls.filter { it == "stop" })
        assertFalse(platform.calls.any { it == "forget" })

        advanceUntilIdle()
        e.need()
        e.retry()
        e.wifiAvailable()
        e.wirelessDebuggingChanged()
        advanceUntilIdle()
        assertEquals(0, platform.calls.count { it == "launch" })
        assertEquals(BuiltinShellStatus.Paused, e.status.value)
    }

    @Test
    fun resumeReconnectsWithSavedPairing() = runTest {
        val (e, platform) = makeEngine(paired = true, initialHelper = "first")
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Running, e.status.value)

        e.pause()
        assertEquals(BuiltinShellStatus.Paused, e.status.value)
        e.resume()
        assertFalse(e.paused)
        advanceUntilIdle()
        assertEquals(1, platform.calls.count { it == "launch" })
        assertEquals(BuiltinShellStatus.Running, e.status.value)
        assertFalse(platform.calls.any { it.startsWith("pair ") })
    }

    @Test
    fun pauseBeforeStartKeepsHelperStopped() = runTest {
        val (e, platform) = makeEngine(paired = true)
        e.pause()
        e.start()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Paused, e.status.value)
        assertEquals(0, platform.calls.count { it == "launch" })

        e.resume()
        advanceUntilIdle()
        assertEquals(1, platform.calls.count { it == "launch" })
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    @Test
    fun resumeWithoutPairingDoesNotLaunch() = runTest {
        val (e, platform) = makeEngine(paired = false)
        e.pause()
        e.resume()
        advanceUntilIdle()
        assertEquals(0, platform.calls.count { it == "launch" })
        assertEquals(BuiltinShellStatus.NotPaired, e.status.value)
    }

    @Test
    fun pauseDuringInFlightLaunchStopsLateAttachingHelper() = runTest {
        val (e, platform) = makeEngine(paired = true)
        val gate = CompletableDeferred<Unit>()
        platform.launchGate = gate
        platform.autoAttachOnLaunch = false

        e.start()
        runCurrent()
        assertEquals(1, platform.calls.count { it == "launch" })

        e.pause()
        assertEquals(BuiltinShellStatus.Paused, e.status.value)
        assertEquals(1, platform.calls.count { it == "stop" })

        gate.complete(Unit)
        runCurrent()
        platform.helper.value = "late-helper"
        advanceUntilIdle()

        assertTrue(platform.calls.count { it == "stop" } >= 2)
        assertNull(platform.helper.value)
        assertEquals(BuiltinShellStatus.Paused, e.status.value)
    }

    @Test
    fun shizukuChangedAndSelectTransportWhilePausedKeepPausedStatus() = runTest {
        val (e, platform) = makeEngine(paired = false)
        platform.currentTransport = ShellTransport.Auto
        platform.shizuku = ShizukuPlatformState(installed = true, running = false, permissionGranted = false)
        e.start()
        advanceUntilIdle()

        e.pause()
        assertEquals(BuiltinShellStatus.Paused, e.status.value)

        e.shizukuChanged()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Paused, e.status.value)

        e.selectTransport(ShellTransport.Shizuku)
        advanceUntilIdle()
        assertEquals(ShellTransport.Shizuku, platform.currentTransport)
        assertEquals(BuiltinShellStatus.Paused, e.status.value)

        e.shizukuChanged()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Paused, e.status.value)
        assertEquals(0, platform.calls.count { it == "launch" })
    }

    @Test
    fun persistedPauseFlagGatesWatchdogFromStartupAndBlocksDiscoveryAndPairing() = runTest {
        pausedFlag = true
        val (e, platform) = makeEngine(paired = true)
        assertEquals(BuiltinShellStatus.Paused, e.status.value)
        assertTrue(e.paused)

        e.start()
        advanceUntilIdle()
        assertEquals(0, platform.calls.count { it == "launch" })
        assertEquals(BuiltinShellStatus.Paused, e.status.value)

        e.need()
        e.shizukuChanged()
        e.startDiscovery()
        e.startPairing("123456", 37000)
        advanceUntilIdle()
        assertEquals(0, platform.calls.count { it == "launch" })
        assertEquals(0, platform.calls.count { it.startsWith("pair ") })
        assertEquals(PairingDiscovery.Idle, e.pairingDiscovery.value)
        assertEquals(BuiltinShellStatus.Paused, e.status.value)

        e.resume()
        advanceUntilIdle()
        assertEquals(1, platform.calls.count { it == "launch" })
        assertEquals(BuiltinShellStatus.Running, e.status.value)
    }

    @Test
    fun lateHandoffAfterFlagFlipsIsStoppedEvenBeforeTheEngineIsNotified() = runTest {
        // The flag is already written as "paused", and before the engine is notified a helper happens to hand over from the computer side: the engine reads the flag fresh and stops it on the spot.
        val (e, platform) = makeEngine(paired = true)
        platform.autoAttachOnLaunch = false
        e.start()
        advanceUntilIdle()

        pausedFlag = true
        platform.helper.value = "late-helper"
        advanceUntilIdle()

        assertNull(platform.helper.value)
        assertEquals(BuiltinShellStatus.Paused, e.status.value)
        e.retry()
        advanceUntilIdle()
        assertEquals(BuiltinShellStatus.Paused, e.status.value)
    }

    @Test
    fun resumeKeepsPairingAndNeverAsksForANewCode() = runTest {
        val (e, platform) = makeEngine(paired = true, initialHelper = "first")
        e.start()
        advanceUntilIdle()
        e.pause()
        advanceUntilIdle()
        assertTrue(e.paired)
        e.resume()
        advanceUntilIdle()
        assertTrue(e.paired)
        assertTrue(platform.pairedFlag)
        assertFalse(platform.calls.any { it == "forget" || it.startsWith("pair ") })
    }

    private var switchOffWrites = 0

    /** Turn on wireless debugging for the user: what is written is the fake platform's switch. */
    private fun TestScope.autoOn(platform: StubPlatform) = WirelessDebuggingAutoOn(
        wants = { true }, canWrite = { true },
        read = { platform.wireless },
        write = { platform.wireless = true; true },
        writeOff = { switchOffWrites++; platform.wireless = false; true },
        now = { testScheduler.currentTime },
    )

    @Test
    fun pauseWhileWaitingForWirelessDebuggingAbortsAndTurnsItBackOff() = runTest {
        val (e, platform) = makeEngine(paired = true, autoOn = { autoOn(it) })
        platform.wireless = false
        e.start()
        runCurrent()
        // Wireless debugging has been written on and is waiting for the system to process (has not gone to connect yet)
        assertTrue(platform.wireless)
        assertEquals(0, platform.calls.count { it == "launch" })

        e.pause()
        advanceUntilIdle()

        assertEquals(0, platform.calls.count { it == "launch" })
        assertFalse(platform.wireless)
        assertEquals(1, switchOffWrites)
        assertEquals(BuiltinShellStatus.Paused, e.status.value)
        assertTrue(e.paired)
    }

    @Test
    fun pauseMidConnectAfterTurningWirelessOnStopsAndTurnsItBackOff() = runTest {
        val (e, platform) = makeEngine(paired = true, autoOn = { autoOn(it) })
        platform.wireless = false
        val gate = CompletableDeferred<Unit>()
        platform.launchGate = gate
        e.start()
        advanceTimeBy(WirelessDebuggingAutoOn.SETTLE_MS + 1_000)
        runCurrent()
        assertEquals(1, platform.calls.count { it == "launch" })

        e.pause()
        gate.complete(Unit)
        advanceUntilIdle()

        assertNull(platform.helper.value)
        assertFalse(platform.wireless)
        assertEquals(BuiltinShellStatus.Paused, e.status.value)
    }

    @Test
    fun pauseWithoutTurningWirelessOnLeavesTheSwitchAlone() = runTest {
        // Wireless debugging was on all along: when pausing interrupts the connection it is not touched (turning it off is the pause page's business).
        val (e, platform) = makeEngine(paired = true, autoOn = { autoOn(it) })
        val gate = CompletableDeferred<Unit>()
        platform.launchGate = gate
        e.start()
        runCurrent()
        e.pause()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(0, switchOffWrites)
        assertEquals(BuiltinShellStatus.Paused, e.status.value)
    }
}

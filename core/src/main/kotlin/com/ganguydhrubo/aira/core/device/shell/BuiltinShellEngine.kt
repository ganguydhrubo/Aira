package com.ganguydhrubo.aira.core.device.shell

import com.ganguydhrubo.aira.core.device.adb.AdbConnectionException
import com.ganguydhrubo.aira.core.device.adb.AdbKeyUnreadableException
import com.ganguydhrubo.aira.core.device.adb.AdbPairingException
import com.ganguydhrubo.aira.core.device.adb.AdbServiceTypes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The platform capabilities the engine needs. Blocking calls run on the IO dispatcher. */
interface BuiltinShellPlatform {
    fun paired(): Boolean
    fun setPaired(paired: Boolean)
    /** The wireless debugging switch; null when it cannot be read (this does not stop things going on). */
    fun wirelessDebugging(): Boolean?
    fun wifiConnected(): Boolean
    suspend fun findPairingPort(timeoutMs: Long): Int?
    /** Pairs with the pairing code; throws [AdbPairingException] on failure. */
    fun pair(port: Int, code: String)
    /** Connects to the local adbd and starts the helper (does not wait for the handoff); throws [AdbConnectionException] on failure, or [AdbKeyUnreadableException] when the stored key cannot be read. */
    suspend fun launchHelper()
    /** Makes the running helper undo its changes and exit; does nothing if there is none. */
    fun stopHelper()
    /** Deletes the pairing key and the handoff nonces; also turns off "start with root" (unpairing means stopping phone operation, and the watchdog must not bring the helper back through su). */
    fun forget()
    /** The helper was accepted while not paired (started from a computer over USB): once it stops, tell the user how to start it again instead of treating it as never set up. Persisted. */
    fun usbStarted(): Boolean
    fun setUsbStarted(on: Boolean)
    /** Whether "start with root" can be used right now (the user's switch, whether su exists, su's last answer); by default there is no such path. */
    fun rootStart(): RootStart = RootStart.Off
    /**
     * Starts the helper as the shell user through su (does not wait for the handoff) and returns su's answer: with [SuAnswer.Granted] the helper is already starting and the engine waits for the handoff;
     * null when su can no longer be found on the phone. Failure throws (treated as unknown cause).
     */
    suspend fun launchHelperAsRoot(): SuAnswer? = null
    /** Records su's answer, persisted; null forgets the last refusal (the user tapped retry). */
    fun setRootAnswer(answer: SuAnswer?) {}
    /** The user explicitly tapped retry after a Root failure. Returns true when the platform has started an asynchronous authorisation, and it will notify the engine when done. */
    fun requestRootStart(): Boolean = false
    /** The currently selected start channel; default [ShellTransport.Auto]. */
    fun transport(): ShellTransport = ShellTransport.Auto
    /** Persists and updates the start channel choice. */
    fun setTransport(transport: ShellTransport) {}
    /** Shizuku's install, running and authorisation state right now; by default unavailable. */
    fun shizukuState(): ShizukuPlatformState = ShizukuPlatformState.Unavailable
    /** Starts the helper through Shizuku (does not wait for the handoff); returns null on success and the concrete reason on failure. */
    suspend fun launchHelperViaShizuku(): BuiltinShellFailure? = BuiltinShellFailure.ShizukuNotRunning
}

/** The interval for the watchdog restarting the helper: after the nth failure wait base*2^(n-1), capped at [maxMs]; after [maxAttempts] consecutive failures stop and wait for the user or a switch change. */
data class Backoff(val baseMs: Long = 2_000, val maxMs: Long = 60_000, val maxAttempts: Int = 5) {
    fun delayAfter(failures: Int): Long? {
        if (failures >= maxAttempts) return null
        return (baseMs shl (failures - 1).coerceIn(0, 20)).coerceAtMost(maxMs)
    }
}

object BuiltinShellFailures {
    fun ofPairing(reason: AdbPairingException.Reason) = when (reason) {
        AdbPairingException.Reason.WRONG_CODE -> BuiltinShellFailure.WrongCode
        // The pairing port cannot be reached: the pairing window has closed (the port disappears with the window)
        AdbPairingException.Reason.CONNECT_FAILED -> BuiltinShellFailure.PairingWindowClosed
        AdbPairingException.Reason.TLS_FAILED, AdbPairingException.Reason.PROTOCOL -> BuiltinShellFailure.Unknown
        AdbPairingException.Reason.NOT_LOCAL -> BuiltinShellFailure.NotLocal
    }

    fun ofConnection(reason: AdbConnectionException.Reason) = when (reason) {
        AdbConnectionException.Reason.UNAUTHORIZED -> BuiltinShellFailure.AuthorizationRevoked
        AdbConnectionException.Reason.NOT_LOCAL -> BuiltinShellFailure.NotLocal
        AdbConnectionException.Reason.CONNECT_FAILED,
        AdbConnectionException.Reason.TLS_FAILED,
        AdbConnectionException.Reason.PROTOCOL -> BuiltinShellFailure.ConnectFailed
    }

    /** Whether the watchdog trying again by itself helps: a revoked key, an invalid address, no Wi-Fi, or missing Shizuku / authorisation has to wait for the user or a switch change. */
    fun retryable(f: BuiltinShellFailure) = f == BuiltinShellFailure.ConnectFailed ||
        f == BuiltinShellFailure.HelperStartFailed || f == BuiltinShellFailure.ShizukuBindFailed ||
        f == BuiltinShellFailure.Unknown
}

/**
 * State and watchdog of the built-in helper. When [helper] has a value, the helper's Binder is in hand (Running);
 * when it does not: if Aira can start one itself (the user turned on "start with root" and it is usable, or it has been paired) it first waits [graceMs] (a helper that is still alive hands over by itself once the Aira process is up),
 * then starts one: first through su (see [BuiltinShellPlatform.rootStart]), and if that fails or is off, through adbd; failures retry per [backoff].
 * When su refuses or does not answer, that is recorded and it does not ask again by itself; it waits for the user to tap retry.
 * When wireless debugging is off at the time of starting the helper, [autoOn] turns it on for the user first (conditions and stop rules in [WirelessDebuggingAutoOn]).
 */
class BuiltinShellEngine(
    private val platform: BuiltinShellPlatform,
    private val helper: StateFlow<Any?>,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val backoff: Backoff = Backoff(),
    private val graceMs: Long = 3_000,
    private val handoffTimeoutMs: Long = 15_000,
    private val discoveryTimeoutMs: Long = 10 * 60_000L,
    private val pairingPortTimeoutMs: Long = 5_000,
    private val autoOn: WirelessDebuggingAutoOn? = null,
    /**
     * Whether the user paused Aira: reads the persisted pause flag, which is the only source of truth; the engine keeps no second copy.
     * It is read again at every asynchronous handoff point (before and after starting the helper, watchdog retries, a Binder handed over).
     */
    private val pausedFlag: () -> Boolean = { false },
) : BuiltinShellControl {
    private val _status = MutableStateFlow(initialStatus())
    override val status: StateFlow<BuiltinShellStatus> = _status.asStateFlow()
    private val _discovery = MutableStateFlow<PairingDiscovery>(PairingDiscovery.Idle)
    override val pairingDiscovery: StateFlow<PairingDiscovery> = _discovery.asStateFlow()

    /** Exception class and description of the latest pairing or connection failure (for diagnostics, original text not masked); cleared once connected. */
    @Volatile var lastError: String? = null
        private set

    private val launchLock = Mutex()
    /** The start of the helper in progress (holds [launchLock]); cancelled on pause. */
    @Volatile private var launchJob: Job? = null
    /** This start turned on wireless debugging for the user; read and written only while holding [launchLock]. */
    private var turnedOnThisLaunch = false
    private var failures = 0
    private var retryJob: Job? = null
    private var discoveryJob: Job? = null
    private var pendingImmediate = false
    private var started = false

    override val paused: Boolean get() = pausedFlag()

    /**
     * The pause flag changed: project the state again from it.
     * Paused: cancel queued retries and pairing discovery, stop the running helper, and the watchdog no longer brings it back;
     * [BuiltinShellPlatform.forget] is not called -- the pairing key, port cache and the "paired" flag all stay.
     * Resumed: reconnect with the existing pairing (a helper still in hand counts as running); if never paired and it cannot start, go back to the not-set-up state and the UI guides pairing.
     */
    override fun pauseChanged() {
        if (pausedFlag()) {
            synchronized(this) {
                retryJob?.cancel()
                retryJob = null
                pendingImmediate = false
                discoveryJob?.cancel()
                discoveryJob = null
            }
            // Cancel the one being started too: it may be waiting for wireless debugging to turn on or for the handoff, and when it finishes it turns off the wireless debugging it turned on for the user
            launchJob?.cancel()
            _discovery.value = PairingDiscovery.Idle
            runCatching { platform.stopHelper() }
            _status.value = BuiltinShellStatus.Paused
            return
        }
        if (_status.value != BuiltinShellStatus.Paused) return
        synchronized(this) { failures = 0 }
        when {
            helper.value != null -> _status.value = BuiltinShellStatus.Running
            selfStart() -> {
                _status.value = BuiltinShellStatus.Connecting
                schedule(0)
            }
            else -> _status.value = idleStatus()
        }
    }

    override val paired: Boolean get() = platform.paired()

    override val transport: ShellTransport get() = platform.transport()

    override val shizukuStart: Boolean
        get() = platform.transport() != ShellTransport.WirelessDebugging && platform.shizukuState().ready

    override val restart: HelperRestart get() = when {
        platform.transport() == ShellTransport.Shizuku ||
            (platform.transport() == ShellTransport.Auto &&
                (platform.shizukuState().ready || (!platform.paired() && platform.shizukuState().installed))) -> HelperRestart.Shizuku
        platform.paired() -> HelperRestart.Wireless
        platform.usbStarted() -> HelperRestart.UsbCommand
        else -> HelperRestart.None
    }

    override val rootStart: Boolean get() = platform.rootStart() == RootStart.Ready

    /** Aira can start the helper itself: by the current channel, looks at Shizuku, su or paired wireless debugging. */
    private fun selfStart(): Boolean = when (platform.transport()) {
        ShellTransport.Shizuku -> platform.shizukuState().ready
        ShellTransport.WirelessDebugging -> rootStart || platform.paired()
        ShellTransport.Auto -> platform.shizukuState().ready || rootStart || platform.paired()
    }

    private fun initialStatus(): BuiltinShellStatus = when {
        pausedFlag() -> BuiltinShellStatus.Paused
        helper.value != null -> BuiltinShellStatus.Running
        selfStart() -> BuiltinShellStatus.Connecting
        // A helper started from a computer may still be alive; wait for it to hand over
        platform.transport() != ShellTransport.Shizuku && platform.usbStarted() -> BuiltinShellStatus.Connecting
        else -> idleStatus()
    }

    /**
     * The state when Aira cannot start the helper itself and has none in hand: in Shizuku mode, report which Shizuku step is missing;
     * in auto mode, if not paired and Shizuku is installed, say so truthfully too; otherwise look at root, computer start or not paired.
     */
    private fun idleStatus(): BuiltinShellStatus =
        if (pausedFlag()) BuiltinShellStatus.Paused
        else when (platform.transport()) {
            ShellTransport.Shizuku -> BuiltinShellStatus.Failed(platform.shizukuState().failure())
            ShellTransport.WirelessDebugging -> wirelessOrRootIdleStatus()
            ShellTransport.Auto -> {
                if (!platform.paired() && platform.rootStart() == RootStart.Off && !platform.usbStarted() && platform.shizukuState().installed) {
                    BuiltinShellStatus.Failed(platform.shizukuState().failure())
                } else {
                    wirelessOrRootIdleStatus()
                }
            }
        }

    private fun wirelessOrRootIdleStatus(): BuiltinShellStatus {
        platform.rootStart().failure?.let { return BuiltinShellStatus.Failed(it) }
        return if (platform.usbStarted()) BuiltinShellStatus.Failed(BuiltinShellFailure.UsbHelperStopped) else BuiltinShellStatus.NotPaired
    }

    /** Starts watching the helper: restart it when it drops. Called only when the feature is on. */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        var first = true
        scope.launch {
            helper.collect { h ->
                // Paused: the helper disconnecting is what the user wants, so no restart; a helper that hands over late is also stopped at once.
                if (pausedFlag()) {
                    if (h != null) runCatching { platform.stopHelper() }
                    _status.value = BuiltinShellStatus.Paused
                    return@collect
                }
                if (h != null) {
                    synchronized(this@BuiltinShellEngine) { failures = 0; retryJob?.cancel(); pendingImmediate = false }
                    lastError = null
                    autoOn?.reset()
                    // It came without pairing and without root or Shizuku: it was started from a computer over USB. Record that, so that once it stops we know how to prompt
                    if (!platform.paired() && platform.rootStart() == RootStart.Off && !shizukuStart && platform.transport() != ShellTransport.Shizuku) {
                        platform.setUsbStarted(true)
                    }
                    _status.value = BuiltinShellStatus.Running
                } else if (!selfStart()) {
                    // A helper that was still alive when the app started hands over by itself; one that drops mid-use may also be a new one being swapped in to hand over:
                    // wait a moment before saying it stopped, so that the UI does not flash "stopped"
                    if (platform.transport() != ShellTransport.Shizuku && platform.usbStarted()) {
                        _status.value = BuiltinShellStatus.Connecting
                        schedule(graceMs)
                    } else {
                        _status.value = idleStatus()
                    }
                } else {
                    if (_status.value == BuiltinShellStatus.Running) _status.value = BuiltinShellStatus.Connecting
                    val alreadyImmediate = synchronized(this@BuiltinShellEngine) { pendingImmediate && retryJob?.isActive == true }
                    if (!alreadyImmediate) {
                        schedule(if (first) (if (shizukuStart) 0L else graceMs) else backoff.baseMs)
                    }
                }
                first = false
            }
        }
    }

    /** Someone wants the helper but there is none: if none is starting and no retry is queued, start one right away. */
    fun need() {
        if (pausedFlag()) return
        if (helper.value != null || !selfStart()) return
        synchronized(this) { if (retryJob?.isActive == true) return }
        if (launchLock.isLocked) return
        schedule(0)
    }

    /**
     * The "start with root" switch or su's answer changed (the user turned it on or off in settings or the guide, or re-authorised): if there is no helper, try again from the start under the new conditions;
     * if Aira can no longer start one itself, change the state truthfully.
     */
    fun rootChanged() {
        if (pausedFlag()) return
        if (platform.transport() == ShellTransport.Shizuku) return
        if (helper.value != null) return
        synchronized(this) {
            failures = 0
            retryJob?.cancel()
            retryJob = null
            pendingImmediate = false
        }
        if (selfStart()) schedule(0) else _status.value = idleStatus()
    }

    /** Switch the start channel: stop the helper on the old channel and reconnect or update the state on the new channel. */
    override fun selectTransport(transport: ShellTransport) {
        if (platform.transport() == transport) return
        platform.setTransport(transport)
        runCatching { platform.stopHelper() }
        synchronized(this) {
            failures = 0
            retryJob?.cancel()
            retryJob = null
            pendingImmediate = false
        }
        if (pausedFlag()) {
            _status.value = BuiltinShellStatus.Paused
            return
        }
        if (selfStart()) {
            _status.value = BuiltinShellStatus.Connecting
            schedule(0)
        } else {
            _status.value = idleStatus()
        }
    }

    /** Shizuku state or authorisation changed: wireless-debugging-only mode does nothing; with a helper, keep it running; otherwise try right away under the new state or change the state truthfully. */
    fun shizukuChanged() {
        if (pausedFlag()) {
            _status.value = BuiltinShellStatus.Paused
            return
        }
        if (platform.transport() == ShellTransport.WirelessDebugging) return
        synchronized(this) {
            failures = 0
            retryJob?.cancel()
            retryJob = null
            pendingImmediate = false
        }
        if (helper.value != null) return
        if (selfStart()) schedule(0) else _status.value = idleStatus()
    }

    /**
     * The wireless debugging switch changed: if just turned on, try again from the start. When turned off, only change the state and do not turn it on for the user right away (the user may have turned it off by hand); decide when the helper is needed.
     * When Aira itself is writing this switch, do not follow it: the system may flip it back at once, and the side that writes judges.
     */
    fun wirelessDebuggingChanged() {
        if (pausedFlag()) return
        // Starting the helper through su or pure Shizuku does not look at wireless debugging
        if (helper.value != null || !platform.paired() || rootStart || platform.transport() == ShellTransport.Shizuku) return
        if (autoOn?.writing == true) return
        if (platform.wirelessDebugging() == false) {
            if (!shizukuStart) _status.value = offStatus()
            return
        }
        autoOn?.reset()
        synchronized(this) { failures = 0 }
        schedule(0)
    }

    /**
     * Wi-Fi connected: if previously stuck on "no Wi-Fi", try again right away (internet access is not required); when wireless debugging can be turned on for the user,
     * being stuck on wireless debugging being off (including the previous network not allowing it) also tries again right away. After a network change, a refusal on the previous network no longer counts.
     */
    fun wifiAvailable() {
        if (pausedFlag()) return
        if (platform.transport() == ShellTransport.Shizuku) return
        autoOn?.reset()
        val s = _status.value
        val off = s == BuiltinShellStatus.WirelessDebuggingOff || s == BuiltinShellStatus.Failed(BuiltinShellFailure.WifiNotAllowed)
        if (s != BuiltinShellStatus.Failed(BuiltinShellFailure.NoWifi) && !(autoOn != null && off)) return
        synchronized(this) { failures = 0 }
        schedule(0)
    }

    /** The state shown when wireless debugging is off: if the system just flipped it back on this Wi-Fi, say so truthfully, otherwise it is simply off. */
    private fun offStatus(): BuiltinShellStatus =
        if (autoOn?.blocked?.value == AutoOnBlock.NotAllowedHere) BuiltinShellStatus.Failed(BuiltinShellFailure.WifiNotAllowed)
        else BuiltinShellStatus.WirelessDebuggingOff

    /** Wireless debugging is off: if it can be turned on for the user, turn it on, and return true to go on connecting if it stays on; otherwise write the state and return false. */
    private suspend fun turnOnWirelessDebugging(): Boolean {
        val auto = autoOn ?: return false.also { _status.value = offStatus() }
        when (val g = auto.gate(platform.wifiConnected())) {
            AutoOnGate.Act -> {
                _status.value = BuiltinShellStatus.Connecting
                // Record before writing: if a pause cancels during the few seconds the system takes to process it, the cleanup must still turn it back off
                turnedOnThisLaunch = true
                if (withContext(io) { auto.turnOn() }) return true
            }
            // Too close to the last write: try again when the time comes
            is AutoOnGate.Wait -> synchronized(this) {
                retryJob = scope.launch {
                    delay(g.ms)
                    launchOnce()
                }
            }
            is AutoOnGate.Skip -> Unit
        }
        _status.value = offStatus()
        return false
    }

    @Synchronized
    private fun schedule(delayMs: Long) {
        if (pausedFlag()) {
            _status.value = BuiltinShellStatus.Paused
            return
        }
        pendingImmediate = delayMs == 0L
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(delayMs)
            launchOnce()
        }
    }

    /**
     * Starts the helper once. The whole thing holds [launchLock]; the one in progress is kept in [launchJob], and [pauseChanged] cancels it when the user pauses.
     * Before every connection step (Shizuku, root, paired connection) the pause flag is read again; if wireless debugging was turned on for the user for this connection
     * but the connection was not made because of a pause, the cleanup turns wireless debugging back off (pausing wants it off anyway).
     */
    private suspend fun launchOnce(): Unit = launchLock.withLock {
        turnedOnThisLaunch = false
        // Start in its own child coroutine: a pause cancels only this one and not the caller with it
        coroutineScope {
            val job = launch {
                try {
                    launchSteps()
                } finally {
                    if (turnedOnThisLaunch && pausedFlag()) withContext(NonCancellable + io) { runCatching { autoOn?.turnOff() } }
                    turnedOnThisLaunch = false
                    if (pausedFlag()) _status.value = BuiltinShellStatus.Paused
                }
            }
            launchJob = job
            job.join()
            launchJob = null
        }
    }

    /** If paused, stay at Paused and return true; a half-started helper is stopped too. */
    private fun stoppedByPause(): Boolean {
        if (!pausedFlag()) return false
        if (helper.value != null) runCatching { platform.stopHelper() }
        _status.value = BuiltinShellStatus.Paused
        return true
    }

    private suspend fun launchSteps() {
        synchronized(this) { pendingImmediate = false }
        if (stoppedByPause()) return
        if (helper.value != null) return
        when (platform.transport()) {
            ShellTransport.Shizuku -> {
                val shizuku = platform.shizukuState()
                if (!shizuku.ready) {
                    failed(shizuku.failure())
                    return
                }
                if (stoppedByPause()) return
                _status.value = BuiltinShellStatus.Connecting
                val failure = attemptShizuku()
                if (stoppedByPause()) return
                if (failure == null) {
                    lastError = null
                    _status.value = BuiltinShellStatus.Running
                } else {
                    failed(failure)
                }
                return
            }
            ShellTransport.Auto -> {
                if (platform.shizukuState().ready) {
                    if (stoppedByPause()) return
                    _status.value = BuiltinShellStatus.Connecting
                    val failure = attemptShizuku()
                    if (stoppedByPause()) return
                    if (failure == null) {
                        lastError = null
                        _status.value = BuiltinShellStatus.Running
                        return
                    }
                    if (!rootStart && !platform.paired()) {
                        failed(failure)
                        return
                    }
                }
            }
            ShellTransport.WirelessDebugging -> Unit
        }
        // Try root first: no pairing and no Wi-Fi needed; if that fails and it has been paired, go on to wireless debugging
        if (rootStart) {
            if (stoppedByPause()) return
            _status.value = BuiltinShellStatus.Connecting
            val failure = attemptRoot()
            if (stoppedByPause()) return
            if (failure == null) {
                lastError = null
                _status.value = BuiltinShellStatus.Running
                return
            }
            if (!platform.paired()) {
                failed(failure)
                return
            }
        }
        if (!platform.paired()) {
            _status.value = idleStatus()
            return
        }
        if (stoppedByPause()) return
        if (platform.wirelessDebugging() == false && !turnOnWirelessDebugging()) return
        // Turning on wireless debugging takes the system a few seconds: if the user paused in this time, do not connect any more
        if (stoppedByPause()) return
        _status.value = BuiltinShellStatus.Connecting
        val failure = attempt()
        if (stoppedByPause()) return
        if (failure == null) {
            lastError = null
            _status.value = BuiltinShellStatus.Running
            return
        }
        failed(failure)
    }

    /** Report the failure; where the watchdog trying again by itself helps, queue the next one per [backoff]. */
    private fun failed(failure: BuiltinShellFailure) {
        if (pausedFlag()) {
            _status.value = BuiltinShellStatus.Paused
            return
        }
        _status.value = BuiltinShellStatus.Failed(failure)
        val next = synchronized(this) { ++failures }
        if (BuiltinShellFailures.retryable(failure)) backoff.delayAfter(next)?.let { d ->
            synchronized(this) {
                retryJob = scope.launch {
                    delay(d)
                    launchOnce()
                }
            }
        }
    }

    /** Starts the helper once through Shizuku and waits for the handoff. */
    private suspend fun attemptShizuku(): BuiltinShellFailure? {
        val failure = try {
            withContext(io) { platform.launchHelperViaShizuku() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = describe(e)
            return BuiltinShellFailure.ShizukuBindFailed
        }
        if (failure != null) {
            lastError = "shizuku: ${failure.name}"
            return failure
        }
        if (withTimeoutOrNull(handoffTimeoutMs) { helper.first { it != null } } != null) return null
        runCatching { platform.stopHelper() }
        lastError = "helper handoff timed out (shizuku)"
        return BuiltinShellFailure.ShizukuBindFailed
    }

    /** Starts the helper once through su and waits for the handoff; su's answer is recorded (after a refusal or no answer it does not ask again by itself). */
    private suspend fun attemptRoot(): BuiltinShellFailure? {
        val answer = try {
            withContext(io) { platform.launchHelperAsRoot() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = describe(e)
            return BuiltinShellFailure.Unknown
        } ?: return BuiltinShellFailure.RootUnavailable.also { lastError = "su not found" }
        platform.setRootAnswer(answer)
        return when (answer) {
            SuAnswer.Granted ->
                if (withTimeoutOrNull(handoffTimeoutMs) { helper.first { it != null } } != null) null
                else BuiltinShellFailure.HelperStartFailed.also { lastError = "helper handoff timed out (root)" }
            SuAnswer.Denied -> BuiltinShellFailure.RootDenied.also { lastError = "su denied" }
            SuAnswer.NoAnswer -> BuiltinShellFailure.RootNoAnswer.also { lastError = "su did not answer" }
            SuAnswer.WrongUid -> BuiltinShellFailure.RootNoShellUid.also { lastError = "su cannot switch to the shell uid" }
        }
    }

    private suspend fun attempt(): BuiltinShellFailure? = try {
        withContext(io) { platform.launchHelper() }
        if (withTimeoutOrNull(handoffTimeoutMs) { helper.first { it != null } } != null) null
        else BuiltinShellFailure.HelperStartFailed.also { lastError = "helper handoff timed out" }
    } catch (e: CancellationException) {
        throw e
    } catch (e: AdbConnectionException) {
        lastError = describe(e)
        val f = BuiltinShellFailures.ofConnection(e.reason)
        if (f == BuiltinShellFailure.ConnectFailed && !platform.wifiConnected()) BuiltinShellFailure.NoWifi else f
    } catch (e: AdbKeyUnreadableException) {
        lastError = describe(e)
        BuiltinShellFailure.KeyUnreadable
    } catch (e: Exception) {
        lastError = describe(e)
        BuiltinShellFailure.Unknown
    }

    private fun describe(e: Exception): String =
        e.javaClass.simpleName + ((e as? AdbConnectionException)?.reason?.let { "($it)" } ?: (e as? AdbPairingException)?.reason?.let { "($it)" } ?: "") +
            (e.message?.let { ": " + it.take(200) } ?: "")

    override fun startDiscovery() {
        if (pausedFlag()) return
        synchronized(this) {
            // Restart even if it is still searching: the user is back on pairing, so the search time limit counts from now
            discoveryJob?.cancel()
            _discovery.value = PairingDiscovery.Searching
            discoveryJob = scope.launch {
                val port = withContext(io) { platform.findPairingPort(discoveryTimeoutMs) }
                _discovery.value = port?.let { PairingDiscovery.Found(it) } ?: PairingDiscovery.Idle
            }
        }
    }

    override fun stopDiscovery() {
        synchronized(this) {
            discoveryJob?.cancel()
            discoveryJob = null
        }
        _discovery.value = PairingDiscovery.Idle
    }

    override suspend fun startPairing(code: String, port: Int?) {
        if (pausedFlag()) {
            _status.value = BuiltinShellStatus.Paused
            return
        }
        _status.value = BuiltinShellStatus.Connecting
        val target = port ?: (_discovery.value as? PairingDiscovery.Found)?.port
            ?: withContext(io) { platform.findPairingPort(pairingPortTimeoutMs) }
        if (target == null) {
            lastError = "pairing port not found"
            _status.value = BuiltinShellStatus.Failed(BuiltinShellFailure.PairingWindowClosed)
            return
        }
        val failure = try {
            withContext(io) { platform.pair(target, code) }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: AdbPairingException) {
            lastError = describe(e)
            BuiltinShellFailures.ofPairing(e.reason)
        } catch (e: Exception) {
            lastError = describe(e)
            BuiltinShellFailure.Unknown
        }
        if (failure != null) {
            _status.value = BuiltinShellStatus.Failed(failure)
            return
        }
        platform.setPaired(true)
        stopDiscovery()
        retry()
    }

    override suspend fun retry() {
        if (pausedFlag()) {
            _status.value = BuiltinShellStatus.Paused
            return
        }
        synchronized(this) {
            failures = 0
            retryJob?.cancel()
            retryJob = null
            pendingImmediate = false
        }
        // The user saw the su refusal / no-answer prompt and tapped retry: the platform explicitly asks again; an unauthorised state does not ask su automatically
        val s = _status.value
        if (platform.transport() != ShellTransport.Shizuku && s is BuiltinShellStatus.Failed && s.reason in ROOT_ASKABLE) {
            if (platform.requestRootStart()) {
                _status.value = BuiltinShellStatus.Connecting
                return
            }
            platform.setRootAnswer(null)
        }
        // The user tapped retry: a refusal from earlier, when wireless debugging was turned on for the user, no longer counts (on a network that does not allow it the system asks again)
        autoOn?.reset()
        if (helper.value != null) {
            _status.value = BuiltinShellStatus.Running
            return
        }
        launchOnce()
    }

    override suspend fun unpair() {
        synchronized(this) {
            retryJob?.cancel()
            retryJob = null
            pendingImmediate = false
        }
        launchLock.withLock {
            withContext(io) {
                // Forget "started from a computer" first: when the helper stops the state is not-set-up, and it does not prompt to run the command again
                platform.setUsbStarted(false)
                runCatching { platform.stopHelper() }
                platform.forget()
            }
            platform.setPaired(false)
            _status.value = BuiltinShellStatus.NotPaired
        }
    }

    private companion object {
        /** The kinds of failure where tapping retry asks su again. */
        val ROOT_ASKABLE = setOf(BuiltinShellFailure.RootDenied, BuiltinShellFailure.RootNoAnswer, BuiltinShellFailure.RootNoShellUid)
    }
}

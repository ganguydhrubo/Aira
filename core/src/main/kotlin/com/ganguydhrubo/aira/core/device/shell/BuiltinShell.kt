package com.ganguydhrubo.aira.core.device.shell

import kotlinx.coroutines.flow.StateFlow

/**
 * The state right now of the built-in helper (a privileged process started as the shell user through this device's "wireless debugging", a computer, or su).
 * The UI, settings page and task entry all look only at it; the pairing, connecting and watchdog implementations each write their result as one of these.
 */
sealed interface BuiltinShellStatus {
    /** Never paired (or unpaired): the guide has to be gone through. */
    data object NotPaired : BuiltinShellStatus

    /** Paired, but wireless debugging is off: it connects automatically once turned on. */
    data object WirelessDebuggingOff : BuiltinShellStatus

    /** Pairing, connecting or starting the helper. */
    data object Connecting : BuiltinShellStatus

    data object Running : BuiltinShellStatus

    /**
     * The user paused Aira by hand: the helper has stopped and the watchdog will not bring it back.
     * Pairing is not removed (key and port cache are still there), and on resume it reconnects directly with the paired connection, with no need to pair again.
     * [BuiltinShellControl.paired] is still true, so this is not [NotPaired].
     */
    data object Paused : BuiltinShellStatus

    /** An error: [reason] says which kind, [fix] is which route the one-tap fix takes. */
    data class Failed(val reason: BuiltinShellFailure, val fix: BuiltinShellFix = reason.defaultFix) : BuiltinShellStatus
}

/** The kinds of failure. The wording is in the UI layer; here only cases where "what the user should do" differs are told apart. */
enum class BuiltinShellFailure(val defaultFix: BuiltinShellFix, val duringPairing: Boolean) {
    /** The pairing code is wrong or expired. */
    WrongCode(BuiltinShellFix.RePair, duringPairing = true),
    /** The pairing window closed before the code was entered (the pairing port cannot be found). */
    PairingWindowClosed(BuiltinShellFix.RePair, duringPairing = true),
    /** Not on Wi-Fi: wireless debugging cannot be turned on or connected. */
    NoWifi(BuiltinShellFix.OpenWifi, duringPairing = false),
    /** Aira turned on wireless debugging for the user and the system turned it off again at once: this Wi-Fi has not been allowed for wireless debugging yet, and the user must turn it on by hand once and allow it. */
    WifiNotAllowed(BuiltinShellFix.OpenWirelessDebugging, duringPairing = false),
    /** Cannot connect to this device's wireless debugging. */
    ConnectFailed(BuiltinShellFix.Retry, duringPairing = false),
    /** The ADB target is not this device's own address: a caller error, not a network fault that recovers by itself. */
    NotLocal(BuiltinShellFix.Retry, duringPairing = false),
    /** The paired authorisation is no longer accepted (revoked by the system after not being used for too long, or the user deleted it in the system). */
    AuthorizationRevoked(BuiltinShellFix.RePair, duringPairing = false),
    /** The pairing key is stored but can no longer be read: the device only accepts that one key and it must not be swapped quietly, so pair again (the key is replaced only when pairing). */
    KeyUnreadable(BuiltinShellFix.RePair, duringPairing = false),
    /** Connected, but the helper could not start or hand over. */
    HelperStartFailed(BuiltinShellFix.Retry, duringPairing = false),
    /**
     * The helper started by the USB start command stopped (probably the phone was restarted), it was never paired with wireless debugging, and Aira cannot start it itself:
     * run the start command again. Do not guide to wireless debugging: some phones have no usable wireless debugging at all.
     */
    UsbHelperStopped(BuiltinShellFix.RunUsbCommand, duringPairing = false),
    /** "Start with root" is on but su refused: it does not ask again by itself and waits for the user to tap retry (su will show the authorisation prompt again on retry). */
    RootDenied(BuiltinShellFix.Retry, duringPairing = false),
    /** su did not answer (nobody tapped the authorisation dialog): likewise wait for the user to tap retry. */
    RootNoAnswer(BuiltinShellFix.Retry, duringPairing = false),
    /** "Start with root" is on but su can no longer be found on the phone (root was removed): turn this item off, or go and pair wireless debugging. */
    RootUnavailable(BuiltinShellFix.RePair, duringPairing = false),
    /** su agreed but cannot switch to the shell user: this kind of su cannot start the helper, so use wireless debugging or a computer instead. */
    RootNoShellUid(BuiltinShellFix.RePair, duringPairing = false),
    /** Shizuku is not installed on the phone yet. */
    ShizukuNotInstalled(BuiltinShellFix.Retry, duringPairing = false),
    /** Shizuku is installed but its service is not running (for example not yet activated after a restart). */
    ShizukuNotRunning(BuiltinShellFix.Retry, duringPairing = false),
    /** Shizuku is running and has not authorised Aira yet. */
    ShizukuPermissionNeeded(BuiltinShellFix.Retry, duringPairing = false),
    /** The helper was started through Shizuku but could not bind or hand over. */
    ShizukuBindFailed(BuiltinShellFix.Retry, duringPairing = false),
    Unknown(BuiltinShellFix.Retry, duringPairing = false),
}

enum class BuiltinShellFix {
    /** Connect again with the paired key. */
    Retry,
    /** Go through the pairing step again. */
    RePair,
    /** Go to the system's Wi-Fi settings. */
    OpenWifi,
    /** Go to developer options and turn on wireless debugging by hand. */
    OpenWirelessDebugging,
    /** Run the USB start command again (the UI shows the command and a copy button). */
    RunUsbCommand,
}

/**
 * What brings the helper back after it stops depends on how it was started last time. Where to guide the user when it stops, and what the success page and settings page say, all look at it.
 */
enum class HelperRestart {
    /** Not set up yet. */
    None,
    /** Wireless debugging was paired: Aira starts it again by itself through that; after a phone restart just turn on wireless debugging (when it can be turned on for the user, even this step is not needed). */
    Wireless,
    /**
     * Started only with the USB start command and never paired with wireless debugging: Aira cannot start it itself, and after it stops (for example after a phone restart) the command has to be run again.
     * Some phones have no usable wireless debugging and can only take this route, so in this case it does not prompt to turn on wireless debugging.
     */
    UsbCommand,
    /** Helper started through Shizuku: no wireless debugging or computer command needed. */
    Shizuku,
}

/** The result of finding the pairing port published by the "Pair device with pairing code" window (this device's mDNS). */
sealed interface PairingDiscovery {
    data object Idle : PairingDiscovery
    data object Searching : PairingDiscovery
    data class Found(val port: Int) : PairingDiscovery
}

/**
 * The interface of the built-in helper to the UI. The implementation handles pairing (mDNS to find the port, 6-digit code), connecting to this device's adbd, and starting and watching the helper;
 * all results are reflected through [status], and the actions themselves do not throw.
 */
interface BuiltinShellControl {
    val status: StateFlow<BuiltinShellStatus>
    val pairingDiscovery: StateFlow<PairingDiscovery>

    /** Paired with wireless debugging (Aira can start the helper and run commands through it itself). The helper may also have been started from a computer over USB, so running does not mean paired. */
    val paired: Boolean get() = status.value != BuiltinShellStatus.NotPaired

    /** What brings the helper back after it stops (see [HelperRestart]). */
    val restart: HelperRestart get() = when {
        status.value == BuiltinShellStatus.Failed(BuiltinShellFailure.UsbHelperStopped) -> HelperRestart.UsbCommand
        paired -> HelperRestart.Wireless
        else -> HelperRestart.None
    }

    /** The user turned on "start with root" and it is usable now: the watchdog starts the helper through su first (when the state is connecting, the UI says it is starting with root). */
    val rootStart: Boolean get() = false

    /** Starting the helper through Shizuku is preferred right now (not wireless-debugging-only mode and Shizuku is ready). */
    val shizukuStart: Boolean get() = false

    /** The currently selected start channel. */
    val transport: ShellTransport get() = ShellTransport.Auto

    /** Switch the start channel. */
    fun selectTransport(transport: ShellTransport) {}

    /** Start finding the pairing port (the user is on the way to open the pairing window). Repeated calls are harmless: if still searching, the timing restarts from here. */
    fun startDiscovery()
    fun stopDiscovery()

    /** Pair with the 6-digit pairing code; on success go on to connect and start the helper. When [port] is empty the pairing port found is used. */
    suspend fun startPairing(code: String, port: Int? = null)

    /** Reconnect with the paired key and start the helper. */
    suspend fun retry()

    /** Delete the pairing key, stop the helper, and revoke the authorisation the helper gave Aira; afterwards the state is [BuiltinShellStatus.NotPaired]. */
    suspend fun unpair()

    /** Whether the user paused Aira (reads the persisted pause flag, no separate copy): when paused the watchdog does not restart the helper, and [status] is [BuiltinShellStatus.Paused]. */
    val paused: Boolean get() = false

    /**
     * The pause flag has just changed: project again from it: on pause stop the helper, cancel retries and pairing discovery; on resume reconnect with the existing pairing.
     * Pairing is not removed, and the key and port cache stay. Repeated calls are harmless.
     */
    fun pauseChanged() {}
}

/** The pairing code: 6 digits. The user may include spaces, dashes or full-width digits, which are all normalised; if it is not 6 digits it returns null. */
object PairingCode {
    const val LENGTH = 6

    /** The various dashes an input method may type: half-width, full-width, hyphen, en dash, em dash. */
    private const val DASHES = "-\uFF0D\u2010\u2011\u2013\u2014"

    fun normalize(input: String): String? {
        val digits = input.filterNot { it.isWhitespace() || it in DASHES }
            .map { c -> if (c in '\uFF10'..'\uFF19') '0' + (c - '\uFF10') else c }
            .joinToString("")
        return digits.takeIf { it.length == LENGTH && it.all { c -> c in '0'..'9' } }
    }

    /** A manually entered port: 1-65535. */
    fun port(input: String): Int? = input.trim().toIntOrNull()?.takeIf { it in 1..65535 }
}

package com.ganguydhrubo.aira.core.device.shell

import kotlinx.coroutines.delay

/** The things looked at when deciding whether to restart the helper. */
data class RecoveryInputs(
    /** This device holds the pairing key. */
    val paired: Boolean,
    /** The system's wireless debugging switch; some phones cannot read it, then null. */
    val wirelessDebugging: Boolean?,
    val status: BuiltinShellStatus,
)

enum class StopReason {
    NotPaired,
    /** Wireless debugging is off: come again when it is turned on (the side that listens to the switch triggers it again). */
    WirelessDebuggingOff,
    /** The kind of failure needs the user to act (pair again, connect Wi-Fi), and retrying does not help. */
    NeedsUser,
    OutOfAttempts,
}

sealed interface RecoveryDecision {
    data object Healthy : RecoveryDecision
    /** Reconnect once with the paired key after [delayMs]. */
    data class Try(val delayMs: Long) : RecoveryDecision
    /** Someone else is connecting: look again after [delayMs], and do not stack a reconnect. */
    data class Wait(val delayMs: Long) : RecoveryDecision
    data class Stop(val reason: StopReason) : RecoveryDecision
}

data class RecoveryOutcome(val recovered: Boolean, val attempts: Int, val stoppedBecause: StopReason?)

/**
 * When to restart the helper when it is not there, at what intervals, and how many tries. Pulling the USB cable or an adbd restart takes away every shell-user process,
 * so it does not distinguish "how it went": as long as pairing is still there, wireless debugging has not been confirmed off, and the failure does not need the user to act, it reconnects with backoff.
 * Whether the network is trusted cannot be read, so it always tries first, and the connection result speaks for failures.
 */
object RecoveryPolicy {
    const val MAX_ATTEMPTS = 5
    const val BASE_DELAY_MS = 2_000L
    const val MAX_DELAY_MS = 30_000L

    /** The first try is at once, then 2, 4, 8, 16 seconds ... capped at 30 seconds. */
    fun backoffMs(attempt: Int): Long =
        if (attempt <= 0) 0L else (BASE_DELAY_MS shl (attempt - 1).coerceAtMost(20)).coerceAtMost(MAX_DELAY_MS)

    fun decide(inputs: RecoveryInputs, attempts: Int): RecoveryDecision {
        val s = inputs.status
        return when {
            s == BuiltinShellStatus.Running -> RecoveryDecision.Healthy
            s == BuiltinShellStatus.Paused -> RecoveryDecision.Stop(StopReason.NeedsUser)
            !inputs.paired || s == BuiltinShellStatus.NotPaired -> RecoveryDecision.Stop(StopReason.NotPaired)
            inputs.wirelessDebugging == false -> RecoveryDecision.Stop(StopReason.WirelessDebuggingOff)
            s is BuiltinShellStatus.Failed && needsUser(s.reason) -> RecoveryDecision.Stop(StopReason.NeedsUser)
            attempts >= MAX_ATTEMPTS -> RecoveryDecision.Stop(StopReason.OutOfAttempts)
            s == BuiltinShellStatus.Connecting -> RecoveryDecision.Wait(backoffMs(attempts).coerceAtLeast(BASE_DELAY_MS))
            else -> RecoveryDecision.Try(backoffMs(attempts))
        }
    }

    private fun needsUser(f: BuiltinShellFailure) = f.defaultFix != BuiltinShellFix.Retry

    /**
     * Keeps trying per [decide] until recovered or it should stop. [attempt] is one reconnect (in the real implementation `BuiltinShellControl.retry()`,
     * which does not throw, the result goes into the state); [inputs] are read again every round.
     */
    suspend fun recover(
        inputs: suspend () -> RecoveryInputs,
        attempt: suspend () -> Unit,
        sleep: suspend (Long) -> Unit = { delay(it) },
    ): RecoveryOutcome {
        var attempts = 0
        while (true) {
            when (val d = decide(inputs(), attempts)) {
                RecoveryDecision.Healthy -> return RecoveryOutcome(recovered = true, attempts = attempts, stoppedBecause = null)
                is RecoveryDecision.Stop -> return RecoveryOutcome(recovered = false, attempts = attempts, stoppedBecause = d.reason)
                is RecoveryDecision.Wait -> { sleep(d.delayMs); attempts++ }
                is RecoveryDecision.Try -> { sleep(d.delayMs); attempt(); attempts++ }
            }
        }
    }
}

/** At boot, whether "auto-recover after restart" should act: look at whether it is already in effect (on by default, and also counting what was added), not at whether the user ever flipped the switch. */
object BootRestore {
    const val MIN_SDK = 31

    enum class Gate { Act, Skip, PermissionMissing }

    fun gate(sdkInt: Int, consent: RecoveryConsent, holdsPermission: Boolean): Gate = when {
        sdkInt < MIN_SDK || !consent.isApplied(RecoveryCapability.RestoreAfterReboot) -> Gate.Skip
        !holdsPermission -> Gate.PermissionMissing
        else -> Gate.Act
    }
}

/** The result of the last boot auto-recovery, shown truthfully on the settings page. */
enum class RestoreOutcome {
    Restored,
    /** This item was turned on, but the authorisation to modify system settings is gone. */
    PermissionMissing,
    /** Writing the wireless debugging switch was refused by the system or had no effect: this phone does not support turning it on automatically at boot. */
    SettingUnavailable,
    /** The switch was turned on, but it could not connect (for example not on a trusted Wi-Fi). */
    NotRecovered,
}

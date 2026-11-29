package com.ganguydhrubo.aira.task

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.a11y.AiraAccessibilityService
import com.ganguydhrubo.aira.cap.phone.PhoneServices
import com.ganguydhrubo.aira.cap.phone.a11y.ScreenAccessibility
import com.ganguydhrubo.aira.cap.phone.setup.DeveloperSettings
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellControl
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellStatus
import com.ganguydhrubo.aira.core.device.shell.PermissionCommands
import com.ganguydhrubo.aira.core.device.shell.RecoveryCapability
import com.ganguydhrubo.aira.core.device.shell.RepairPhase
import com.ganguydhrubo.aira.settings.AccessibilityState
import com.ganguydhrubo.aira.settings.AiraPause
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Pause Aira": the user stops the whole of Aira by hand, until they resume it by hand.
 *
 * Pausing does only these things, and the wording in the UI promises only these:
 * - writes a persistent pause marker ([AiraPause]); after that the task service, schedules, channels, tasks from the computer, workflows and auto-repair all block new work because of it;
 * - stops running and queued tasks, and clears the persistent queue;
 * - stops the built-in helper and the pairing listener, and the watchdog no longer brings it back;
 * - turns off Aira's accessibility service and wireless debugging.
 * The pairing key, port cache and "paired" marker are left untouched: pausing is not unpairing, and [BuiltinShellControl.unpair] must never be called here.
 *
 * The app cannot always do two things; the ones it cannot do on resume are listed as steps for the user:
 * - Accessibility service: when the app has the permission to change system settings, or the helper is reconnected, auto-repair ([com.ganguydhrubo.aira.core.device.shell.AccessibilityRepair])
 *   turns it on; without those two routes (or if the repair did not connect), Android only lets the user turn it on in system settings. So after resume we first wait for the repair side to give a result
 *   ([awaitAccessibilityRepair]), then decide whether to list this step;
 * - The wireless debugging switch can only be written with the permission to change system settings; if it cannot be written, the user must turn it on in developer options.
 *
 * Writing the pause marker to disk ([AiraPause.set] writes synchronously) runs on the IO thread so the main thread is not blocked; the other steps run on the main thread.
 *
 * Rewritten from the "Banking mode" in PR #804 (Vagif Novruzov).
 */
class AiraPauseControl private constructor(
    private val app: Context,
    private val pause: AiraPause,
    private val shell: BuiltinShellControl,
    private val canWriteSecureSettings: () -> Boolean,
) {
    companion object {
        private const val HANDOFF_MS = 1_500L
        /** The worst case of helper reconnect (connecting) plus auto-repair, with some margin; after that the steps are listed as they really are. */
        private const val REPAIR_WAIT_MS = 60_000L

        fun create(context: Context): AiraPauseControl {
            val app = context.applicationContext
            return AiraPauseControl(app, AiraPause.get(app), PhoneServices.of(app).shellControl) {
                app.checkSelfPermission(PermissionCommands.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
            }
        }
    }

    /** The real state right now: accessibility, wireless debugging and the helper are all read straight from the system, not from a cache. */
    fun snapshot(): PauseState {
        val instanceRunning = ScreenAccessibility.instance.value != null
        val enabled = Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').mapNotNull { ComponentName.unflattenFromString(it.trim()) }
        val me = ComponentName(app, AiraAccessibilityService::class.java)
        val accessibility = when {
            instanceRunning -> AccessibilityState.On
            me in enabled -> AccessibilityState.EnabledNotRunning
            else -> AccessibilityState.Off
        }
        return PauseState(
            paused = pause.paused(),
            accessibility = accessibility,
            wirelessDebugging = DeveloperSettings.wirelessDebugging(app.contentResolver),
            helper = shell.status.value,
            helperPaired = shell.paired,
        )
    }

    /**
     * Pause: first write the marker to disk (if it cannot be written, do nothing and return null), then stop tasks, stop the helper, turn off accessibility and wireless debugging.
     * The marker goes first, so every later async handoff point reads "paused" again, and an error midway still stays paused.
     * Call it on the main thread ([ScreenAccessibility.disableSelf] is a method of the accessibility service); the disk write switches to the IO thread.
     * Once started it runs to the end (it is not cancelled when the screen goes away), so there is no half-done state where the marker is written but the later steps are not.
     */
    suspend fun pause(): PauseResult? = withContext(NonCancellable) { pauseNow() }

    private suspend fun pauseNow(): PauseResult? {
        val tasksRunning = (app as? AiraApp)?.taskState?.runs?.value?.isNotEmpty() ?: false
        if (!withContext(Dispatchers.IO) { pause.set(true) }) return null
        val before = snapshot()
        TaskService.pauseAll(app)
        (app as? AiraApp)?.workflows?.haltForPause()
        // Stop the helper and the pairing listener: from now on the watchdog does not restart it; the pairing key and port cache are untouched.
        shell.pauseChanged()
        runCatching { PhoneServices.of(app).pairing.end() }
        // Accessibility: a running service can turn itself off; if it is in the list but not running, only the user can turn it off in system settings.
        var a11yOff = before.accessibility == AccessibilityState.Off
        var a11yNeedsManual = false
        if (!a11yOff) {
            val instance = ScreenAccessibility.instance.value
            if (instance != null) {
                a11yOff = runCatching { instance.disableSelf() }.isSuccess
                a11yNeedsManual = !a11yOff
            } else {
                a11yNeedsManual = true
            }
        }
        // Wireless debugging: only turn off the switch, do not unpair; if it cannot be written, ask the user to turn it off by hand in developer options.
        var wirelessOff = !before.wirelessDebugging
        var wirelessNeedsManual = false
        if (!wirelessOff) {
            wirelessOff = canWriteSecureSettings() &&
                DeveloperSettings.turnOffWirelessDebugging(app.contentResolver) &&
                !DeveloperSettings.wirelessDebugging(app.contentResolver)
            wirelessNeedsManual = !wirelessOff
        }
        return PauseResult(
            tasksStopped = tasksRunning,
            accessibilityOff = a11yOff,
            accessibilityNeedsManual = a11yNeedsManual,
            wirelessOff = wirelessOff,
            wirelessNeedsManual = wirelessNeedsManual,
            helperPaused = shell.status.value == BuiltinShellStatus.Paused,
        )
    }

    /**
     * Resume: first clear the marker (if it cannot be written, return null and stay paused), turn on wireless debugging if paired (when it can be written), then let the helper reconnect over the paired connection.
     * Re-arm the alarms for schedules (windows that expired during the pause are recorded as skipped as usual and moved to the next one), with no catch-up run.
     * Schedules skipped, and messages and tasks refused, during the pause are not run again. Pairing is only needed again if it was lost; the normal path never goes there.
     * On return, accessibility may still be auto-repairing: if the steps must wait for its result, call [awaitAccessibilityRepair] next.
     * Call it on the main thread; the disk write, the switch write and the alarm scheduling switch to the IO thread. Like [pause], once started it runs to the end.
     */
    suspend fun resume(): ResumeResult? = withContext(NonCancellable) { resumeNow() }

    private suspend fun resumeNow(): ResumeResult? {
        if (!withContext(Dispatchers.IO) { pause.set(false) }) return null
        val before = snapshot()
        if (!before.wirelessDebugging && before.helperPaired && canWriteSecureSettings()) {
            withContext(Dispatchers.IO) { DeveloperSettings.turnOnWirelessDebugging(app.contentResolver) }
        }
        shell.pauseChanged()
        withContext(Dispatchers.IO) { runCatching { TriggerRuntime.rearm(app) } }
        // Read the system again: the system may take back the switch on a Wi-Fi where it is not allowed, so go by what is measured.
        return ResumeResult(planResumeSteps(snapshot()))
    }

    /** Whether auto-repair can turn accessibility on for the user right now: the user has not turned off "turn on accessibility for me", and the app can write system settings directly or the helper is paired and running. */
    private fun accessibilityRepairPossible(): Boolean {
        val phone = PhoneServices.of(app)
        if (!phone.recoverySettings.consent.value.wants(RecoveryCapability.Accessibility)) return false
        return canWriteSecureSettings() || shell.paired || shell.status.value == BuiltinShellStatus.Running
    }

    /**
     * After resume, wait for accessibility auto-repair to give a result: the service connected, or the repair side stopped (gave up, no route to repair, helper not connected), for at most [REPAIR_WAIT_MS].
     * Returns at once when there is no route to repair. Right after the pause marker is cleared the repair side takes a moment to take over, so [HANDOFF_MS] is given to it first.
     */
    suspend fun awaitAccessibilityRepair() {
        if (ScreenAccessibility.instance.value != null || !accessibilityRepairPossible()) return
        val repair = PhoneServices.of(app).recovery.accessibilityRepair
        val handedOff = flow { emit(false); delay(HANDOFF_MS); emit(true) }
        withTimeoutOrNull(REPAIR_WAIT_MS) {
            combine(ScreenAccessibility.instance, shell.status, repair.phase, handedOff) { service, helper, phase, waited ->
                service != null || (waited && phase == RepairPhase.Idle && helper != BuiltinShellStatus.Connecting)
            }.first { it }
        }
    }

}

/** The real state related to pause. */
data class PauseState(
    val paused: Boolean,
    val accessibility: AccessibilityState,
    val wirelessDebugging: Boolean,
    val helper: BuiltinShellStatus,
    val helperPaired: Boolean,
)

/** After one pause finishes: what was turned off and what the user still has to do by hand. */
data class PauseResult(
    val tasksStopped: Boolean,
    val accessibilityOff: Boolean,
    val accessibilityNeedsManual: Boolean,
    val wirelessOff: Boolean,
    val wirelessNeedsManual: Boolean,
    val helperPaused: Boolean,
) {
    /** Everything that was promised to be turned off is off. */
    val complete: Boolean get() = accessibilityOff && wirelessOff && helperPaused
}

/** After one resume finishes: the steps the user still has to do by hand. */
data class ResumeResult(val steps: List<ResumeStep>)

/** Steps the app cannot do itself on resume and the user must do by hand. */
enum class ResumeStep {
    /** Go to system settings and turn on Aira's accessibility service: only needed when auto-repair has no route or the repair did not connect. */
    OpenAccessibilitySettings,
    /** Go to developer options and turn on wireless debugging: only needed when the app cannot write the switch. */
    OpenWirelessDebuggingPage,
    /** Pairing has been lost: go through the pairing flow again. Does not appear normally. */
    RePairHelper,
}

/** Pure function: from the real state after resume, work out which steps the user still has to do by hand. Wireless debugging is only required when the helper relies on its paired connection; a helper started through Shizuku or root does not mention pairing. */
fun planResumeSteps(state: PauseState): List<ResumeStep> = buildList {
    if (state.accessibility != AccessibilityState.On) add(ResumeStep.OpenAccessibilitySettings)
    if (state.helperPaired && !state.wirelessDebugging) add(ResumeStep.OpenWirelessDebuggingPage)
    if (state.helper == BuiltinShellStatus.NotPaired) add(ResumeStep.RePairHelper)
}

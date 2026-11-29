package com.ganguydhrubo.aira.settings

import com.ganguydhrubo.aira.core.device.shell.BuiltinShellStatus
import com.ganguydhrubo.aira.core.device.shell.HelperRestart
import com.ganguydhrubo.aira.core.device.shell.PairingChannelHealth
import com.ganguydhrubo.aira.core.device.shell.ShellTransport
import com.ganguydhrubo.aira.core.device.shell.ShizukuPlatformState

enum class AccessibilityState {
    Off,
    /** It is on in system settings, but the service is not running (common after the app is force-stopped); it needs to be turned off and on again. */
    EnabledNotRunning,
    On,
}

data class SystemStatus(
    val sdkInt: Int,
    /** Status of the built-in assistant. */
    val builtinShell: BuiltinShellStatus,
    val accessibility: AccessibilityState,
    val notificationsAllowed: Boolean,
    /** The "Needs your attention" notification channel was set below high priority by the user or the system (does not pop up, may not make a sound). */
    val attentionLowered: Boolean = false,
    /** The "Task results" notification channel, likewise. */
    val resultLowered: Boolean = false,
    /** The "Pairing" notification channel: the pairing code is entered here, and if it is turned off or set not to pop up, the guide page must say so. */
    val pairingChannel: PairingChannelHealth = PairingChannelHealth.Ready,
    /** The current importance of the three task notification channels; null means the channel is not created yet. The notifications page shows them from this. */
    val attentionImportance: Int? = null,
    val resultImportance: Int? = null,
    val progressImportance: Int? = null,
    /** System "Developer options" is on. */
    val developerOptions: Boolean = false,
    /** System "Wireless debugging" is on. */
    val wirelessDebugging: Boolean = false,
    /** The system has no "Wireless debugging" item at all (the feature is not included): the guide page uses this to suggest "start from a computer instead". */
    val wirelessDebuggingMissing: Boolean = false,
    /** The "Developer options" page cannot be opened in the system: when true together with [wirelessDebuggingMissing], phone operation cannot be set up in this environment. */
    val developerSettingsMissing: Boolean = false,
    /** System "USB debugging" is on: when on, the assistant does not stop even if Wi-Fi disconnects. */
    val usbDebugging: Boolean = true,
    /** The user turned on "Start the phone assistant with root" and it can be used right now: the watchdog starts the assistant via su (without relying on Wi-Fi and wireless debugging). */
    val rootStart: Boolean = false,
    /** The system may block opening accessibility (from Android 13, apps not installed from an app store need "Allow restricted settings" first). */
    val restrictedSettings: Boolean = false,
    /** What brings the assistant back after it stops: if it was only ever started with the USB start command, nowhere points to wireless debugging, and it is made clear that the command must be run again. */
    val helperRestart: HelperRestart = HelperRestart.None,
    /** The user has not unlocked once since boot ([android.os.UserManager.isUserUnlocked] is false): the accessibility service cannot bind at this point anyway. */
    val userLocked: Boolean = false,
    /** The currently selected assistant start channel. */
    val shellTransport: ShellTransport = ShellTransport.Auto,
    /** Shizuku install, running and authorisation state. */
    val shizuku: ShizukuPlatformState = ShizukuPlatformState.Unavailable,
    /** Whether wireless debugging is paired; null means keep using [builtinShell]. */
    val wirelessPaired: Boolean? = null,
    /** Whether to prefer starting the assistant via Shizuku right now. */
    val shizukuStart: Boolean = false,
)

fun SystemStatus.notificationOverview() = NotificationOverview.of(
    notificationsAllowed, attentionImportance, resultImportance, progressImportance,
)

sealed interface Problem {
    /** Aira's phone-operation capability is not enabled on phones below Android 12. */
    data object SystemTooOld : Problem
    /** The built-in assistant is not running (not set up, wireless debugging is off, connecting, or an error). */
    data class PhoneHelper(val status: BuiltinShellStatus) : Problem
    /** When [userLocked] is true it is not running because the phone has not been unlocked since boot; when [restrictedSettings] is true the system may block binding. */
    data class Accessibility(val state: AccessibilityState, val userLocked: Boolean = false, val restrictedSettings: Boolean = false) : Problem
    data object NoModel : Problem
    /** Does not block tasks; you just cannot see progress and "needs you" reminders. */
    data object NotificationsOff : Problem
    /** Notifications for "Needs your attention" (take over, questions, confirmations) or "Task results" were turned down, do not pop up, and may be missed; [attention] and [result] say which. */
    data class AttentionLowered(val attention: Boolean, val result: Boolean) : Problem
    /** Does not block tasks: on Android 12 and 13 the virtual screen has no separate focus, so background operation may briefly drop the main screen's input focus. */
    data object FocusMayLeak : Problem
}

/** The check before starting a task; the UI uses it to show a prompt, and the task entry uses it to block. */
object Prerequisites {
    /** The minimum version for phone app operation; chat, web and the sandbox do not need this capability. */
    const val MIN_SDK = 31
    /** From Android 14 the virtual screen can have its own focus and no longer affects the main screen. */
    const val OWN_FOCUS_SDK = 34
    private fun isWarning(p: Problem) = p == Problem.NotificationsOff || p == Problem.FocusMayLeak || p is Problem.AttentionLowered

    data class Check(val problems: List<Problem>) {
        /** Problems that block tasks. The system version for phone operation, the built-in assistant and accessibility are needed only when operating phone apps. */
        val blockers: List<Problem> get() = problems.filter { !isWarning(it) && !phoneOnly(it) }
        val canStartTask: Boolean get() = blockers.isEmpty()
        /** Can operate phone apps. */
        val phoneReady: Boolean get() = problems.none(::phoneOnly)
    }

    private fun phoneOnly(p: Problem) = p is Problem.SystemTooOld || p is Problem.PhoneHelper || p is Problem.Accessibility

    fun check(status: SystemStatus, hasMainModel: Boolean): Check = Check(
        buildList {
            if (status.sdkInt < MIN_SDK) add(Problem.SystemTooOld)
            // Phone features are unavailable below Android 12, already explained by SystemTooOld
            if (status.sdkInt >= MIN_SDK && status.builtinShell != BuiltinShellStatus.Running) {
                add(Problem.PhoneHelper(status.builtinShell))
            }
            if (status.sdkInt >= MIN_SDK && status.accessibility != AccessibilityState.On) {
                add(Problem.Accessibility(status.accessibility, status.userLocked, status.restrictedSettings))
            }
            if (!hasMainModel) add(Problem.NoModel)
            if (!status.notificationsAllowed) add(Problem.NotificationsOff)
            else if (status.attentionLowered || status.resultLowered) add(Problem.AttentionLowered(status.attentionLowered, status.resultLowered))
            if (status.sdkInt in MIN_SDK until OWN_FOCUS_SDK) add(Problem.FocusMayLeak)
        },
    )
}

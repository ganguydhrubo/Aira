package com.ganguydhrubo.aira.core.device.shell

/** The six guide steps, in order. */
enum class SetupStep { DeveloperOptions, UsbDebugging, Accessibility, WirelessDebugging, PairingCode, Connect }

/** [Skipped]: the user skipped this step (only accessibility can be skipped). */
enum class StepMark { Done, Current, Todo, Failed, Skipped }

enum class SetupPhase {
    /** Waiting for the user to do a step. */
    Guide,
    /** Pairing, connecting, starting: show progress. */
    Working,
    Success,
    /** Error: [SetupView.failure] gives the reason and fix, and [SetupView.suspect] points to the step most likely to need redoing. */
    Failed,
    /** There is no way to start the helper in this environment (see [PhoneSetupFlow.unavailable]): say so from the start, and do not offer steps that lead nowhere. */
    Unavailable,
}

/** State of the pairing notification channel: [Off] turned off, notifications cannot be sent; [Lowered] the user set it not to pop up at the top of the screen, but one can still pull down the shade to fill it in. */
enum class PairingChannelHealth { Ready, Lowered, Off }

/** Where the notification side is not ready for entering the pairing code in a notification. */
enum class PairingNotifyIssue {
    /** Aira is not allowed to send notifications (permission or the whole app's notification switch). */
    NotificationsOff,
    /** The "pairing" kind of notification is turned off. */
    ChannelOff,
    /** The "pairing" notification will not pop up: this does not block, it only reminds. */
    NotHeadsUp,
}

/**
 * Input of the guide page: the switches read from system settings, the user's own confirmations and the helper's state.
 * The switches read are used only to tick automatically and to give hints, not to block: some phones cannot read them or read them wrongly, and when the user taps "I have turned it on, next" ([confirmed]) it goes on.
 * [wirelessDebugging] null means this phone cannot read this switch (the setting is not written the original way): do not block, treat it as on and go on.
 * [confirmed] are the steps the user says are done; [revisit] is a earlier step the user tapped in the checklist to redo.
 * [repair] means the user tapped "Pair again" in settings: even if already running, go back to the pairing step until the new pairing starts.
 * When [usbDebugging] is on, the helper does not stop after Wi-Fi disconnects or the system turns wireless debugging off.
 * [accessibility] means Aira's accessibility service is running: it reads out the pairing code during pairing; the user may skip it ([accessibilitySkipped]) and fall back to filling it in the notification.
 * [restrictedSettings] means the system may block turning on accessibility (an app not installed from the app store first needs "allow restricted settings" in app info).
 * [notificationsAllowed] and [pairingChannel] decide whether the pairing code can be entered in a notification.
 * The next three decide whether to offer "start from a computer instead" (see [SetupView.usbFallback]):
 * [wirelessMissing] means the system has no wireless debugging item at all (the original writes this setting at boot, so if it cannot be read the system does not have the feature);
 * [stalledMs] is how long there has been no progress at wireless debugging, pairing (pairing window not found yet) or auto-connect (see [PhoneSetupFlow.stallPoint]);
 * [usbAsked] means the user tapped "Can't find wireless debugging?" or the card has already appeared (once it appears it is not withdrawn, so it does not come and go).
 * [restart] is what brings the helper back after it stops (see [HelperRestart]): when only the USB start command was used, the wireless debugging and pairing steps are recorded as skipped,
 * and when the helper stops, it stops at the connect step, says it stopped and gives the command, and does not go back to the wireless debugging step.
 * [developerSettingsMissing] means the system cannot open the "Developer options" page (the Intent that jumps there has no page to take it): together with [wirelessMissing],
 * the user can turn on neither USB debugging nor wireless debugging; see [PhoneSetupFlow.unavailable].
 */
data class SetupInputs(
    val developerOptions: Boolean,
    val wirelessDebugging: Boolean?,
    val status: BuiltinShellStatus,
    val discovery: PairingDiscovery = PairingDiscovery.Idle,
    val notificationsAllowed: Boolean = true,
    val pairingChannel: PairingChannelHealth = PairingChannelHealth.Ready,
    val repair: Boolean = false,
    val usbDebugging: Boolean = true,
    val accessibility: Boolean = true,
    val accessibilitySkipped: Boolean = false,
    val restrictedSettings: Boolean = false,
    val confirmed: Set<SetupStep> = emptySet(),
    val revisit: SetupStep? = null,
    val wirelessMissing: Boolean = false,
    val stalledMs: Long = 0L,
    val usbAsked: Boolean = false,
    val restart: HelperRestart = HelperRestart.None,
    val developerSettingsMissing: Boolean = false,
)

/** The most likely cause when pairing or connecting did not succeed: this [step] was read as off; [unreadable] true means this phone cannot read it at all. */
data class SetupSuspect(val step: SetupStep, val unreadable: Boolean)

data class SetupView(
    val phase: SetupPhase,
    val marks: Map<SetupStep, StepMark>,
    /** The step to do right now (for Guide and Failed); null for Working / Success. */
    val current: SetupStep?,
    val failure: BuiltinShellStatus.Failed? = null,
    /** The pairing window has been found: tell the user to enter the code in the notification. */
    val portFound: Boolean = false,
    /** Problems on the notification side while at the pairing step; when [needsNotifications] is true, fix it first before the code can be entered in the notification. */
    val notifyIssue: PairingNotifyIssue? = null,
    /** Accessibility is on at the pairing step: Aira reads the pairing code itself, no need to go to the notification. */
    val autoRead: Boolean = false,
    /** At the accessibility step, gives the entry for "go to app info and allow restricted settings". */
    val showAppInfo: Boolean = false,
    /** The earlier step most likely to need redoing on failure; the UI gives a button to go back. */
    val suspect: SetupSuspect? = null,
    /** The current step is one the user tapped back to redo: the UI gives "back to the original step". */
    val revisiting: Boolean = false,
    /** Gives the "start from a computer instead" card at the current step: wireless debugging is probably unusable or stuck. Not given when going on normally. */
    val usbFallback: Boolean = false,
    /** What brings the helper back after it stops (copied from [SetupInputs.restart]): it decides what the success page reminder and the "start from a computer instead" card say. */
    val restart: HelperRestart = HelperRestart.None,
) {
    /** Notifications cannot be sent (not allowed, or the "pairing" notification is off): the pairing code is entered in the notification, so fix this first. */
    val needsNotifications: Boolean
        get() = notifyIssue == PairingNotifyIssue.NotificationsOff || notifyIssue == PairingNotifyIssue.ChannelOff
}

/**
 * The state machine of the guide page: every input change (system settings switches, user confirmation, helper state, progress of finding the pairing window) recomputes everything, and no intermediate state is stored.
 * Success looks only at the helper: once connected it counts as set up, whatever was read before. Earlier steps read as done are ticked automatically; if read as not done and the user has not confirmed, it stops at that step,
 * but the user can tap "I have turned it on, next" at any time to go on, so no step can get stuck.
 * When a switch is read as off and not confirmed, go back to that step, whatever the helper was doing before.
 */
object PhoneSetupFlow {
    /** The kinds of failure while pairing or connecting that may be caused by an earlier switch not being on (a wrong pairing code shows the pairing window is open, so it does not count). */
    private val SWITCH_RELATED = setOf(BuiltinShellFailure.PairingWindowClosed, BuiltinShellFailure.ConnectFailed, BuiltinShellFailure.Unknown)

    /** The steps the user can tap back to redo: the auto-connect step has nothing for the user to do. */
    val REVISITABLE: Set<SetupStep> = SetupStep.entries.toSet() - SetupStep.Connect

    /** The steps that have "I have turned it on, next": they read system switches (accessibility has its own skip). */
    val CONFIRMABLE: Set<SetupStep> = setOf(SetupStep.DeveloperOptions, SetupStep.UsbDebugging, SetupStep.WirelessDebugging)

    /**
     * Whether to ask for the notification permission as soon as the setup page opens: the pairing code is typed into a
     * notification, and the user often goes to system settings before reaching the pairing step. Asked once, only while
     * setup still waits for the user and the permission is missing; when it is denied the page shows its usual row.
     */
    fun asksNotificationsOnOpen(phase: SetupPhase, permissionMissing: Boolean, alreadyAsked: Boolean): Boolean =
        permissionMissing && !alreadyAsked && phase == SetupPhase.Guide

    /**
     * Whether looking for the pairing window starts when the user leaves Aira from this step: from the wireless debugging
     * step on, and also when accessibility was skipped, so the pairing pop-up shows even if the user goes straight to
     * system settings without coming back to the pairing step first.
     */
    fun watchesPairingWhenLeaving(step: SetupStep?, accessibilitySkipped: Boolean): Boolean =
        step == SetupStep.WirelessDebugging || step == SetupStep.PairingCode ||
            (accessibilitySkipped && step != null && step != SetupStep.Connect)

    /** Stuck at [stallPoint] this long without progress: give "start from a computer instead". */
    const val STALL_MS = 45_000L

    /** These kinds of failure mean the wireless debugging route does not work, so give "start from a computer instead": pairing window not found, cannot connect, the helper started from the computer stopped. */
    private val USB_FAILURES = setOf(BuiltinShellFailure.PairingWindowClosed, BuiltinShellFailure.ConnectFailed, BuiltinShellFailure.UsbHelperStopped)

    fun view(i: SetupInputs): SetupView {
        if (unavailable(i)) return SetupView(SetupPhase.Unavailable, SetupStep.entries.associateWith { StepMark.Todo }, null, restart = i.restart)
        return steps(i).let { it.copy(usbFallback = usbFallback(it, i), restart = i.restart) }
    }

    /**
     * Whether phone operation can be set up in this environment: if the system cannot open the developer options page and has no wireless debugging item, there is no way to start the helper
     * (USB debugging and wireless debugging are both in developer options, and starting from a computer also needs USB debugging). If the helper is already running, starting, or has started before,
     * there is another way, so it does not count.
     */
    fun unavailable(developerSettingsMissing: Boolean, wirelessMissing: Boolean, status: BuiltinShellStatus, restart: HelperRestart): Boolean =
        developerSettingsMissing && wirelessMissing && restart == HelperRestart.None &&
            status != BuiltinShellStatus.Running && status != BuiltinShellStatus.Connecting

    fun unavailable(i: SetupInputs): Boolean =
        unavailable(i.developerSettingsMissing, i.wirelessMissing, i.status, i.restart)

    /**
     * Where the stall timer counts: stuck at the wireless debugging step, stuck at the pairing step with no pairing window found (the system never had a pairing service), or auto-connecting.
     * The earlier steps make the user look in system settings, and any amount of time is normal, so they do not count; the timer restarts from the beginning when the place changes.
     */
    fun stallPoint(v: SetupView): SetupStep? = when {
        v.phase == SetupPhase.Working -> SetupStep.Connect
        v.phase != SetupPhase.Guide -> null
        v.current == SetupStep.WirelessDebugging -> SetupStep.WirelessDebugging
        v.current == SetupStep.PairingCode && !v.portFound -> SetupStep.PairingCode
        else -> null
    }

    /**
     * Whether to give "start from a computer instead": the system has no wireless debugging, or the user says they cannot find it, are both given only after reaching the wireless debugging step (starting from a computer also needs the first two steps done);
     * pairing or connecting failed in the kinds above, or the user says it is on but the helper reads it as off; or stalled at [stallPoint] for more than [STALL_MS]. Not given at other times.
     */
    private fun usbFallback(v: SetupView, i: SetupInputs): Boolean {
        if (v.phase == SetupPhase.Success) return false
        val reachedWireless = v.phase == SetupPhase.Working || (v.current != null && v.current >= SetupStep.WirelessDebugging)
        return (reachedWireless && (i.wirelessMissing || i.usbAsked)) ||
            v.failure?.reason in USB_FAILURES ||
            (v.phase == SetupPhase.Failed && v.suspect?.step == SetupStep.WirelessDebugging) ||
            (stallPoint(v) != null && i.stalledMs >= STALL_MS)
    }

    private fun steps(i: SetupInputs): SetupView {
        val status = effectiveStatus(i.status, i.repair)
        if (status == BuiltinShellStatus.Running) return SetupView(SetupPhase.Success, marks(SetupStep.entries.size, i), null)
        val natural = natural(i, status)
        // While connecting, progress decides; if an earlier step is read as turned off, go back to that step first
        val back = i.revisit?.takeIf { it in REVISITABLE && status != BuiltinShellStatus.Connecting } ?: return natural
        val earlier = natural.phase == SetupPhase.Guide && natural.current != null && natural.current < back
        if (earlier) return natural
        // Other steps are still ticked or marked failed as before, and the step it was stopped at turns back to to-do
        val marks = natural.marks.mapValues { (_, m) -> if (m == StepMark.Current) StepMark.Todo else m } + (back to StepMark.Current)
        return guide(back, i).copy(marks = marks, revisiting = true)
    }

    /**
     * The look when not going back to redo. While connecting (including the helper changing hands, just started and waiting for the handoff), progress decides, and it does not go back to the wireless debugging step because it reads as off:
     * with a helper started from a computer, or when wireless debugging can be turned on for the user, the user does not need to turn it on. A helper started by the USB command that has stopped is likewise not guided to wireless debugging.
     */
    private fun natural(i: SetupInputs, status: BuiltinShellStatus): SetupView {
        if (blocks(SetupStep.DeveloperOptions, i)) return guide(SetupStep.DeveloperOptions, i)
        if (blocks(SetupStep.UsbDebugging, i)) return guide(SetupStep.UsbDebugging, i)
        if (blocks(SetupStep.Accessibility, i)) return guide(SetupStep.Accessibility, i)
        if (status == BuiltinShellStatus.Connecting) return working(i)
        if (status is BuiltinShellStatus.Failed && status.reason == BuiltinShellFailure.UsbHelperStopped) {
            return SetupView(
                SetupPhase.Failed, marks(SetupStep.Connect.ordinal, i, current = SetupStep.Connect, mark = StepMark.Failed), SetupStep.Connect,
                failure = status,
            )
        }
        // When the switch cannot be read, the helper's word decides; if the user confirmed, do not block
        val wirelessConfirmed = SetupStep.WirelessDebugging in i.confirmed
        val wirelessOff = !wirelessConfirmed &&
            (i.wirelessDebugging == false || (i.wirelessDebugging == null && status == BuiltinShellStatus.WirelessDebuggingOff))
        if (wirelessOff) return guide(SetupStep.WirelessDebugging, i)
        // The user says it is on but the helper reads it as off and does not connect: do not keep spinning, point out which step and give a button to go back
        if (status == BuiltinShellStatus.WirelessDebuggingOff && wirelessConfirmed && i.wirelessDebugging != true) {
            return SetupView(
                SetupPhase.Failed, marks(SetupStep.Connect.ordinal, i, current = SetupStep.Connect, mark = StepMark.Failed), SetupStep.Connect,
                suspect = SetupSuspect(SetupStep.WirelessDebugging, unreadable = i.wirelessDebugging == null),
            )
        }
        return when (status) {
            BuiltinShellStatus.Running -> error("handled above")
            BuiltinShellStatus.Connecting -> error("handled above")
            // Paired, wireless debugging on, but the state has not caught up: the implementation will connect automatically right away, so show "connecting" first
            BuiltinShellStatus.WirelessDebuggingOff -> working(i)
            BuiltinShellStatus.NotPaired -> guide(SetupStep.PairingCode, i)
            // The user paused Aira: it is not unconfigured. Stay at the "connect" step: resuming reconnects here.
            BuiltinShellStatus.Paused -> guide(SetupStep.Connect, i)
            is BuiltinShellStatus.Failed -> {
                val step = if (status.reason.duringPairing || status.fix == BuiltinShellFix.RePair) SetupStep.PairingCode else SetupStep.Connect
                SetupView(
                    SetupPhase.Failed, marks(step.ordinal, i, current = step, mark = StepMark.Failed), step, failure = status,
                    portFound = step == SetupStep.PairingCode && i.discovery is PairingDiscovery.Found,
                    notifyIssue = notifyIssue(step, i),
                    autoRead = step == SetupStep.PairingCode && i.accessibility,
                    suspect = if (status.reason in SWITCH_RELATED) suspect(i) else null,
                )
            }
        }
    }

    private fun working(i: SetupInputs) = SetupView(SetupPhase.Working, marks(SetupStep.Connect.ordinal, i, current = SetupStep.Connect), null)

    /** Read as not done at this step and the user has not confirmed (accessibility can still be skipped): stop at this step. */
    private fun blocks(step: SetupStep, i: SetupInputs): Boolean =
        detected(step, i) == false && step !in i.confirmed && !(step == SetupStep.Accessibility && i.accessibilitySkipped)

    /** Whether this step is done, read from system settings; null when it cannot be read or this step is not a switch. */
    fun detected(step: SetupStep, i: SetupInputs): Boolean? = when (step) {
        SetupStep.DeveloperOptions -> i.developerOptions
        SetupStep.UsbDebugging -> i.usbDebugging
        SetupStep.Accessibility -> i.accessibility
        SetupStep.WirelessDebugging -> i.wirelessDebugging
        SetupStep.PairingCode, SetupStep.Connect -> null
    }

    /** Pairing and connecting depend on developer options and wireless debugging: in order, find the first one read as off (reached here only after the user confirmed) or unreadable. */
    private fun suspect(i: SetupInputs): SetupSuspect? = when {
        !i.developerOptions -> SetupSuspect(SetupStep.DeveloperOptions, unreadable = false)
        i.wirelessDebugging != true -> SetupSuspect(SetupStep.WirelessDebugging, unreadable = i.wirelessDebugging == null)
        else -> null
    }

    private fun guide(step: SetupStep, i: SetupInputs) = SetupView(
        SetupPhase.Guide, marks(step.ordinal, i, current = step), step,
        portFound = step == SetupStep.PairingCode && i.discovery is PairingDiscovery.Found,
        notifyIssue = notifyIssue(step, i),
        autoRead = step == SetupStep.PairingCode && i.accessibility,
        showAppInfo = step == SetupStep.Accessibility && i.restrictedSettings,
    )

    private fun notifyIssue(step: SetupStep, i: SetupInputs): PairingNotifyIssue? = when {
        step != SetupStep.PairingCode -> null
        !i.notificationsAllowed -> PairingNotifyIssue.NotificationsOff
        i.pairingChannel == PairingChannelHealth.Off -> PairingNotifyIssue.ChannelOff
        i.pairingChannel == PairingChannelHealth.Lowered -> PairingNotifyIssue.NotHeadsUp
        else -> null
    }

    /** The two steps not taken when the helper was only started with the USB start command. */
    private val WIRELESS_STEPS = setOf(SetupStep.WirelessDebugging, SetupStep.PairingCode)

    /** The first [done] steps are done (skipped accessibility, and the wireless debugging and pairing not taken with a USB start, are recorded as skipped), [current] gets [mark], the rest are to-do. */
    private fun marks(done: Int, i: SetupInputs, current: SetupStep? = null, mark: StepMark = StepMark.Current): Map<SetupStep, StepMark> =
        SetupStep.entries.associateWith { s ->
            when {
                s.ordinal < done && s == SetupStep.Accessibility && !i.accessibility && s !in i.confirmed -> StepMark.Skipped
                s.ordinal < done && s in WIRELESS_STEPS && i.restart == HelperRestart.UsbCommand -> StepMark.Skipped
                s.ordinal < done -> StepMark.Done
                s == current -> mark
                else -> StepMark.Todo
            }
        }

    /** On "pair again", before pairing starts ([BuiltinShellStatus.Connecting]), whether the helper is running or not counts as not yet paired. */
    fun effectiveStatus(status: BuiltinShellStatus, repair: Boolean): BuiltinShellStatus =
        if (repair && status !is BuiltinShellStatus.Connecting) BuiltinShellStatus.NotPaired else status
}

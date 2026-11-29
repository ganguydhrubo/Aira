package com.ganguydhrubo.aira.settings.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.ganguydhrubo.aira.R
import androidx.compose.ui.res.stringResource
import com.ganguydhrubo.aira.ui.components.keepsKeyboard
import com.ganguydhrubo.aira.about.Diagnostics
import com.ganguydhrubo.aira.about.DiagnosticsCollector
import com.ganguydhrubo.aira.about.setupInputs
import android.content.ClipData
import android.content.ClipboardManager
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import com.ganguydhrubo.aira.ui.components.AiraDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import com.ganguydhrubo.aira.ui.components.AiraTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellFailure
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellFix
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellStatus
import com.ganguydhrubo.aira.core.device.shell.HelperRestart
import com.ganguydhrubo.aira.core.device.shell.PairingCode
import com.ganguydhrubo.aira.core.device.shell.PairingNotifyIssue
import com.ganguydhrubo.aira.core.device.shell.PhoneSetupFlow
import com.ganguydhrubo.aira.core.device.shell.SetupPhase
import com.ganguydhrubo.aira.core.device.shell.SetupStep
import com.ganguydhrubo.aira.core.device.shell.SetupView
import com.ganguydhrubo.aira.core.device.shell.StepMark
import com.ganguydhrubo.aira.settings.SystemStatus
import com.ganguydhrubo.aira.cap.phone.PhoneServices
import com.ganguydhrubo.aira.ui.components.PageBackground
import com.ganguydhrubo.aira.ui.components.GroupCard
import com.ganguydhrubo.aira.ui.components.TopBar
import com.ganguydhrubo.aira.ui.components.ListRow
import com.ganguydhrubo.aira.ui.components.RowValue
import com.ganguydhrubo.aira.ui.components.ValueTone
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.components.TileTone
import com.ganguydhrubo.aira.ui.components.RowChevron
import com.ganguydhrubo.aira.ui.components.AiraButton
import com.ganguydhrubo.aira.ui.components.ButtonKind
import com.ganguydhrubo.aira.ui.components.ButtonSize
import com.ganguydhrubo.aira.ui.components.cardSurface
import com.ganguydhrubo.aira.ui.components.FooterNote
import com.ganguydhrubo.aira.ui.components.ProgressDots
import com.ganguydhrubo.aira.ui.theme.AiraType
import com.ganguydhrubo.aira.ui.theme.AiraShapes
import com.ganguydhrubo.aira.ui.theme.AiraRadius
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.ganguydhrubo.aira.chat.ui.StepRow
import com.ganguydhrubo.aira.memory.ui.Link
import com.ganguydhrubo.aira.settings.ui.models.refresh
import com.ganguydhrubo.aira.setup.ui.Onboarding
import com.ganguydhrubo.aira.setup.ui.OnboardingStep
import com.ganguydhrubo.aira.ui.DiagnosticsSheet

/** Steps the user confirmed as done, still kept after rotating the screen or going to the background. */
private val StepSetSaver = Saver<Set<SetupStep>, String>(
    save = { set -> set.joinToString(",") { it.name } },
    restore = { s -> s.split(',').mapNotNull { n -> SetupStep.entries.firstOrNull { it.name == n } }.toSet() },
)

/**
 * "Set up phone operation" onboarding page: connected to the live status. Each step is ticked automatically by the system switches; when it cannot be read or not read accurately the user taps "I have turned it on, next".
 * Tapping an earlier step in the checklist lets you go back and redo it. When stopped at the pairing step it starts looking for the pairing window: if accessibility is on Aira reads the pairing code itself, otherwise a notification with an input box is sent.
 * [repair] means it was entered from "Re-pair" on the Settings page.
 */
@Composable
fun PhoneSetupScreen(status: SystemStatus, repair: Boolean, onFix: (Fix) -> Unit, onboarding: Boolean = false, onClose: () -> Unit) {
    val context = LocalContext.current
    val phone = remember { PhoneServices.of(context) }
    val pairing = phone.pairing
    val discovery by phone.shellControl.pairingDiscovery.collectAsState()
    val scanning by phone.shellManager.scanningPorts.collectAsState()
    val shell = status.builtinShell
    var repairStarted by rememberSaveable { mutableStateOf(false) }
    if (repair && !repairStarted) { repairStarted = true; pairing.startRepair() }
    val repairing by pairing.repairing.collectAsState()
    var confirmed by rememberSaveable(stateSaver = StepSetSaver) { mutableStateOf(emptySet<SetupStep>()) }
    var revisit by rememberSaveable { mutableStateOf<SetupStep?>(null) }
    var askedNotifications by rememberSaveable { mutableStateOf(false) }
    var accessibilitySkipped by rememberSaveable { mutableStateOf(false) }

    var diagnosticsOpen by rememberSaveable { mutableStateOf(false) }
    var usbAsked by rememberSaveable { mutableStateOf(false) }
    var stalledMs by remember { mutableLongStateOf(0L) }

    val inputs = status.setupInputs(discovery, repairing, accessibilitySkipped, confirmed, revisit, stalledMs, usbAsked)
    val view = PhoneSetupFlow.view(inputs)
    // Timer when staying at the same place without progress, restarted when moved elsewhere; once the time limit is reached there is no need to count any more
    val stallPoint = PhoneSetupFlow.stallPoint(view)
    LaunchedEffect(stallPoint) {
        stalledMs = 0L
        if (stallPoint == null) return@LaunchedEffect
        val start = SystemClock.elapsedRealtime()
        while (stalledMs < PhoneSetupFlow.STALL_MS) {
            delay(1_000L)
            stalledMs = SystemClock.elapsedRealtime() - start
        }
    }
    // Once "Start from computer instead" has appeared it is kept, and not withdrawn because connecting started again
    LaunchedEffect(view.usbFallback) { if (view.usbFallback) usbAsked = true }
    // The step to go back and redo: when it is read as going from off to on, automatically return to the original step, no need to tap again
    val revisitDetected = revisit?.let { PhoneSetupFlow.detected(it, inputs) }
    var revisitSawOff by rememberSaveable(revisit) { mutableStateOf(false) }
    LaunchedEffect(revisit, revisitDetected) {
        if (revisitDetected == false) revisitSawOff = true
        else if (revisitDetected == true && revisitSawOff) revisit = null
    }
    // Connecting started or already succeeded: the helper decides, no longer stay at the step we went back to
    LaunchedEffect(view.phase) { if (view.phase == SetupPhase.Working || view.phase == SetupPhase.Success) revisit = null }
    // Reaching the pairing step: start looking for the pairing window; if notifications are not allowed, request it now (the pairing code must be typed into a notification).
    // The "Pairing" notification being turned off must be turned on in system settings, no automatic jump there, the page gives a button
    LaunchedEffect(view.current) {
        if (view.current == SetupStep.PairingCode) pairing.begin()
    }
    // Leaving the onboarding page while at the pairing step usually means switching to system settings to open the pairing window (not necessarily by tapping "Go to wireless debugging"): from then on watch for another 10 minutes,
    // so that if the onboarding page is left for a long time, reading the pairing code and the code entry notification have not all already stopped
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (PhoneSetupFlow.watchesPairingWhenLeaving(view.current, accessibilitySkipped)) pairing.begin()
    }
    // Ask for notifications as soon as the page opens, before any button sends the user to system settings: otherwise the pairing pop-up cannot show
    LaunchedEffect(Unit) {
        val missing = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (PhoneSetupFlow.asksNotificationsOnOpen(view.phase, missing, askedNotifications)) {
            askedNotifications = true
            onFix(Fix.AllowNotifications)
        }
    }
    // After reaching the pairing step accessibility was disconnected by the system: do not go back to the accessibility step,
    // stay at the pairing step like a skip and say to enter it in the notification instead; if it connects again it reads by itself as before
    LaunchedEffect(view.current) {
        if (view.current == SetupStep.PairingCode) accessibilitySkipped = true
    }
    val notificationsOff = view.notifyIssue == PairingNotifyIssue.NotificationsOff
    LaunchedEffect(notificationsOff) {
        if (notificationsOff && !askedNotifications) {
            askedNotifications = true
            onFix(Fix.AllowNotifications)
        }
    }
    LaunchedEffect(view.phase) { if (view.phase == SetupPhase.Success) phone.setupPrompt.clear() }
    // When the onboarding page opens, have the "Start from computer" script ready (with a new token when the helper is not there)
    LaunchedEffect(Unit) { phone.shellManager.usbScript.refresh() }
    val usbCommand = remember { phone.shellManager.usbScript.command() }

    val copyUsbCommand = {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(PhoneSetupCopy.USB_TITLE, usbCommand))
        Toast.makeText(context, PhoneSetupCopy.USB_COPIED, Toast.LENGTH_SHORT).show()
    }
    // If setup was not completed, stop setting up: withdraw the pairing notification and stop looking for the pairing window (the code entry notification goes into the notification shade as soon as the pairing step is reached, and would hang there if not withdrawn; end also ends re-pairing).
    // While pairing or connecting let it finish, and if set up keep "Pairing succeeded"
    val close = {
        if (view.phase == SetupPhase.Guide || view.phase == SetupPhase.Failed) pairing.end() else pairing.cancelRepair()
        onClose()
    }
    BackHandler(onBack = close)
    PhoneSetupContent(
        view = view,
        onStepAction = { step ->
            when (step) {
                SetupStep.DeveloperOptions -> onFix(Fix.OpenAboutPhone)
                SetupStep.UsbDebugging -> onFix(Fix.OpenUsbDebugging)
                SetupStep.Accessibility -> onFix(Fix.OpenAccessibility)
                SetupStep.WirelessDebugging -> { pairing.begin(); onFix(Fix.OpenDeveloperOptions) }
                SetupStep.PairingCode -> { pairing.begin(); onFix(Fix.OpenWirelessDebugging) }
                SetupStep.Connect -> Unit
            }
        },
        onFailureFix = { fix ->
            when (fix) {
                BuiltinShellFix.Retry -> onFix(Fix.RetryPhoneHelper)
                BuiltinShellFix.RePair -> { pairing.begin(); onFix(Fix.OpenWirelessDebugging) }
                BuiltinShellFix.OpenWifi -> onFix(Fix.OpenWifi)
                BuiltinShellFix.OpenWirelessDebugging -> onFix(Fix.OpenWirelessDebugging)
                BuiltinShellFix.RunUsbCommand -> copyUsbCommand()
            }
        },
        onAllowNotifications = { onFix(Fix.AllowNotifications) },
        onOpenPairingChannel = { onFix(Fix.OpenPairingChannel) },
        headsUpLowered = status.notificationsAllowed && (status.attentionLowered || status.resultLowered),
        onOpenHeadsUp = { onFix(if (status.attentionLowered) Fix.OpenAttentionChannel else Fix.OpenResultChannel) },
        onConfirmStep = { step -> confirmed = confirmed + step; revisit = null },
        onSubmit = { code, port -> pairing.submit(code, port) },
        onClose = close,
        onAppInfo = { onFix(Fix.OpenAppInfo) },
        onSkipAccessibility = { accessibilitySkipped = true; revisit = null; pairing.begin() },
        onRevisit = { step -> revisit = step },
        onboarding = onboarding,
        onDiagnostics = { diagnosticsOpen = true },
        scanning = scanning,
        onConnectPort = { port ->
            phone.pairing.scope.launch {
                phone.sharedShell.reconnect()
                phone.shellManager.connectWithPort(port)
            }
        },
        usbCommand = usbCommand,
        onAskUsb = { usbAsked = true },
        onCopyUsbCommand = copyUsbCommand,
    )
    // From whichever step it is stuck on, diagnostics can be sent to the author: it uses this moment's input of the onboarding page, and the steps the user confirmed are in it too
    if (diagnosticsOpen) {
        DiagnosticsSheet(load = { Diagnostics.render(DiagnosticsCollector.collect(context, status, inputs)) }, onDismiss = { diagnosticsOpen = false })
    }
}

/**
 * The onboarding page without state, easy to test. The steps are a numbered checklist: done ones are ticked, the current one is lit and has a button, later ones are greyed.
 * The steps that read switches all have [onConfirmStep] ("I have turned it on, next"); done steps can be tapped, [onRevisit] goes back to redo, passing null goes back to the original step.
 * When [onboarding] is true it is the last step of first setup, with a row of page dots at the bottom. The code that [onSubmit] receives has already been validated as 6 digits.
 * When notifications cannot be sent at the pairing step ([SetupView.needsNotifications]), fixing notifications is the primary button: [onAllowNotifications] or [onOpenPairingChannel].
 * When [onDiagnostics] is not null there is always "Copy diagnostics" at the bottom, and in a failed state the failing step has one too.
 * Except on success, every stage has "Later" at the bottom, and back can always leave: the user is not trapped on this page.
 * When [scanning] is true the connect step says it is looking for the port on this device; when it cannot connect [onConnectPort] receives the wireless debugging port typed by the user (validated as 1-65535).
 * "Start from computer instead" only exists when [usbCommand] is not null: it does not normally appear, only the wireless debugging step has a line "Can't find wireless debugging?" ([onAskUsb]);
 * when [SetupView.usbFallback] is true, a card appears in the current step with one explanation, the command and a copy button ([onCopyUsbCommand]).
 * With [SetupPhase.Unavailable] this environment cannot set up phone operation: only one explanation card and "Got it", no steps listed.
 */
@Composable
fun PhoneSetupContent(
    view: SetupView,
    onStepAction: (SetupStep) -> Unit,
    onFailureFix: (BuiltinShellFix) -> Unit,
    onAllowNotifications: () -> Unit,
    onConfirmStep: (SetupStep) -> Unit,
    onSubmit: (code: String, port: Int?) -> Unit,
    onClose: () -> Unit,
    headsUpLowered: Boolean = false,
    onOpenHeadsUp: () -> Unit = {},
    onAppInfo: () -> Unit = {},
    onSkipAccessibility: () -> Unit = {},
    onRevisit: (SetupStep?) -> Unit = {},
    onboarding: Boolean = false,
    onOpenPairingChannel: () -> Unit = {},
    onDiagnostics: (() -> Unit)? = null,
    scanning: Boolean = false,
    onConnectPort: ((Int) -> Unit)? = null,
    usbCommand: String? = null,
    onAskUsb: () -> Unit = {},
    onCopyUsbCommand: () -> Unit = {},
) {
    val canRevisit = view.phase == SetupPhase.Guide || view.phase == SetupPhase.Failed
    fun revisitable(step: SetupStep) = canRevisit && step != view.current && step in PhoneSetupFlow.REVISITABLE &&
        view.marks.getValue(step) in setOf(StepMark.Done, StepMark.Skipped, StepMark.Failed)
    val c = AiraTheme.colors
    PageBackground {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars)) {
            TopBar(PhoneSetupCopy.BAR_TITLE, AiraIcons.Back, onClose, stringResource(R.string.back))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                if (view.phase == SetupPhase.Unavailable) {
                    // This environment has no way to start the helper: only explain, do not list steps that lead nowhere
                    GroupCard {
                        Column(Modifier.padding(16.dp).testTag("setup-unavailable")) {
                            Text(PhoneSetupCopy.UNAVAILABLE, style = AiraType.Body, fontWeight = FontWeight.SemiBold, color = c.ink)
                            Text(
                                PhoneSetupCopy.UNAVAILABLE_REASON, Modifier.padding(top = 8.dp),
                                style = AiraType.Body, color = c.ink2,
                            )
                        }
                    }
                } else {
                    if (view.phase == SetupPhase.Success) {
                        Text(
                            PhoneSetupCopy.SUCCESS_LINE, Modifier.padding(top = 4.dp, bottom = 16.dp).testTag("setup-success"),
                            style = AiraType.Body, fontWeight = FontWeight.SemiBold, color = c.ok,
                        )
                    } else {
                        Text(
                            PhoneSetupCopy.INTRO, Modifier.padding(top = 4.dp, bottom = 16.dp),
                            style = AiraType.Body, color = c.ink2,
                        )
                    }
                    GroupCard {
                        SetupStep.entries.forEach { step ->
                            StepRow(
                                step, view.marks.getValue(step), current = step == view.current, first = step.ordinal == 0,
                                onClick = if (revisitable(step)) ({ onRevisit(step) }) else null,
                            ) {
                                if (step == view.current) CurrentStepBody(
                                    step, view, onStepAction, onFailureFix, onAllowNotifications, onOpenPairingChannel, headsUpLowered, onOpenHeadsUp,
                                    onConfirmStep, onSubmit, onAppInfo, onSkipAccessibility, onRevisit, onDiagnostics, onConnectPort,
                                )
                                val working = step == SetupStep.Connect && view.phase == SetupPhase.Working
                                if (working) WorkingLine(scanning)
                                if (usbCommand != null && (step == view.current || working)) {
                                    if (view.usbFallback) UsbStartCard(view.restart, usbCommand, onCopyUsbCommand)
                                    else if (step == SetupStep.WirelessDebugging) LinkText(PhoneSetupCopy.USB_ASK, "setup-usb-ask", onAskUsb)
                                }
                            }
                        }
                    }
                    if (SetupStep.entries.any(::revisitable)) FooterNote(PhoneSetupCopy.REVISIT_NOTE)
                    if (view.phase != SetupPhase.Success) FooterNote(PhoneSetupCopy.SKIP_NOTE)
                }
            }
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
                if (view.phase == SetupPhase.Success) {
                    Text(
                        PhoneSetupCopy.successNote(view.restart), Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        style = AiraType.Caption, color = c.ink3, textAlign = TextAlign.Center,
                    )
                }
                if (onboarding) ProgressDots(Onboarding.DOTS, Onboarding.dot(OnboardingStep.Phone), Modifier.padding(bottom = 8.dp))
                when (view.phase) {
                    SetupPhase.Success -> AiraButton(
                        if (onboarding) PhoneSetupCopy.START_USING else PhoneSetupCopy.SUCCESS_DONE, onClose,
                        Modifier.fillMaxWidth().testTag("setup-done"),
                    )
                    SetupPhase.Unavailable -> AiraButton(stringResource(R.string.ok_got_it), onClose, Modifier.fillMaxWidth().testTag("setup-got-it"))
                    // While connecting, even when it cannot connect, you can leave first and continue in Settings later
                    SetupPhase.Guide, SetupPhase.Working, SetupPhase.Failed -> AiraButton(
                        PhoneSetupCopy.LATER, onClose, Modifier.fillMaxWidth().testTag("setup-later"),
                        kind = ButtonKind.Text, size = ButtonSize.Medium,
                    )
                }
                onDiagnostics?.let {
                    AiraButton(
                        PhoneSetupCopy.DIAGNOSTICS, it, Modifier.fillMaxWidth().testTag("setup-diagnostics"),
                        kind = ButtonKind.Text, size = ButtonSize.Small,
                    )
                }
            }
        }
    }
}

/**
 * Another way: start the helper from a computer over a USB cable. It sits in the current step as a light-coloured block like the other hints of this step: title, one explanation, the command and a copy button.
 * When the helper was started this way in the first place ([HelperRestart.UsbCommand]) the title says "Run once more".
 */
@Composable
private fun UsbStartCard(restart: HelperRestart, command: String, onCopy: () -> Unit) {
    val c = AiraTheme.colors
    val (title, body) = PhoneSetupCopy.usbCard(restart)
    Column(Modifier.padding(top = 10.dp).fillMaxWidth().background(c.accentSoft, AiraShapes.Chip).padding(12.dp).testTag("setup-usb")) {
        Text(title, style = AiraType.Body.copy(fontWeight = FontWeight.SemiBold), color = c.ink)
        Text(body, Modifier.padding(top = 2.dp), style = AiraType.Caption, color = c.ink2)
        Text(
            command, Modifier.padding(top = 8.dp).fillMaxWidth().background(c.fill, AiraShapes.Tile).padding(10.dp).testTag("setup-usb-command"),
            fontFamily = FontFamily.Monospace, style = AiraType.Hint, color = c.ink,
        )
        PillButton(PhoneSetupCopy.USB_COPY, primary = false, tag = "setup-usb-copy", onClick = onCopy)
    }
}

@Composable
private fun StepRow(step: SetupStep, mark: StepMark, current: Boolean, first: Boolean, onClick: (() -> Unit)?, body: @Composable () -> Unit) {
    val copy = PhoneSetupCopy.step(step)
    val c = AiraTheme.colors
    Box(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).testTag("setup-step-${step.name}")) {
        if (!first) Box(Modifier.padding(start = 58.dp).fillMaxWidth().height(0.5.dp).background(c.hair))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            StepBadge(step.ordinal + 1, mark)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        copy.title, Modifier.weight(1f), style = AiraType.Body,
                        fontWeight = if (mark == StepMark.Current || mark == StepMark.Failed) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (mark == StepMark.Todo || mark == StepMark.Skipped) c.ink3 else c.ink,
                    )
                    if (mark == StepMark.Done) RowValue(copy.done, ValueTone.Ok)
                    if (mark == StepMark.Skipped) RowValue(PhoneSetupCopy.ACCESSIBILITY_SKIPPED)
                }
                if (!current) Text(copy.brief, Modifier.padding(top = 2.dp), style = AiraType.Caption, color = if (mark == StepMark.Todo) c.ink3 else c.ink2)
                body()
            }
        }
    }
}

@Composable
private fun StepBadge(n: Int, mark: StepMark) {
    val c = AiraTheme.colors
    val bg = when (mark) {
        StepMark.Done -> c.ok
        StepMark.Current -> c.accent
        StepMark.Failed -> c.bad
        StepMark.Todo, StepMark.Skipped -> c.greySoft
    }
    Box(Modifier.size(28.dp).background(bg, CircleShape), contentAlignment = Alignment.Center) {
        when (mark) {
            StepMark.Done -> Icon(AiraIcons.Check, null, Modifier.size(15.dp), tint = c.onAccent)
            StepMark.Failed -> Icon(AiraIcons.Exclaim, null, Modifier.size(15.dp), tint = c.onAccent)
            else -> Text("$n", style = AiraType.Caption.copy(fontWeight = FontWeight.Bold), color = if (mark == StepMark.Todo || mark == StepMark.Skipped) c.ink3 else c.onAccent)
        }
    }
}

@Composable
private fun CurrentStepBody(
    step: SetupStep,
    view: SetupView,
    onStepAction: (SetupStep) -> Unit,
    onFailureFix: (BuiltinShellFix) -> Unit,
    onAllowNotifications: () -> Unit,
    onOpenPairingChannel: () -> Unit,
    headsUpLowered: Boolean,
    onOpenHeadsUp: () -> Unit,
    onConfirmStep: (SetupStep) -> Unit,
    onSubmit: (String, Int?) -> Unit,
    onAppInfo: () -> Unit,
    onSkipAccessibility: () -> Unit,
    onRevisit: (SetupStep?) -> Unit,
    onDiagnostics: (() -> Unit)?,
    onConnectPort: ((Int) -> Unit)?,
) {
    val copy = PhoneSetupCopy.step(step)
    Text(copy.body, Modifier.padding(top = 2.dp), style = AiraType.Caption, color = AiraTheme.colors.ink2)
    view.failure?.let { f ->
        val fc = PhoneSetupCopy.failure(f.reason)
        Column(
            Modifier.padding(top = 10.dp).fillMaxWidth().background(AiraTheme.colors.badSoft, AiraShapes.Chip).padding(12.dp),
        ) {
            Text(fc.title, style = AiraType.Body.copy(fontWeight = FontWeight.SemiBold), color = AiraTheme.colors.bad)
            Text(fc.body, Modifier.padding(top = 2.dp), style = AiraType.Caption, color = AiraTheme.colors.ink2)
        }
        // When the USB command must be run again, the card below already has the command and a copy button, so do not repeat one
        if (f.fix != BuiltinShellFix.RunUsbCommand || !view.usbFallback) {
            PillButton(PhoneSetupCopy.fixLabel(f.fix), primary = true, tag = "setup-fix") { onFailureFix(f.fix) }
        }
        // When the port cannot be found automatically: let the user type it from the "Wireless debugging" page
        if (step == SetupStep.Connect && f.reason == BuiltinShellFailure.ConnectFailed) onConnectPort?.let { ConnectPort(it) }
        if (view.phase == SetupPhase.Failed) onDiagnostics?.let { LinkText(PhoneSetupCopy.DIAGNOSTICS, "setup-diagnostics-failed", it) }
    }
    // The most likely cause of failure is in which earlier step: say it clearly, give a button to go back
    view.suspect?.let { s ->
        Text(
            PhoneSetupCopy.suspect(s),
            Modifier.padding(top = 10.dp).fillMaxWidth().background(AiraTheme.colors.warnSoft, AiraShapes.Chip).padding(12.dp)
                .testTag("setup-suspect"),
            style = AiraType.Caption, color = AiraTheme.colors.ink,
        )
        PillButton(PhoneSetupCopy.goBackTo(s.step), primary = view.failure == null, tag = "setup-suspect-back") { onRevisit(s.step) }
    }
    // Without accessibility the pairing code can only be typed into the notification: if the notification cannot be sent fix it first, this is the primary button of this step
    val fixNotificationsFirst = step == SetupStep.PairingCode && view.needsNotifications && !view.autoRead
    if (step == SetupStep.PairingCode) {
        when (view.notifyIssue) {
            PairingNotifyIssue.NotificationsOff -> {
                Text(PhoneSetupCopy.NEED_NOTIFICATIONS, Modifier.padding(top = 8.dp), style = AiraType.Caption, color = AiraTheme.colors.warn)
                PillButton(PhoneSetupCopy.ALLOW_NOTIFICATIONS, primary = fixNotificationsFirst, tag = "setup-notify-fix") { onAllowNotifications() }
            }
            PairingNotifyIssue.ChannelOff -> {
                Text(PhoneSetupCopy.PAIRING_CHANNEL_OFF, Modifier.padding(top = 8.dp), style = AiraType.Caption, color = AiraTheme.colors.warn)
                PillButton(PhoneSetupCopy.OPEN_PAIRING_CHANNEL, primary = fixNotificationsFirst, tag = "setup-notify-fix") { onOpenPairingChannel() }
            }
            // Can also pull down to type even when it does not pop up: only remind, do not take the primary button; when accessibility is on notifications are not used, so not mentioned
            PairingNotifyIssue.NotHeadsUp -> if (!view.autoRead) {
                Text(
                    PhoneSetupCopy.PAIRING_LOWERED,
                    Modifier.padding(top = 10.dp).fillMaxWidth().background(AiraTheme.colors.warnSoft, AiraShapes.Chip).padding(12.dp)
                        .testTag("setup-pairing-lowered"),
                    style = AiraType.Caption, color = AiraTheme.colors.ink,
                )
                PillButton(PhoneSetupCopy.OPEN_HEADS_UP, primary = false, tag = "setup-pairing-lowered-open") { onOpenPairingChannel() }
            }
            null -> Unit
        }
        if (headsUpLowered && !view.needsNotifications) {
            Column(
                Modifier.padding(top = 10.dp).fillMaxWidth().background(AiraTheme.colors.warnSoft, AiraShapes.Chip).padding(12.dp)
                    .testTag("setup-heads-up"),
            ) {
                Text(PhoneSetupCopy.HEADS_UP_LOWERED, style = AiraType.Body.copy(fontWeight = FontWeight.SemiBold), color = AiraTheme.colors.warn)
            }
            PillButton(PhoneSetupCopy.OPEN_HEADS_UP, primary = false, tag = "setup-heads-up-open") { onOpenHeadsUp() }
        }
        if (view.autoRead) AutoReadHint() else NotifyGuide()
        if (view.portFound && !view.autoRead) Text(PhoneSetupCopy.PORT_FOUND, Modifier.padding(top = 8.dp), style = AiraType.Caption, color = AiraTheme.colors.ok)
    }
    // Skipping the accessibility step is recommended: after pairing Aira turns it on itself and is not blocked by "Restricted settings"
    val a11y = step == SetupStep.Accessibility
    if (a11y) PillButton(PhoneSetupCopy.ACCESSIBILITY_SKIP, primary = true, tag = "setup-skip-a11y", onClick = onSkipAccessibility)
    if (view.failure == null && copy.action != null) {
        PillButton(copy.action, primary = !a11y && !fixNotificationsFirst, tag = "setup-action") { onStepAction(step) }
    }
    if (a11y && view.showAppInfo) PillButton(PhoneSetupCopy.APP_INFO, primary = false, tag = "setup-app-info", onClick = onAppInfo)
    // A switch that was read is only a reference: if the user says it is on, move on, no step can ever get stuck
    if (step in PhoneSetupFlow.CONFIRMABLE) PillButton(PhoneSetupCopy.TURNED_ON_NEXT, primary = false, tag = "setup-confirm") { onConfirmStep(step) }
    if (step == SetupStep.PairingCode) ManualCode(askPort = !view.portFound, onSubmit = onSubmit)
    if (view.revisiting) LinkText(PhoneSetupCopy.REVISIT_BACK, "setup-revisit-back") { onRevisit(null) }
}

@Composable
private fun LinkText(text: String, tag: String?, onClick: () -> Unit) {
    Text(
        text, Modifier.padding(top = 6.dp).clickable(onClick = onClick).padding(vertical = 4.dp).then(if (tag != null) Modifier.testTag(tag) else Modifier),
        style = AiraType.Caption, color = AiraTheme.colors.accent,
    )
}

/** Accessibility is on: before going to system settings say that Aira will read the pairing code itself. */
@Composable
private fun AutoReadHint() {
    val c = AiraTheme.colors
    Row(
        Modifier.padding(top = 10.dp).fillMaxWidth().background(c.okSoft, AiraShapes.Chip)
            .padding(12.dp).testTag("setup-pairing-hint"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(AiraIcons.Check, null, Modifier.size(20.dp), tint = c.ok)
        Column {
            Text(PhoneSetupCopy.AUTO_READ_HINT, style = AiraType.Body.copy(fontWeight = FontWeight.SemiBold), color = c.ink)
            // Some systems stop Aira's accessibility and freeze the background as soon as Settings is entered: when it cannot be read the code entry notification is already in the notification shade
            Text(PhoneSetupCopy.AUTO_READ_FALLBACK, Modifier.padding(top = 4.dp), style = AiraType.Caption, color = c.ink2)
        }
    }
}

/** Accessibility is off: a three-line numbered illustration shows how to enter the pairing code into the notification, without leaving the pairing window. */
@Composable
private fun NotifyGuide() {
    val c = AiraTheme.colors
    val icons = listOf(AiraIcons.Phone, AiraIcons.Bell, AiraIcons.Key)
    Column(
        Modifier.padding(top = 10.dp).fillMaxWidth().background(c.accentSoft, AiraShapes.Chip)
            .padding(12.dp).testTag("setup-pairing-guide"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PhoneSetupCopy.NOTIFY_GUIDE.forEachIndexed { i, line ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(22.dp).background(c.accent, CircleShape), contentAlignment = Alignment.Center) {
                    Text("${i + 1}", style = AiraType.Hint.copy(fontWeight = FontWeight.Bold), color = c.onAccent)
                }
                Icon(icons[i], null, Modifier.size(18.dp), tint = c.accent)
                Text(line, Modifier.weight(1f), style = AiraType.Body.copy(fontWeight = FontWeight.Medium), color = c.ink)
            }
        }
    }
}

/** Fallback when the notification did not pop up: type the code directly in the App (and the port too when the pairing window cannot be found). */
@Composable
private fun ManualCode(askPort: Boolean, onSubmit: (String, Int?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var code by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Text(
        PhoneSetupCopy.MANUAL_TOGGLE, Modifier.padding(top = 8.dp).clickable { open = !open }.padding(vertical = 4.dp).testTag("setup-manual"),
        style = AiraType.Caption, color = AiraTheme.colors.accent,
    )
    if (!open) return
    Text(PhoneSetupCopy.MANUAL_HINT, style = AiraType.Hint, color = AiraTheme.colors.ink3)
    AiraTextField(
        code, { code = it; error = null }, Modifier.fillMaxWidth().padding(top = 6.dp).keepsKeyboard().testTag("setup-code"),
        label = { Text(PhoneSetupCopy.CODE_LABEL) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
    )
    if (askPort) {
        AiraTextField(
            port, { port = it; error = null }, Modifier.fillMaxWidth().padding(top = 6.dp).keepsKeyboard().testTag("setup-port"),
            label = { Text(PhoneSetupCopy.PORT_LABEL) }, supportingText = { Text(PhoneSetupCopy.PORT_HINT) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
    }
    error?.let { Text(it, Modifier.padding(top = 4.dp), style = AiraType.Hint, color = AiraTheme.colors.bad) }
    PillButton(PhoneSetupCopy.SUBMIT, primary = true, tag = "setup-submit") {
        val c = PairingCode.normalize(code)
        val p = if (askPort && port.isNotBlank()) PairingCode.port(port) else null
        error = when {
            c == null -> PhoneSetupCopy.CODE_INVALID
            askPort && port.isNotBlank() && p == null -> PhoneSetupCopy.PORT_INVALID
            else -> null
        }
        if (error == null && c != null) onSubmit(c, p)
    }
}

/** The wireless debugging port typed by the user: may be pasted as a whole "IP address and port" (take what is after the last colon), contain spaces or full-width digits; null if not in 1-65535. */
internal object ConnectPortInput {
    fun parse(text: String): Int? {
        val tail = text.substringAfterLast(':').substringAfterLast('\uFF1A')
        val digits = tail.filterNot { it.isWhitespace() }.map { c -> if (c in '\uFF10'..'\uFF19') '0' + (c - '\uFF10') else c }.joinToString("")
        return PairingCode.port(digits)
    }
}

/** Fallback when it cannot connect: type the port from the "Wireless debugging" page and tap "Connect". */
@Composable
private fun ConnectPort(onConnect: (Int) -> Unit) {
    var port by rememberSaveable { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    AiraTextField(
        port, { port = it; invalid = false }, Modifier.fillMaxWidth().padding(top = 10.dp).keepsKeyboard().testTag("setup-connect-port"),
        label = { Text(PhoneSetupCopy.CONNECT_PORT_LABEL) },
        supportingText = { Text(if (invalid) PhoneSetupCopy.PORT_INVALID else PhoneSetupCopy.CONNECT_PORT_HINT, color = if (invalid) AiraTheme.colors.bad else AiraTheme.colors.ink3) },
        singleLine = true, isError = invalid,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
    PillButton(PhoneSetupCopy.CONNECT_PORT_SUBMIT, primary = false, tag = "setup-connect-port-submit") {
        val p = ConnectPortInput.parse(port)
        invalid = p == null
        if (p != null) onConnect(p)
    }
}

@Composable
private fun WorkingLine(scanning: Boolean) {
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CircularProgressIndicator(Modifier.size(16.dp), color = AiraTheme.colors.accent, strokeWidth = 2.dp)
        Text(
            if (scanning) PhoneSetupCopy.SCANNING_PORTS else PhoneSetupCopy.WORKING, Modifier.testTag("setup-working"),
            style = AiraType.Caption, color = AiraTheme.colors.ink2,
        )
    }
}

@Composable
private fun PillButton(text: String, primary: Boolean, tag: String? = null, onClick: () -> Unit) {
    AiraButton(
        text, onClick, Modifier.padding(top = 10.dp).then(if (tag != null) Modifier.testTag(tag) else Modifier),
        kind = if (primary) ButtonKind.Primary else ButtonKind.Tonal, size = ButtonSize.Small,
    )
}

// ---------- ---------- Settings page "Advanced" ----------

/** Three rows of the built-in helper in the "Advanced" group: status, re-pair, unpair (needs confirmation). Cannot unpair if never paired. */
@Composable
fun PhoneHelperSection(status: BuiltinShellStatus, onRepair: () -> Unit, onUnpair: () -> Unit, usbDebugging: Boolean = true) {
    var confirming by remember { mutableStateOf(false) }
    GroupCard {
        val (value, tone) = PhoneSetupCopy.statusValue(status)
        ListRow(AiraIcons.Phone, PhoneSetupCopy.ROW_TITLE, PhoneSetupCopy.statusLine(status, usbDebugging), first = true) {
            RowValue(value, tone)
        }
        ListRow(AiraIcons.Link, PhoneSetupCopy.REPAIR, note = PhoneSetupCopy.REPAIR_SUBTITLE, onClick = onRepair) {
            RowChevron()
        }
        val paired = status != BuiltinShellStatus.NotPaired
        ListRow(
            AiraIcons.Close, PhoneSetupCopy.UNPAIR,
            titleColor = if (paired) AiraTheme.colors.bad else AiraTheme.colors.ink3, tone = if (paired) TileTone.Bad else TileTone.Neutral, onClick = if (paired) ({ confirming = true }) else null,
        )
    }
    if (confirming) {
        AiraDialog(
            onDismissRequest = { confirming = false },
            title = { Text(PhoneSetupCopy.UNPAIR_TITLE) },
            text = { Text(PhoneSetupCopy.UNPAIR_BODY) },
            confirmButton = { TextButton({ confirming = false; onUnpair() }) { Text(PhoneSetupCopy.UNPAIR_CONFIRM, color = AiraTheme.colors.bad) } },
            dismissButton = { TextButton({ confirming = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

// ---------- ---------- Chat page ----------

/** The line under the task card when a task needs the phone but phone operation is not ready. */
@Composable
fun PhoneSetupLine(onOpen: () -> Unit) {
    val shape = AiraShapes.Card
    Row(
        Modifier.fillMaxWidth().padding(bottom = 12.dp).cardSurface(AiraTheme.colors, shape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(PhoneSetupCopy.DEGRADED_LINE, Modifier.weight(1f), style = AiraType.Caption, color = AiraTheme.colors.ink2)
        Text(
            PhoneSetupCopy.DEGRADED_ACTION, Modifier.clickable(onClick = onOpen).padding(4.dp).testTag("phone-setup-open"),
            style = AiraType.Body.copy(fontWeight = FontWeight.SemiBold), color = AiraTheme.colors.accent,
        )
    }
}

package com.ganguydhrubo.aira.settings.ui

import android.content.Context
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.cap.phone.PhoneServices
import com.ganguydhrubo.aira.cap.phone.a11y.ScreenAccessibility
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellStatus
import com.ganguydhrubo.aira.settings.AiraPause
import com.ganguydhrubo.aira.task.AiraPauseControl
import com.ganguydhrubo.aira.task.PauseResult
import com.ganguydhrubo.aira.task.ResumeStep
import com.ganguydhrubo.aira.task.planResumeSteps
import kotlinx.coroutines.launch
import com.ganguydhrubo.aira.ui.components.GroupCard
import com.ganguydhrubo.aira.ui.components.GroupLabel
import com.ganguydhrubo.aira.ui.components.ListRow
import com.ganguydhrubo.aira.ui.components.PageScaffold
import com.ganguydhrubo.aira.ui.components.RowValue
import com.ganguydhrubo.aira.ui.components.StateCard
import com.ganguydhrubo.aira.ui.components.TileTone
import com.ganguydhrubo.aira.ui.components.ValueTone
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType

/**
 * "Pause Aira" page: one tap stops all of Aira's work, one tap resumes it.
 *
 * Pausing stops tasks, blocks new tasks and schedules, turns off Aira's accessibility service and wireless debugging, and stops the built-in helper; the wireless debugging pairing is kept,
 * on resume it reconnects directly without a new pairing code. If the accessibility service can be repaired automatically, wait for it first; only if it cannot be repaired is it listed as a step for the user.
 * Whenever the pause flag, helper state or accessibility instance changes the system is read again, so the UI is always measured and not what was recorded last time.
 */
@Composable
fun PauseScreen(onBack: () -> Unit, onFix: (Fix) -> Unit) {
    val context = LocalContext.current
    val control = remember { AiraPauseControl.create(context) }
    val phone = remember { PhoneServices.of(context) }
    val paused by AiraPause.get(context).state.collectAsState()
    val shellStatus by phone.shellControl.status.collectAsState()
    val a11yInstance by ScreenAccessibility.instance.collectAsState()
    var state by remember { mutableStateOf(control.snapshot()) }
    var notice by remember { mutableStateOf<String?>(null) }
    // Resume was tapped and accessibility is still waiting for the result of the automatic repair: meanwhile "Go to system settings to turn on" is not listed as a step
    var a11yRestoring by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(paused, shellStatus, a11yInstance) { state = control.snapshot() }

    val helperText = when (state.helper) {
        BuiltinShellStatus.Running -> stringResource(R.string.pause_helper_running)
        BuiltinShellStatus.Paused -> stringResource(R.string.pause_helper_paused)
        BuiltinShellStatus.Connecting -> stringResource(R.string.pause_helper_connecting)
        else -> stringResource(R.string.pause_helper_not_running)
    }
    val helperTone = when (state.helper) {
        BuiltinShellStatus.Running -> ValueTone.Ok
        BuiltinShellStatus.Paused -> ValueTone.Plain
        else -> ValueTone.Bad
    }
    val wirelessText = stringResource(if (state.wirelessDebugging) R.string.state_on else R.string.state_off)
    val (a11yText, a11yTone) = StatusCopy.accessibilityValue(state.accessibility)
    // When not paused, work out from the real state which steps are left for the user to do by hand after resuming.
    val resumeSteps = if (state.paused) emptyList() else planResumeSteps(state).let { steps ->
        if (a11yRestoring) steps - ResumeStep.OpenAccessibilitySettings else steps
    }

    PageScaffold(stringResource(R.string.pause_title), onBack) {
        StateCard(
            AiraIcons.Power,
            stringResource(if (state.paused) R.string.pause_paused_title else R.string.pause_active_title),
            stringResource(if (state.paused) R.string.pause_paused_body else R.string.pause_active_body),
            if (state.paused) TileTone.Ok else TileTone.Warn,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.pause_explain),
            style = AiraType.Caption, color = AiraTheme.colors.ink2,
        )
        Spacer(Modifier.height(12.dp))

        GroupLabel(stringResource(R.string.pause_status_label))
        GroupCard {
            ListRow(
                AiraIcons.Shield, stringResource(R.string.pause_a11y_label), null, first = true,
            ) { RowValue(a11yText, a11yTone) }
            ListRow(
                AiraIcons.Wrench, stringResource(R.string.pause_wireless_label), null,
            ) { RowValue(wirelessText, if (state.paused && state.wirelessDebugging) ValueTone.Bad else ValueTone.Plain) }
            ListRow(
                AiraIcons.Phone, stringResource(R.string.pause_helper_label), null,
            ) { RowValue(helperText, helperTone) }
        }
        Spacer(Modifier.height(12.dp))

        GroupCard {
            if (state.paused) {
                ListRow(
                    AiraIcons.Power, stringResource(R.string.pause_resume),
                    stringResource(R.string.pause_resume_sub), first = true,
                    onClick = click@{
                        if (busy) return@click
                        busy = true
                        scope.launch {
                            try {
                                val result = control.resume()
                                state = control.snapshot()
                                if (result == null) {
                                    notice = context.getString(R.string.pause_save_failed)
                                    return@launch
                                }
                                notice = null
                                if (ResumeStep.OpenAccessibilitySettings in result.steps) {
                                    a11yRestoring = true
                                    try { control.awaitAccessibilityRepair() } finally { a11yRestoring = false }
                                    state = control.snapshot()
                                }
                                if (planResumeSteps(state).isEmpty()) notice = context.getString(R.string.pause_resumed)
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { }
            } else {
                ListRow(
                    AiraIcons.Power, stringResource(R.string.pause_action),
                    stringResource(R.string.pause_action_sub), first = true,
                    onClick = click@{
                        if (busy) return@click
                        busy = true
                        scope.launch {
                            try {
                                val result = control.pause()
                                state = control.snapshot()
                                notice = result?.let { pauseNotice(context, it) }
                                    ?: context.getString(R.string.pause_save_failed)
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { }
            }
        }

        if (!state.paused && a11yRestoring) {
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.pause_a11y_restoring),
                style = AiraType.Caption, color = AiraTheme.colors.ink2,
            )
        }

        // Steps left after resuming that the App cannot do itself: every step is a button going straight to system settings.
        if (!state.paused && resumeSteps.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.pause_resume_note),
                style = AiraType.Caption, color = AiraTheme.colors.ink2,
            )
            Spacer(Modifier.height(12.dp))
            GroupCard {
                resumeSteps.forEachIndexed { index, step ->
                    val (icon, label, fix) = when (step) {
                        ResumeStep.OpenAccessibilitySettings ->
                            Triple(AiraIcons.Shield, stringResource(R.string.pause_step_a11y), Fix.OpenAccessibility)
                        ResumeStep.OpenWirelessDebuggingPage ->
                            Triple(AiraIcons.Wrench, stringResource(R.string.pause_step_wireless), Fix.OpenWirelessDebugging)
                        ResumeStep.RePairHelper ->
                            Triple(AiraIcons.Phone, stringResource(R.string.pause_step_repair), Fix.OpenPhoneSetup)
                    }
                    ListRow(
                        icon, label, null, first = index == 0,
                        onClick = { onFix(fix) },
                    ) { }
                }
            }
        }

        // The helper is paired but not connected yet (for example just resumed, waiting for Wi-Fi): connect again manually.
        if (!state.paused && state.helperPaired &&
            state.helper != BuiltinShellStatus.Running && state.helper != BuiltinShellStatus.Connecting
        ) {
            Spacer(Modifier.height(12.dp))
            GroupCard {
                ListRow(
                    AiraIcons.Refresh, stringResource(R.string.pause_reconnect), null, first = true,
                    onClick = { onFix(Fix.RetryPhoneHelper) },
                ) { }
            }
        }

        notice?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, style = AiraType.Caption, color = AiraTheme.colors.ink2)
        }
    }
}

/** A line of explanation after pausing: if tasks were stopped say that first; for items not turned off, say item by item where the user must go to turn them off. */
private fun pauseNotice(context: Context, result: PauseResult): String = buildList {
    if (result.tasksStopped) add(context.getString(R.string.pause_tasks_stopped))
    if (result.complete) add(context.getString(R.string.pause_done))
    if (result.accessibilityNeedsManual) add(context.getString(R.string.pause_a11y_manual))
    if (result.wirelessNeedsManual) add(context.getString(R.string.pause_wireless_manual))
}.joinToString(" ")

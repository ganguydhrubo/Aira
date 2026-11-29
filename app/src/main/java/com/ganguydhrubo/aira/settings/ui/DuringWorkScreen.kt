package com.ganguydhrubo.aira.settings.ui

import com.ganguydhrubo.aira.i18n.trPlural
import com.ganguydhrubo.aira.R
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.ganguydhrubo.aira.settings.DeviceAccessSettings
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.ui.components.AiraSwitch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import com.ganguydhrubo.aira.ui.components.AiraDialog
import com.ganguydhrubo.aira.ui.components.AiraTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.ui.components.FooterNote
import com.ganguydhrubo.aira.ui.components.GroupCard
import com.ganguydhrubo.aira.ui.components.GroupLabel
import com.ganguydhrubo.aira.ui.components.ListRow
import com.ganguydhrubo.aira.ui.components.PageScaffold
import com.ganguydhrubo.aira.ui.components.RadioRow
import com.ganguydhrubo.aira.ui.components.RowChevron
import com.ganguydhrubo.aira.ui.components.RowValue
import com.ganguydhrubo.aira.ui.components.focusHighlightTarget
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import com.ganguydhrubo.aira.core.cap.phone.OperatingPace
import com.ganguydhrubo.aira.core.model.usage.TokenBudgetLimits
import com.ganguydhrubo.aira.device.ui.DeviceAccessSection

/**
 * Settings > Task run: autonomous mode is off by default; keep screen on and muting the operated app are on by default and can be turned off; when [parallel] is not null (the experimental switch is on) there is one more row for the number of parallel tasks.
 * The next group is the operation pace: fast / standard (default) / human-like, takes effect from the next task.
 * When [deviceAccess] is not null, the "Run local tasks while locked" group is shown: independent of the remote switch of "Connect to computer", the credential editor is shared.
 * [scrollState] is passed in by whoever switches pages, so returning from "Operation pace" keeps the original position.
 */
@Composable
fun DuringWorkScreen(
    keepScreenOn: Boolean, onKeepScreenOn: (Boolean) -> Unit,
    muteTarget: Boolean, onMuteTarget: (Boolean) -> Unit,
    parallel: ParallelSetting?, onParallelMax: (Int) -> Unit, onBack: () -> Unit,
    pocketGuard: Boolean = false, onPocketGuard: (Boolean) -> Unit = {},
    pocketCompletionLock: Boolean = false, onPocketCompletionLock: (Boolean) -> Unit = {},
    autonomous: Boolean = false, onAutonomous: (Boolean) -> Unit = {},
    operatingPace: OperatingPace = OperatingPace.DEFAULT, onOperatingPace: (OperatingPace) -> Unit = {},
    onOpenAppPace: () -> Unit = {},
    selfConfig: Boolean = false, onSelfConfig: (Boolean) -> Unit = {},
    selfOperate: Boolean = false, onSelfOperate: (Boolean) -> Unit = {},
    pipOperate: Boolean = false, onPipOperate: (Boolean) -> Unit = {},
    externalSchedule: Boolean = false, onExternalSchedule: (Boolean) -> Unit = {},
    stepLimit: Int? = null, onStepLimit: (Int?) -> Unit = {},
    triggerRunMinutes: Int? = null, onTriggerRunMinutes: (Int?) -> Unit = {},
    sandboxBudgetMinutes: Int = 30, onSandboxBudgetMinutes: (Int) -> Unit = {},
    attachmentMaxMb: Int = 200, onAttachmentMaxMb: (Int) -> Unit = {},
    workspaceMaxGb: Int = 4, onWorkspaceMaxGb: (Int) -> Unit = {},
    tokenBudget: Long? = null, onTokenBudget: (Long?) -> Unit = {},
    showTaskCost: Boolean = false, onShowTaskCost: (Boolean) -> Unit = {},
    deviceAccess: DeviceAccessSettings? = null,
    scrollState: ScrollState = rememberScrollState(),
) {
    val context = LocalContext.current
    var editingLimit by remember { mutableStateOf(false) }
    var editingTriggerLimit by remember { mutableStateOf(false) }
    var customLimit by remember { mutableStateOf("") }
    var editingTokenBudget by remember { mutableStateOf(false) }
    var customTokenBudget by remember { mutableStateOf("") }
    PageScaffold(stringResource(R.string.settings_during_work), onBack, scrollState = scrollState) {
        GroupLabel(AutonomyCopy.GROUP)
        GroupCard {
            ListRow(
                null, AutonomyCopy.TITLE, note = AutonomyCopy.SUBTITLE, first = true,
                onClick = { onAutonomous(!autonomous) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.AUTONOMOUS),
            ) {
                AiraSwitch(autonomous, onAutonomous, Modifier.testTag("work-autonomous"))
            }
        }
        GroupCard {
            ListRow(
                AiraIcons.Sun, stringResource(R.string.settings_keep_on), first = true,
                onClick = { onKeepScreenOn(!keepScreenOn) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.KEEP_SCREEN_ON),
            ) {
                AiraSwitch(keepScreenOn, onKeepScreenOn, Modifier.testTag("work-keep-screen-on"))
            }
            val pocketAvailable = remember { com.ganguydhrubo.aira.pocket.PocketGuardManager.sensorsAvailable(context) }
            ListRow(
                AiraIcons.Shield, stringResource(R.string.pocket_guard_title),
                note = stringResource(if (pocketAvailable) R.string.pocket_guard_summary else R.string.pocket_guard_unavailable),
                onClick = { if (pocketAvailable || pocketGuard) onPocketGuard(!pocketGuard) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.POCKET_GUARD),
            ) {
                AiraSwitch(pocketGuard, onPocketGuard, Modifier.testTag("work-pocket-guard"), enabled = pocketAvailable || pocketGuard)
            }
            ListRow(
                AiraIcons.Lock, stringResource(R.string.pocket_completion_lock_title),
                note = stringResource(if (pocketAvailable) R.string.pocket_completion_lock_summary else R.string.pocket_guard_unavailable),
                onClick = { if (pocketAvailable || pocketCompletionLock) onPocketCompletionLock(!pocketCompletionLock) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.POCKET_COMPLETION_LOCK),
            ) {
                AiraSwitch(pocketCompletionLock, onPocketCompletionLock, Modifier.testTag("work-pocket-completion-lock"), enabled = pocketAvailable || pocketCompletionLock)
            }
            ListRow(
                AiraIcons.Mute, stringResource(R.string.settings_mute),
                onClick = { onMuteTarget(!muteTarget) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.MUTE_TARGET),
            ) {
                AiraSwitch(muteTarget, onMuteTarget, Modifier.testTag("work-mute-target"))
            }
            ListRow(
                AiraIcons.Clock, stringResource(R.string.settings_step_limit),
                onClick = { customLimit = stepLimit?.takeIf { it !in STEP_LIMIT_PRESETS }?.toString().orEmpty(); editingLimit = true },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.STEP_LIMIT),
            ) {
                RowValue(stepLimit?.let { trPlural(R.plurals.chat_steps_n, it) } ?: stringResource(R.string.settings_step_limit_off))
                RowChevron()
            }
            ListRow(
                AiraIcons.Clock, stringResource(R.string.settings_trigger_run_limit),
                onClick = { editingTriggerLimit = true },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.TRIGGER_RUN_LIMIT),
            ) {
                RowValue(triggerRunMinutes?.let { trPlural(R.plurals.settings_trigger_run_minutes_n, it) } ?: stringResource(R.string.settings_step_limit_off))
                RowChevron()
            }
            TierSettingRow(R.string.settings_sandbox_budget, R.string.settings_sandbox_budget_sub, FeatureFlags.SANDBOX_BUDGET_MINUTES,
                R.plurals.settings_sandbox_budget_minutes_n, sandboxBudgetMinutes, onSandboxBudgetMinutes,
                Modifier.focusHighlightTarget(SettingsFocusKey.SANDBOX_BUDGET))
            TierSettingRow(R.string.settings_attachment_file_limit, R.string.settings_attachment_file_limit_sub, FeatureFlags.ATTACHMENT_FILE_LIMIT_MB,
                R.plurals.settings_attachment_file_limit_mb_n, attachmentMaxMb, onAttachmentMaxMb,
                Modifier.focusHighlightTarget(SettingsFocusKey.ATTACHMENT_LIMIT))
            TierSettingRow(R.string.settings_workspace_size_limit, R.string.settings_workspace_size_limit_sub, FeatureFlags.WORKSPACE_LIMIT_GB,
                R.plurals.settings_workspace_size_limit_gb_n, workspaceMaxGb, onWorkspaceMaxGb,
                Modifier.focusHighlightTarget(SettingsFocusKey.WORKSPACE_LIMIT))
            ListRow(
                AiraIcons.Clock, stringResource(R.string.settings_task_token_budget),
                onClick = {
                    customTokenBudget = tokenBudget?.takeIf { it !in TokenBudgetLimits.PRESETS }?.toString().orEmpty()
                    editingTokenBudget = true
                },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.TOKEN_BUDGET),
            ) {
                RowValue(tokenBudget?.let(::tokenBudgetNumber) ?: stringResource(R.string.settings_token_budget_unlimited))
                RowChevron()
            }
            ListRow(
                null, stringResource(R.string.settings_show_task_cost),
                onClick = { onShowTaskCost(!showTaskCost) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.SHOW_TASK_COST),
            ) {
                AiraSwitch(showTaskCost, onShowTaskCost, Modifier.testTag("work-show-task-cost"))
            }
            parallel?.let { ParallelRow(it, onParallelMax, Modifier.focusHighlightTarget(SettingsFocusKey.PARALLEL_TASKS)) }
        }
        // Run local tasks while locked: an independent switch plus the shared lock-screen credential editor (group name and footnote say it is independent of the remote switch)
        deviceAccess?.let { DeviceAccessSection(it, localTasks = true) }
        if (editingLimit) StepLimitDialog(
            current = stepLimit,
            custom = customLimit,
            onCustom = { customLimit = it.filter(Char::isDigit).take(3) },
            onPick = { onStepLimit(it); editingLimit = false },
            onDismiss = { editingLimit = false },
        )
        if (editingTriggerLimit) TriggerRunLimitDialog(
            current = triggerRunMinutes,
            onPick = { onTriggerRunMinutes(it); editingTriggerLimit = false },
            onDismiss = { editingTriggerLimit = false },
        )
        if (editingTokenBudget) TokenBudgetDialog(
            title = stringResource(R.string.settings_task_token_budget),
            description = stringResource(R.string.settings_task_token_budget_sub),
            current = tokenBudget,
            custom = customTokenBudget,
            onCustom = { customTokenBudget = it.filter(Char::isDigit).take(9) },
            onPick = { onTokenBudget(it); editingTokenBudget = false },
            onDismiss = { editingTokenBudget = false },
        )
        // Allow Aira to change its own settings: off by default, only when on do tasks get settings_list and settings_set
        GroupCard {
            ListRow(
                AiraIcons.Spark, stringResource(R.string.settings_self_config),
                note = stringResource(R.string.settings_self_config_sub),
                first = true,
                onClick = { onSelfConfig(!selfConfig) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.SELF_CONFIG),
            ) {
                AiraSwitch(selfConfig, onSelfConfig, Modifier.testTag("work-self-config"))
            }
        }
        // Allow Aira to operate its own UI: off by default; only when on do tasks get aira_open_screen/open_file/notify/copy
        GroupCard {
            ListRow(
                AiraIcons.Screens, stringResource(R.string.settings_self_operate),
                note = stringResource(R.string.settings_self_operate_sub),
                first = true,
                onClick = { onSelfOperate(!selfOperate) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.SELF_OPERATE),
            ) {
                AiraSwitch(selfOperate, onSelfOperate, Modifier.testTag("work-self-operate"))
            }
        }
        // Allow you to operate the virtual screen directly from the small window in the chat (tap/swipe/back); off by default, when on expanding the small window lets you tap directly
        GroupCard {
            ListRow(
                AiraIcons.Back, stringResource(R.string.settings_pip_operate),
                first = true,
                onClick = { onPipOperate(!pipOperate) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.PIP_OPERATE),
            ) {
                AiraSwitch(pipOperate, onPipOperate, Modifier.testTag("work-pip-operate"))
            }
        }
        // Allow external scripts to create scheduled tasks by broadcast; off by default, when on it is still rate-limited per minute and the source is marked
        GroupCard {
            ListRow(
                AiraIcons.Code, stringResource(R.string.settings_external_schedule),
                note = stringResource(R.string.settings_external_schedule_sub),
                first = true,
                onClick = { onExternalSchedule(!externalSchedule) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.EXTERNAL_SCHEDULE),
            ) {
                AiraSwitch(externalSchedule, onExternalSchedule, Modifier.testTag("work-external-schedule"))
            }
        }
        GroupLabel(stringResource(R.string.settings_pace))
        GroupCard {
            Column(Modifier.fillMaxWidth().focusHighlightTarget(SettingsFocusKey.OPERATING_PACE)) {
                OperatingPace.entries.forEachIndexed { i, p ->
                    RadioRow(paceLabel(p), selected = p == operatingPace, onClick = { onOperatingPace(p) }, note = paceDetail(p), first = i == 0)
                }
            }
            // Per-app override: set fast or slow for a single app, apps not set follow the global level chosen above
            ListRow(
                null, stringResource(R.string.settings_pace_per_app), note = stringResource(R.string.settings_pace_per_app_sub),
                onClick = onOpenAppPace,
            )
        }
        FooterNote(stringResource(R.string.settings_pace_foot))
    }
}

/** Ready-made options for the step limit; other numbers are typed in the input box. */
private val STEP_LIMIT_PRESETS = listOf(30, 60, 120, 240)

/** Longest run time of a scheduled task: unlimited or a few minute options, takes effect once chosen. */
@Composable
private fun TriggerRunLimitDialog(current: Int?, onPick: (Int?) -> Unit, onDismiss: () -> Unit) {
    AiraDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_trigger_run_limit)) },
        text = {
            Column {
                Text(stringResource(R.string.settings_trigger_run_limit_sub), Modifier.padding(bottom = 8.dp))
                RadioRow(stringResource(R.string.settings_step_limit_off), selected = current == null, onClick = { onPick(null) }, first = true)
                FeatureFlags.TRIGGER_RUN_MINUTES.forEach { m ->
                    RadioRow(trPlural(R.plurals.settings_trigger_run_minutes_n, m), selected = current == m, onClick = { onPick(m) })
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun StepLimitDialog(
    current: Int?,
    custom: String,
    onCustom: (String) -> Unit,
    onPick: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    val customValue = custom.toIntOrNull()?.takeIf { it in 1..FeatureFlags.MAX_TASK_STEP_LIMIT }
    AiraDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_step_limit)) },
        text = {
            Column {
                Text(stringResource(R.string.settings_step_limit_sub), Modifier.padding(bottom = 8.dp))
                RadioRow(stringResource(R.string.settings_step_limit_off), selected = current == null, onClick = { onPick(null) }, first = true)
                STEP_LIMIT_PRESETS.forEach { n ->
                    RadioRow(trPlural(R.plurals.chat_steps_n, n), selected = current == n, onClick = { onPick(n) })
                }
                AiraTextField(
                    value = custom, onValueChange = onCustom, singleLine = true,
                    label = { Text(stringResource(R.string.settings_step_limit_custom)) },
                    isError = custom.isNotEmpty() && customValue == null,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                if (custom.isNotEmpty() && customValue == null) {
                    Text(stringResource(R.string.settings_step_limit_invalid), Modifier.padding(top = 4.dp))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { customValue?.let(onPick) }, enabled = customValue != null) {
                Text(stringResource(R.string.settings_step_limit_custom_apply))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun paceLabel(p: OperatingPace): String = stringResource(
    when (p) {
        OperatingPace.FAST -> R.string.settings_pace_fast
        OperatingPace.STANDARD -> R.string.settings_pace_standard
        OperatingPace.HUMAN -> R.string.settings_pace_human
    },
)

@Composable
private fun paceDetail(p: OperatingPace): String = stringResource(
    when (p) {
        OperatingPace.FAST -> R.string.settings_pace_fast_detail
        OperatingPace.STANDARD -> R.string.settings_pace_standard_detail
        OperatingPace.HUMAN -> R.string.settings_pace_human_detail
    },
)

/** Number of tasks running at the same time: greyed out with the reason when the device does not support it, the limit is fixed at 1. */
@Composable
private fun ParallelRow(p: ParallelSetting, onMax: (Int) -> Unit, modifier: Modifier = Modifier) {
    val supported = p.limit.reason == null
    ListRow(
        AiraIcons.Phone, stringResource(R.string.settings_parallel),
        note = p.limit.reason ?: stringResource(R.string.settings_parallel_sub),
        titleColor = if (supported) AiraTheme.colors.ink else AiraTheme.colors.ink3,
        modifier = modifier,
    ) {
        if (!supported) {
            RowValue(trPlural(R.plurals.settings_count_tasks, 1))
            return@ListRow
        }
        Text(
            "−", Modifier.clickable(enabled = p.max > 1) { onMax(p.max - 1) }.padding(horizontal = 10.dp, vertical = 4.dp),
            style = AiraType.Title, color = if (p.max > 1) AiraTheme.colors.accent else AiraTheme.colors.ink3,
        )
        RowValue(trPlural(R.plurals.settings_count_tasks, p.max))
        Text(
            "+", Modifier.clickable(enabled = p.max < 3) { onMax(p.max + 1) }.padding(horizontal = 10.dp, vertical = 4.dp),
            style = AiraType.Title, color = if (p.max < 3) AiraTheme.colors.accent else AiraTheme.colors.ink3,
        )
    }
}

// ---------- ---------- Floating capsule ----------

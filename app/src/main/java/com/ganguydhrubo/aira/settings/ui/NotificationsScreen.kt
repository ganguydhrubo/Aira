package com.ganguydhrubo.aira.settings.ui

import android.app.TimePickerDialog
import android.text.format.DateFormat
import com.ganguydhrubo.aira.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.ui.components.AiraSwitch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.ganguydhrubo.aira.settings.ChannelRow
import com.ganguydhrubo.aira.settings.ScheduledQuietHours
import com.ganguydhrubo.aira.settings.SystemStatus
import com.ganguydhrubo.aira.settings.notificationOverview
import com.ganguydhrubo.aira.task.ParallelLimit
import com.ganguydhrubo.aira.ui.components.FooterNote
import com.ganguydhrubo.aira.ui.components.GroupCard
import com.ganguydhrubo.aira.ui.components.GroupLabel
import com.ganguydhrubo.aira.ui.components.ListRow
import com.ganguydhrubo.aira.ui.components.PageScaffold
import com.ganguydhrubo.aira.ui.components.RowChevron
import com.ganguydhrubo.aira.ui.components.RowValue
import com.ganguydhrubo.aira.ui.components.TileTone
import com.ganguydhrubo.aira.ui.components.ValueTone
import com.ganguydhrubo.aira.ui.components.focusHighlightTarget
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import com.ganguydhrubo.aira.memory.ui.Link

/**
 * Settings > Notifications: shows the status of the system notification channels, and sets the quiet hours of scheduled tasks.
 */
@Composable
fun NotificationsScreen(status: SystemStatus, onFix: (Fix) -> Unit, onBack: () -> Unit) {
    val o = status.notificationOverview()
    val context = LocalContext.current
    val flags = remember(context) { FeatureFlags.get(context) }
    var quietHours by remember(flags) { mutableStateOf(flags.scheduledQuietHours()) }
    fun updateQuietHours(hours: ScheduledQuietHours) {
        flags.setScheduledQuietHours(hours)
        quietHours = hours
    }
    PageScaffold(StatusCopy.NOTIFICATIONS, onBack) {
        GroupCard {
            ListRow(
                AiraIcons.Bell, stringResource(R.string.settings_notif_master),
                first = true, tone = if (o.appAllowed) TileTone.Neutral else TileTone.Bad,
                onClick = if (o.appAllowed) null else ({ onFix(Fix.AllowNotifications) }),
            ) {
                if (o.appAllowed) RowValue(stringResource(R.string.settings_allowed), ValueTone.Ok) else RowValue(StatusCopy.HEADS_UP_ACTION, ValueTone.Link)
            }
        }
        GroupLabel(stringResource(R.string.settings_task_notifs))
        GroupCard {
            ChannelRowItem(StatusCopy.ATTENTION_CHANNEL, StatusCopy.NOTIF_ATTENTION_WHEN, o.attention, Fix.OpenAttentionChannel, onFix, first = true)
            ChannelRowItem(StatusCopy.RESULT_CHANNEL, StatusCopy.NOTIF_RESULT_WHEN, o.result, Fix.OpenResultChannel, onFix)
            ChannelRowItem(StatusCopy.PROGRESS_CHANNEL, StatusCopy.NOTIF_PROGRESS_WHEN, o.progress, Fix.OpenProgressChannel, onFix)
            if (status.sdkInt >= 36) {
                ListRow(AiraIcons.Bell, stringResource(R.string.settings_live_task_updates),
                    note = stringResource(R.string.settings_live_task_updates_detail),
                    onClick = { onFix(Fix.OpenLiveTaskSettings) },
                    modifier = Modifier.focusHighlightTarget(SettingsFocusKey.LIVE_TASK_UPDATES)) {
                    RowChevron()
                }
            }
        }
        FooterNote(StatusCopy.NOTIF_FOOTER)
        GroupCard {
            ListRow(
                AiraIcons.Mute, stringResource(R.string.settings_scheduled_quiet),
                first = true,
                onClick = { updateQuietHours(quietHours.copy(enabled = !quietHours.enabled)) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.SCHEDULED_QUIET),
            ) {
                AiraSwitch(quietHours.enabled, { updateQuietHours(quietHours.copy(enabled = it)) },
                    Modifier.testTag("scheduled-quiet-switch"))
            }
            if (quietHours.enabled) {
                QuietHoursTimeRow(R.string.settings_scheduled_quiet_start, quietHours.start) {
                    updateQuietHours(quietHours.copy(start = it))
                }
                QuietHoursTimeRow(R.string.settings_scheduled_quiet_end, quietHours.end) {
                    updateQuietHours(quietHours.copy(end = it))
                }
            }
        }
        if (quietHours.enabled && quietHours.start == quietHours.end) {
            FooterNote(stringResource(R.string.settings_scheduled_quiet_equal))
        }
    }
}

@Composable
private fun QuietHoursTimeRow(label: Int, time: LocalTime, onChange: (LocalTime) -> Unit) {
    val context = LocalContext.current
    val title = stringResource(label)
    val use24HourClock = DateFormat.is24HourFormat(context)
    val locale = context.resources.configuration.locales[0]
    val pattern = DateFormat.getBestDateTimePattern(locale, if (use24HourClock) "Hm" else "hm")
    ListRow(AiraIcons.Clock, title, onClick = {
        TimePickerDialog(context, { _, hour, minute -> onChange(LocalTime.of(hour, minute)) },
            time.hour, time.minute, use24HourClock).apply {
            setTitle(title)
            show()
        }
    }) {
        RowValue(DateTimeFormatter.ofPattern(pattern, locale).format(time))
        RowChevron()
    }
}

@Composable
private fun ChannelRowItem(title: String, whenText: String, row: ChannelRow, fix: Fix, onFix: (Fix) -> Unit, first: Boolean = false) {
    val (text, tone) = StatusCopy.channelLevelValue(row)
    ListRow(
        AiraIcons.Bell, title, whenText, first = first,
        tone = if (row.warn) TileTone.Warn else TileTone.Neutral,
        onClick = { onFix(fix) },
    ) {
        RowValue(text, tone)
        RowChevron()
    }
}

// ---------- ---------- Task run ----------

/** Settings for parallel tasks: the user's upper limit [max] (1-3), and the [limit] the device allows right now. */
data class ParallelSetting(val max: Int, val limit: ParallelLimit)

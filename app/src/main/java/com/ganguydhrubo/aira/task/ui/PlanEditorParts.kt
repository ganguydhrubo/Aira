package com.ganguydhrubo.aira.task.ui

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.icu.util.ULocale
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.trigger.PlanValidation
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.ui.components.ButtonKind
import com.ganguydhrubo.aira.ui.components.ButtonSize
import com.ganguydhrubo.aira.ui.components.AiraButton
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraShapes
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

/** Which time the editor is choosing. */
internal sealed interface TimeTarget {
    data class FirstRun(val date: LocalDate) : TimeTarget
    data class Clock(val index: Int?) : TimeTarget
    data object WindowStart : TimeTarget
    data object WindowEnd : TimeTarget
}

/** A localised way of writing a duration ("15 minutes", "2 hr, 30 min"), handed to ICU to assemble by language. */
internal fun formatDuration(deltaMs: Long, locale: Locale): String {
    val parts = PlanTimeFormat.durationParts(deltaMs)
    val measures = buildList {
        if (parts.days > 0) add(Measure(parts.days, MeasureUnit.DAY))
        if (parts.hours > 0) add(Measure(parts.hours, MeasureUnit.HOUR))
        if (parts.minutes > 0 || isEmpty()) add(Measure(parts.minutes, MeasureUnit.MINUTE))
    }
    return MeasureFormat.getInstance(ULocale.forLocale(locale), MeasureFormat.FormatWidth.SHORT)
        .formatMeasures(*measures.toTypedArray())
}

/** A large tap area like date and time: the whole block is tappable, at least 48dp high. */
@Composable
internal fun PickerTapTile(
    icon: ImageVector,
    label: String,
    value: String,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = AiraTheme.colors
    Row(
        modifier
            .heightIn(min = 48.dp)
            .clip(AiraShapes.Card)
            .background(c.fill)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = c.ink2)
        Spacer(Modifier.width(10.dp))
        Column {
            Text(label, style = AiraType.Caption, color = c.ink3)
            Text(value, style = AiraType.Body, fontWeight = FontWeight.Medium, color = c.ink)
        }
    }
}

/** A row of small buttons: the button itself is 32dp high, with a 48dp touch area left around each. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChipRow(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) { content() }
}

@Composable
internal fun Chip(text: String, selected: Boolean = false, tag: String? = null, onClick: () -> Unit) {
    AiraButton(
        text, onClick,
        modifier = Modifier.minimumInteractiveComponentSize().then(if (tag != null) Modifier.testTag(tag) else Modifier),
        kind = if (selected) ButtonKind.Primary else ButtonKind.Tonal,
        size = ButtonSize.Small,
    )
}

/**
 * Quick times: "In 15 minutes", "In 1 hour", "Tonight at 9", "Tomorrow morning at 9". What time it is now is taken at the moment of the tap,
 * not the time when the editor was opened (if the editor is left open a while and then tapped, it counts forward from the moment of the tap).
 */
@Composable
internal fun QuickTimeChips(zone: ZoneId, use24Hour: Boolean, locale: Locale, onPick: (LocalDateTime) -> Unit) {
    fun now() = Instant.now().atZone(zone).withSecond(0).withNano(0)
    val tonight = LocalTime.of(21, 0)
    val morning = LocalTime.of(9, 0)
    val showTonight = now().toLocalTime().isBefore(tonight)
    ChipRow {
        Chip(tr(R.string.plans_quick_in, formatDuration(15 * 60_000L, locale)), tag = "plan-quick-15m") {
            onPick(now().plusMinutes(15).toLocalDateTime())
        }
        Chip(tr(R.string.plans_quick_in, formatDuration(60 * 60_000L, locale)), tag = "plan-quick-1h") {
            onPick(now().plusHours(1).toLocalDateTime())
        }
        if (showTonight) {
            Chip(tr(R.string.plans_quick_tonight, PlanTimeFormat.formatTime(tonight, use24Hour, locale)), tag = "plan-quick-tonight") {
                val at = now()
                // The editor was open past 21:00 and then tapped: change it to tomorrow night, and do not give a time that has already passed
                val day = if (at.toLocalTime().isBefore(tonight)) at.toLocalDate() else at.toLocalDate().plusDays(1)
                onPick(day.atTime(tonight))
            }
        }
        Chip(tr(R.string.plans_quick_tomorrow_morning, PlanTimeFormat.formatTime(morning, use24Hour, locale)), tag = "plan-quick-tomorrow") {
            onPick(now().toLocalDate().plusDays(1).atTime(morning))
        }
    }
}

/** The times for every day/every week: one block per time, tap a time to change it, tap the cross to delete; each tap area is at least 48dp. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ClockChips(
    entries: List<LocalTime>,
    use24Hour: Boolean,
    locale: Locale,
    onEdit: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onAdd: () -> Unit,
) {
    val c = AiraTheme.colors
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        entries.forEachIndexed { index, time ->
            Row(
                Modifier.height(48.dp).clip(AiraShapes.Card).background(c.fill),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.fillMaxHeight().clickable(role = Role.Button) { onEdit(index) }
                        .padding(start = 14.dp, end = 4.dp).testTag("plan-editor-clock-$index"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(AiraIcons.Clock, null, Modifier.size(14.dp), tint = c.ink3)
                    Spacer(Modifier.width(6.dp))
                    Text(PlanTimeFormat.formatTime(time, use24Hour, locale), style = AiraType.Body, color = c.ink2)
                }
                Box(
                    Modifier.fillMaxHeight().width(48.dp).clickable(role = Role.Button) { onRemove(index) }
                        .testTag("plan-editor-clock-remove-$index"),
                    contentAlignment = Alignment.Center,
                ) { Icon(AiraIcons.Close, tr(R.string.plans_remove_time), Modifier.size(14.dp), tint = c.ink3) }
            }
        }
        Box(Modifier.height(48.dp), contentAlignment = Alignment.Center) {
            AiraButton(
                "+ " + tr(R.string.plans_add_time),
                onAdd,
                modifier = Modifier.testTag("plan-editor-clock-add"),
                kind = ButtonKind.Tonal,
                size = ButtonSize.Small,
            )
        }
    }
}

@Composable
internal fun planValidationText(reason: PlanValidation): String = tr(when (reason) {
    PlanValidation.MissingContent -> R.string.plans_error_content
    PlanValidation.ContentTooLong -> R.string.plans_error_content_long
    PlanValidation.ConditionTooLong -> R.string.plans_error_condition_long
    PlanValidation.ReminderWithCondition -> R.string.plans_error_reminder_condition
    PlanValidation.InvalidFirstTime -> R.string.plans_error_time
    PlanValidation.TimeNotFuture -> R.string.plans_need_future
    PlanValidation.InvalidInterval -> R.string.plans_error_interval
    PlanValidation.InvalidClock -> R.string.plans_error_clock
    PlanValidation.InvalidZone -> R.string.plans_error_zone
    PlanValidation.InvalidWeekdays -> R.string.plans_error_weekdays
    PlanValidation.InvalidCooldown -> R.string.plans_error_cooldown
    PlanValidation.InvalidExecutionWindow -> R.string.plans_error_window
})

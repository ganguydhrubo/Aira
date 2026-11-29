package com.ganguydhrubo.aira.chat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.settings.ModelChoice
import com.ganguydhrubo.aira.ui.components.GlassSurface
import com.ganguydhrubo.aira.ui.components.RadioRow
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraShapes
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType

/** Entry for the main model above the input box; while a task is running it says clearly that the change applies from the next task. */
@Composable
fun MainModelChip(ui: MainModelUi, busy: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (!ui.available) return
    val c = AiraTheme.colors
    Column(modifier.padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        GlassSurface(modifier = Modifier.testTag("main-model-chip").clickable(onClick = onClick)) {
            Row(
                Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(AiraIcons.Spark, stringResource(R.string.chat_model_switch), Modifier.size(13.dp), tint = c.ink2)
                Text(
                    when {
                        ui.fallback -> ui.label?.let { stringResource(R.string.chat_model_chip_fallback, it) }
                        ui.override == null -> ui.label?.let { stringResource(R.string.chat_model_chip_follow_named, it) }
                            ?: stringResource(R.string.chat_model_chip_follow)
                        ui.group -> ui.label?.let { stringResource(R.string.chat_model_chip_group, it) }
                        else -> ui.label?.let { stringResource(R.string.chat_model_chip_model, it) }
                    } ?: stringResource(R.string.chat_model_chip_follow),
                    style = AiraType.Hint,
                    color = c.ink2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(AiraIcons.Chevron, null, Modifier.size(11.dp), tint = c.ink3)
            }
        }
        if (busy) {
            Text(stringResource(R.string.chat_model_next_task), Modifier.padding(top = 3.dp), style = AiraType.Hint, color = c.ink3)
        }
    }
}

/** Main model choice for this conversation; an invalid choice stays in the conversation file, but only items that can currently be resolved are listed here. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainModelSheet(
    ui: MainModelUi,
    onPick: (ModelChoice?) -> Unit,
    onMore: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = AiraTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surface,
        shape = AiraShapes.SheetTop,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 8.dp).testTag("main-model-sheet")) {
            Text(stringResource(R.string.chat_model_sheet_title), Modifier.padding(horizontal = 16.dp), style = AiraType.BodyStrong, color = c.ink)
            Text(stringResource(R.string.chat_model_sheet_note), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = AiraType.Caption, color = c.ink3)
            if (ui.fallback) {
                Text(stringResource(R.string.chat_model_unavailable), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = AiraType.Caption, color = c.warn)
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                item(key = "follow") {
                    RadioRow(
                        title = stringResource(R.string.chat_model_chip_follow),
                        subtitle = ui.globalLabel?.let { stringResource(R.string.chat_model_follow_note, it) }
                            ?: stringResource(R.string.chat_model_follow_none),
                        selected = ui.override == null,
                        first = true,
                        onClick = { onPick(null); onDismiss() },
                    )
                }
                items(ui.options, key = { it.choice.toString() }) { option ->
                    RadioRow(
                        title = option.title,
                        subtitle = listOfNotNull(
                            option.subtitle,
                            if (option.group) stringResource(R.string.chat_model_group_members, option.memberCount) else null,
                        ).joinToString(" · ").ifEmpty { null },
                        selected = option.choice == ui.override,
                        onClick = { onPick(option.choice); onDismiss() },
                    )
                }
                item(key = "more") {
                    RadioRow(title = stringResource(R.string.chat_model_more), selected = false, onClick = { onMore(); onDismiss() })
                }
            }
        }
    }
}

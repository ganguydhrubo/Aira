package com.ganguydhrubo.aira.settings.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.i18n.trPlural
import com.ganguydhrubo.aira.R
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.settings.ThemeAccent
import com.ganguydhrubo.aira.settings.ThemeMode
import com.ganguydhrubo.aira.ui.components.SegmentedControl
import com.ganguydhrubo.aira.settings.SkinBlur
import com.ganguydhrubo.aira.settings.SkinSpec
import com.ganguydhrubo.aira.ui.components.AiraSwitch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import com.ganguydhrubo.aira.ui.components.AiraDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.ui.components.GroupCard
import com.ganguydhrubo.aira.ui.components.ListRow
import com.ganguydhrubo.aira.ui.components.PageScaffold
import com.ganguydhrubo.aira.ui.components.RowChevron
import com.ganguydhrubo.aira.ui.components.RowValue
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import kotlin.math.roundToInt
import com.ganguydhrubo.aira.browser.ui.WebSitesSection
import com.ganguydhrubo.aira.browser.ui.WebSitesState
import com.ganguydhrubo.aira.ui.Route
import com.ganguydhrubo.aira.ui.MainActivity

// ---------- ---------- Phone operation ----------

/** Settings > Website sign-in. */
@Composable
fun WebSitesScreen(state: WebSitesState, onBack: () -> Unit) {
    PageScaffold(stringResource(R.string.settings_web_logins), onBack) { WebSitesSection(state, labeled = false) }
}

// ---------- ---------- Advanced ----------

/** Settings > Files and compute environment: allow scripts to use the network, network proxy, used space (clean workspaces per chat), reset runtime environment. */
@Composable
fun SandboxScreen(onBack: () -> Unit) {
    PageScaffold(stringResource(R.string.settings_sandbox), onBack) { AdvancedSettings() }
}

/** Settings > Remembered operation routes: [count] of them, can all be cleared (after confirming); [count] empty means not read yet. */
@Composable
fun RoutesScreen(count: Int?, onClear: () -> Unit, onBack: () -> Unit) {
    var confirmClear by remember { mutableStateOf(false) }
    PageScaffold(stringResource(R.string.settings_routes), onBack) {
        GroupCard {
            ListRow(
                AiraIcons.Route, stringResource(R.string.routes_saved),
                if (count == null) stringResource(R.string.loading) else trPlural(R.plurals.routes_count, count), first = true,
            ) {
                if (count != null && count > 0) Text(
                    stringResource(R.string.routes_clear_all), Modifier.clickable { confirmClear = true }.padding(4.dp),
                    style = AiraType.Value, color = AiraTheme.colors.bad,
                )
            }
        }
    }
    if (confirmClear) {
        AiraDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.routes_clear_title)) },
            text = { Text(stringResource(R.string.routes_clear_body)) },
            confirmButton = { TextButton({ confirmClear = false; onClear() }) { Text(stringResource(R.string.clear)) } },
            dismissButton = { TextButton({ confirmClear = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** Settings > Recovery and repair: the phone operation permission switches, below them the entry to the compatibility self-check; [scrollState] is passed in by whoever switches pages, so returning from the self-check keeps the original position. */
@Composable
fun RecoveryScreen(onBack: () -> Unit, onOpenSelfCheck: () -> Unit = {}, scrollState: ScrollState = rememberScrollState()) {
    val activity = LocalContext.current.mainActivity()
    PageScaffold(stringResource(R.string.settings_recovery), onBack, scrollState = scrollState) {
        if (activity != null) {
            val flags = remember { FeatureFlags.get(activity) }
            RecentsExclusionSection(flags.excludeFromRecents(), activity.recentsExclusion::set)
        }
        RecoverySwitches()
        GroupCard {
            ListRow(
                AiraIcons.Bug, stringResource(R.string.selfcheck_title), first = true,
                onClick = onOpenSelfCheck,
            ) { RowChevron() }
        }
    }
}

private tailrec fun Context.mainActivity(): MainActivity? = when (this) {
    is MainActivity -> this
    is ContextWrapper -> baseContext.mainActivity()
    else -> null
}

/** How the appearance is currently described (used by the settings page and this row). */
fun appearanceLabel(mode: ThemeMode): String = tr(
    when (mode) {
        ThemeMode.System -> R.string.appearance_system
        ThemeMode.Light -> R.string.appearance_light
        ThemeMode.Dark -> R.string.appearance_dark
    },
)

/**
 * Background image adjustment: overlay strength, image position, blur, whether the accent colour follows the image, switch back to a plain colour.
 * The image is right behind the page, so the effect is seen on the spot while dragging; the setting is only written when the value changed (integer percentages, position in steps of 5%), not on every frame.
 */
@Composable
internal fun SkinControls(skin: SkinSpec, onChange: (SkinSpec) -> Unit, onClear: () -> Unit) {
    val scrimLabel = stringResource(R.string.skin_scrim)
    ListRow(null, scrimLabel) { RowValue("${skin.scrim}%") }
    Slider(
        value = skin.scrim.toFloat(),
        onValueChange = { v -> v.roundToInt().let { if (it != skin.scrim) onChange(skin.copy(scrim = it)) } },
        valueRange = SkinSpec.MIN_SCRIM.toFloat()..SkinSpec.MAX_SCRIM.toFloat(),
        modifier = Modifier.padding(horizontal = 16.dp).semantics { contentDescription = scrimLabel }.testTag("skin-scrim"),
    )
    val positionLabel = stringResource(R.string.skin_position)
    ListRow(null, positionLabel)
    Slider(
        value = skin.focus,
        onValueChange = { v -> ((v * 20).roundToInt() / 20f).let { if (it != skin.focus) onChange(skin.copy(focus = it)) } },
        valueRange = -1f..1f,
        modifier = Modifier.padding(horizontal = 16.dp).semantics { contentDescription = positionLabel }.testTag("skin-position"),
    )
    ListRow(null, stringResource(R.string.skin_blur))
    SegmentedControl(
        listOf(stringResource(R.string.skin_blur_off), stringResource(R.string.skin_blur_light), stringResource(R.string.skin_blur_strong)),
        selected = skin.blur.ordinal,
        onSelect = { onChange(skin.copy(blur = SkinBlur.entries[it])) },
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
    )
    ListRow(
        null, stringResource(R.string.skin_accent_follow), note = stringResource(R.string.skin_accent_follow_sub),
        onClick = { onChange(skin.copy(accentFromImage = !skin.accentFromImage)) },
    ) {
        AiraSwitch(skin.accentFromImage, { onChange(skin.copy(accentFromImage = it)) }, Modifier.testTag("skin-accent-follow"))
    }
    ListRow(null, stringResource(R.string.skin_clear), onClick = onClear)
}

fun accentLabel(accent: ThemeAccent): String = tr(
    when (accent) {
        ThemeAccent.Blue -> R.string.accent_blue
        ThemeAccent.Indigo -> R.string.accent_indigo
        ThemeAccent.Purple -> R.string.accent_purple
        ThemeAccent.Pink -> R.string.accent_pink
        ThemeAccent.Teal -> R.string.accent_teal
        ThemeAccent.Graphite -> R.string.accent_graphite
    },
)

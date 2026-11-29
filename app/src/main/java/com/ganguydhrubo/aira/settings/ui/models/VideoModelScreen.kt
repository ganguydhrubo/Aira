package com.ganguydhrubo.aira.settings.ui.models

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.settings.ProviderStore
import com.ganguydhrubo.aira.settings.VideoChoice
import com.ganguydhrubo.aira.settings.VideoProviders
import com.ganguydhrubo.aira.settings.VideoSelection
import com.ganguydhrubo.aira.settings.VideoSettings
import com.ganguydhrubo.aira.settings.VideoSettingsState
import com.ganguydhrubo.aira.ui.components.FooterNote
import com.ganguydhrubo.aira.ui.components.GroupCard
import com.ganguydhrubo.aira.ui.components.GroupLabel
import com.ganguydhrubo.aira.ui.components.InputRow
import com.ganguydhrubo.aira.ui.components.ListRow
import com.ganguydhrubo.aira.ui.components.AiraSwitch
import com.ganguydhrubo.aira.ui.components.RadioRow
import com.ganguydhrubo.aira.ui.theme.AiraTheme

/**
 * Settings > Models > Video model: pick provider, model, default duration / aspect ratio / resolution, and the maximum per task; video_generate is only offered once on.
 * Only providers that can generate video are listed ([VideoProviders.compatible]); the selectable duration, aspect ratio and resolution come from the capabilities of the entered model.
 * When the stored choice does not match the current provider it explains why, and tasks will not use it either.
 * Like speech transcription and the voice model, it is not in [com.ganguydhrubo.aira.core.model.ModelRole].
 */
@Composable
fun VideoModelScreen(store: ProviderStore, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { VideoSettings.get(context) }
    val state by settings.state.collectAsState()
    val providers by store.providers.collectAsState()
    val c = AiraTheme.colors
    var model by remember { mutableStateOf(state.choice?.model.orEmpty()) }
    var duration by remember { mutableStateOf(state.durationSec.toString()) }
    var maxPerTask by remember { mutableStateOf(state.maxPerTask.toString()) }
    val compatible = VideoProviders.compatible(providers)
    val selection = VideoProviders.resolve(state.choice, providers)
    val target = when (selection) {
        is VideoSelection.Ready -> selection.target
        is VideoSelection.NoModel -> selection.target
        else -> null
    }

    Page(tr(R.string.role_video), onBack) {
        Text(tr(R.string.video_hint), Modifier.padding(top = 4.dp, bottom = 12.dp), fontSize = 14.5.sp, lineHeight = 22.sp, color = c.ink2)
        GroupCard {
            ListRow(
                null, tr(R.string.video_enable), tr(R.string.video_enable_note), first = true,
                trailing = { AiraSwitch(state.enabled, settings::setEnabled) },
            )
        }

        GroupLabel(tr(R.string.video_provider), Modifier.padding(top = 12.dp))
        if (selection is VideoSelection.Stale) FooterNote(tr(R.string.video_choice_stale))
        when {
            providers.isEmpty() -> FooterNote(tr(R.string.video_no_providers))
            compatible.isEmpty() -> FooterNote(tr(R.string.video_no_compatible, VideoProviders.presetLabels().joinToString(" / ")))
            else -> GroupCard {
                compatible.forEachIndexed { i, (p, backend) ->
                    RadioRow(
                        ModelsCopy.providerName(p), selected = target?.provider?.id == p.id, first = i == 0,
                        subtitle = p.baseUrl,
                        onClick = { settings.setChoice(VideoChoice(p.id, model, backend.id)) },
                    )
                }
            }
        }

        val choice = state.choice
        if (target != null && choice != null) {
            val caps = (selection as? VideoSelection.Ready)?.capabilities
            GroupCard {
                InputRow(
                    tr(R.string.video_model_name), model,
                    onChange = { model = it; settings.setChoice(choice.copy(model = it)) },
                    placeholder = target.backend.modelHint, first = true,
                )
                InputRow(
                    tr(R.string.video_duration), duration,
                    onChange = {
                        duration = it
                        it.toIntOrNull()?.let { v -> settings.setDurationSec(v) }
                    },
                    placeholder = caps?.let { tr(R.string.video_duration_range, it.durations.first, it.durations.last) } ?: "5",
                    keyboard = KeyboardType.Number,
                )
                InputRow(
                    tr(R.string.video_max_per_task), maxPerTask,
                    onChange = {
                        maxPerTask = it
                        it.toIntOrNull()?.let { v -> settings.setMaxPerTask(v.coerceIn(1, VideoSettingsState.MAX_PER_TASK_LIMIT)) }
                    },
                    placeholder = "1", keyboard = KeyboardType.Number,
                )
            }

            if (caps != null) {
                // When the stored preference is not supported by this model, show the one the tool will actually use (consistent with the fallback rule of video_generate)
                val aspect = state.aspect.takeIf { it in caps.aspects } ?: caps.aspects.first()
                val resolution = state.resolution.takeIf { it in caps.resolutions } ?: caps.resolutions.first()
                GroupLabel(tr(R.string.video_aspect))
                GroupCard {
                    caps.aspects.forEachIndexed { i, a ->
                        RadioRow(a, aspect == a, { settings.setAspect(a) }, first = i == 0)
                    }
                }
                GroupLabel(tr(R.string.video_resolution))
                GroupCard {
                    caps.resolutions.forEachIndexed { i, r ->
                        RadioRow(r, resolution == r, { settings.setResolution(r) }, first = i == 0)
                    }
                }
            }
        }

        FooterNote(tr(R.string.video_footer), Modifier.padding(top = 10.dp))
    }
}

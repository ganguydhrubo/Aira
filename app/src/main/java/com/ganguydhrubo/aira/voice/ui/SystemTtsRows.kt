package com.ganguydhrubo.aira.voice.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.AppLanguage
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.settings.VoiceSettings
import com.ganguydhrubo.aira.ui.components.ActionSheet
import com.ganguydhrubo.aira.ui.components.ListRow
import com.ganguydhrubo.aira.ui.components.RowChevron
import com.ganguydhrubo.aira.ui.components.RowValue
import com.ganguydhrubo.aira.ui.components.SheetAction
import com.ganguydhrubo.aira.ui.components.SheetTrailing
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.voice.SystemTtsDiscovery
import com.ganguydhrubo.aira.voice.SystemTtsEngineInfo
import com.ganguydhrubo.aira.voice.SystemTtsVoiceInfo
import com.ganguydhrubo.aira.voice.model.TtsSelectionController
import com.ganguydhrubo.aira.voice.model.VoiceModelEnvironment
import java.util.Locale

/**
 * Switching the engine used for system read-aloud: first the engine is written into the catalog, and only after that succeeds is the voice cleared back to default (a voice name is valid only within one engine);
 * when writing fails both the engine and the voice stay as they were. Re-choosing the current engine does not touch the voice.
 */
internal fun chooseSystemTtsEngine(tts: TtsSelectionController, settings: VoiceSettings, engine: String): Boolean {
    val changed = try {
        tts.setSystemEngine(engine)
    } catch (e: Exception) {
        // The catalog cannot be read or written (the check in VoiceCatalogStore.commit) or system read-aloud is not registered: nothing is changed
        return false
    }
    if (changed) settings.setVoice("")
    return changed
}

/** The text of each entry in the engine panel: engines with the same name get the package name added, so they can be told apart. */
internal fun engineLabels(engines: List<SystemTtsEngineInfo>): Map<String, String> {
    val duplicated = engines.groupBy { it.label }.filterValues { it.size > 1 }.keys
    return engines.associate { it.packageName to if (it.label in duplicated) "${it.label} (${it.packageName})" else it.label }
}

/**
 * The "Engine" and "Voice" rows of built-in system read-aloud. Engines list the speech synthesis engines registered on the phone, and voices list the installed voices of the chosen engine,
 * both queried in the background, and when nothing can be found only "Default" is given. The rows and the panel recognise only names given by public interfaces, with no special handling of any vendor's engine.
 * When [onAudition] is given each entry of the voice panel has a preview button; playback belongs to the caller, and when the panel is closed [onVoicesClosed] is called so it stops.
 */
@Composable
internal fun SystemTtsRows(
    voiceModels: VoiceModelEnvironment,
    settings: VoiceSettings,
    onChanged: () -> Unit,
    onAudition: ((SystemTtsVoiceInfo) -> Unit)? = null,
    onVoicesClosed: () -> Unit = {},
) {
    val context = LocalContext.current
    val state by settings.state.collectAsState()
    val catalog by voiceModels.catalog.state.collectAsState()
    val engine = remember(catalog) { voiceModels.tts.systemEngine() }
    val engines by produceState(emptyList<SystemTtsEngineInfo>()) { value = SystemTtsDiscovery.engines(context) }
    val voices by produceState<List<SystemTtsVoiceInfo>?>(null, engine) {
        value = null
        val preferred = AppLanguage.resolved(context).speechTag?.let(Locale::forLanguageTag) ?: Locale.getDefault()
        value = SystemTtsDiscovery.voices(context, engine, preferred)
    }
    var enginesOpen by remember { mutableStateOf(false) }
    var voicesOpen by remember { mutableStateOf(false) }
    val labels = engineLabels(engines)

    ListRow(
        null, tr(R.string.voice_tts_engine), first = true, onClick = { enginesOpen = true },
        modifier = Modifier.testTag("tts-engine"),
    ) {
        RowValue(if (engine.isBlank()) tr(R.string.voice_engine_default) else labels[engine] ?: engine)
        RowChevron()
    }
    if (enginesOpen) {
        val actions = listOf(SheetAction(tr(R.string.voice_engine_default)) {
            if (chooseSystemTtsEngine(voiceModels.tts, settings, "")) onChanged()
        }) + engines.map { info ->
            SheetAction(labels[info.packageName] ?: info.label) {
                if (chooseSystemTtsEngine(voiceModels.tts, settings, info.packageName)) onChanged()
            }
        }
        ActionSheet(tr(R.string.voice_tts_engine), actions) { enginesOpen = false }
    }

    val current = voices?.firstOrNull { it.name == state.voice }
    ListRow(null, tr(R.string.voice_voice), onClick = { voicesOpen = true }, modifier = Modifier.testTag("tts-voice")) {
        RowValue(if (state.voice.isBlank()) tr(R.string.voice_voice_default) else current?.displayName ?: state.voice)
        RowChevron()
    }
    if (voicesOpen) {
        val actions = listOf(SheetAction(tr(R.string.voice_voice_default), searchable = false) {
            settings.setVoice("")
            onChanged()
        }) + voices.orEmpty().map { voice ->
            SheetAction(
                voice.displayName,
                trailing = onAudition?.let { play -> SheetTrailing(AiraIcons.Sound, tr(R.string.voice_audition, voice.displayName)) { play(voice) } },
            ) {
                settings.setVoice(voice.name)
                onChanged()
            }
        }
        ActionSheet(tr(R.string.voice_voice), actions, searchHint = tr(R.string.search)) {
            voicesOpen = false
            onVoicesClosed()
        }
    }
}

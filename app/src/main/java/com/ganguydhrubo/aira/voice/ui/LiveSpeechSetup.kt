package com.ganguydhrubo.aira.voice.ui

import androidx.compose.foundation.clickable
import com.ganguydhrubo.aira.ui.components.PickRow
import com.ganguydhrubo.aira.ui.components.AiraDialog
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.ui.components.FooterNote
import com.ganguydhrubo.aira.ui.components.GroupCard
import com.ganguydhrubo.aira.ui.components.GroupLabel
import com.ganguydhrubo.aira.ui.components.InputRow
import com.ganguydhrubo.aira.ui.components.AiraButton
import com.ganguydhrubo.aira.ui.components.PillTone
import com.ganguydhrubo.aira.ui.components.RadioRow
import com.ganguydhrubo.aira.ui.components.RowChevron
import com.ganguydhrubo.aira.ui.components.SegmentedControl
import com.ganguydhrubo.aira.ui.components.SelectChip
import com.ganguydhrubo.aira.ui.components.StatusPill
import com.ganguydhrubo.aira.ui.theme.AiraShapes
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import com.ganguydhrubo.aira.voice.AsrLanguage
import com.ganguydhrubo.aira.voice.BailianProtocol
import com.ganguydhrubo.aira.voice.BailianRegion
import com.ganguydhrubo.aira.voice.FunAsrProtocol
import com.ganguydhrubo.aira.voice.SpeechChoice
import com.ganguydhrubo.aira.settings.ui.models.ModelIdStyle
import com.ganguydhrubo.aira.settings.ui.models.Page
import com.ganguydhrubo.aira.settings.ui.models.listed

/** The state of the connection test on the settings page: while [testing] the button spins and cannot be tapped, and [error] is the reason it did not work. */
data class LiveProbeUi(val testing: Boolean = false, val error: String? = null)

/**
 * One row in "Voice services that transcribe as you speak": tapping it when not set up goes to the settings page; once set up, tapping the circle uses it, and "Settings" on the right goes in to change it.
 * Doubao, self-hosted Fun-ASR and Bailian all look like this.
 */
@Composable
internal fun LiveServiceRow(
    title: String, subtitle: String, selected: Boolean, configured: Boolean, first: Boolean, tag: String,
    onPick: () -> Unit, onOpen: () -> Unit,
) {
    val c = AiraTheme.colors
    RadioRow(
        title, selected = selected, first = first,
        onClick = { if (configured) onPick() else onOpen() },
        subtitle = subtitle,
        trailing = {
            if (configured) {
                Row(
                    Modifier.clip(AiraShapes.Pill).clickable(onClick = onOpen).padding(start = 8.dp, top = 6.dp, bottom = 6.dp).testTag(tag),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(tr(R.string.speech_doubao_edit), style = AiraType.Value, color = c.ink2)
                    RowChevron()
                }
            } else {
                StatusPill(tr(R.string.settings_not_set), PillTone.Neutral)
                RowChevron()
            }
        },
    )
}

/** The three tabs on the "Qwen real-time speech recognition" settings page: self-hosted service, Bailian Beijing, Bailian Singapore. */
enum class FunAsrTab { Local, Beijing, Singapore;
    val region: BailianRegion? get() = when (this) { Local -> null; Beijing -> BailianRegion.Beijing; Singapore -> BailianRegion.Singapore }

    companion object {
        /** When opened it first stays on the one in use (or last used). */
        fun of(choice: SpeechChoice?): FunAsrTab = when (choice) {
            is SpeechChoice.Bailian -> if (choice.region == BailianRegion.Singapore) Singapore else Beijing
            else -> Local
        }
    }
}

/** The wording on tab labels and rows: "Self-hosted", "Bailian - Beijing", "Bailian - Singapore". */
internal fun funAsrTabName(tab: FunAsrTab): String = when (tab) {
    FunAsrTab.Local -> tr(R.string.speech_funasr_tab_local)
    FunAsrTab.Beijing -> tr(R.string.speech_bailian_tab, tr(R.string.speech_bailian_beijing))
    FunAsrTab.Singapore -> tr(R.string.speech_bailian_tab, tr(R.string.speech_bailian_singapore))
}

/** The stored content of each tab on the settings page: the self-hosted service's address, whether each region has a key stored, and the last model and business space ID. */
data class FunAsrSaved(
    val url: String? = null,
    val keys: Set<BailianRegion> = emptySet(),
    val models: Map<BailianRegion, String> = emptyMap(),
    val workspaces: Map<BailianRegion, String> = emptyMap(),
    val localLanguage: AsrLanguage = AsrLanguage.Auto,
    val languages: Map<BailianRegion, AsrLanguage> = emptyMap(),
)

/** What the Bailian tab's "Connect and use" hands in: an empty key means the stored one is kept; [workspace] is normalised, and an empty string uses the general endpoint. */
data class BailianInput(val key: String, val model: String, val region: BailianRegion, val workspace: String, val language: AsrLanguage = AsrLanguage.Auto)

/** The wording of the recognition language. */
internal fun asrLanguageName(language: AsrLanguage): String = tr(
    when (language) {
        AsrLanguage.Auto -> R.string.speech_asr_language_auto
        AsrLanguage.English -> R.string.speech_asr_language_en
        AsrLanguage.Japanese -> R.string.speech_asr_language_ja
        AsrLanguage.Korean -> R.string.speech_asr_language_ko
    },
)

/** The "Recognition language" group: a row of selectable capsules, automatic by default. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun LanguagePicker(selected: AsrLanguage, onSelect: (AsrLanguage) -> Unit) {
    GroupLabel(tr(R.string.speech_asr_language))
    androidx.compose.foundation.layout.FlowRow(
        Modifier.fillMaxWidth().testTag("speech-asr-language"),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
    ) {
        AsrLanguage.entries.forEach { l -> SelectChip(asrLanguageName(l), l == selected, { onSelect(l) }) }
    }
}

/**
 * The "Recognition language" row: tap to open a single choice, done the same way as the other "only a few options" items in settings. Placed below the input row in the card,
 * with the currently chosen value aligned with the text in the input box above (see [PickRow]).
 */
@Composable
internal fun AsrLanguageRow(selected: AsrLanguage, onSelect: (AsrLanguage) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val title = tr(R.string.speech_asr_language)
    PickRow(title, asrLanguageName(selected), onClick = { picking = true }, modifier = Modifier.testTag("asr-language-row"))
    if (picking) AiraDialog(
        onDismissRequest = { picking = false },
        title = { Text(title) },
        text = {
            Column {
                AsrLanguage.entries.forEachIndexed { i, l ->
                    RadioRow(asrLanguageName(l), selected = l == selected, onClick = { onSelect(l); picking = false }, first = i == 0)
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { picking = false }) { Text(tr(R.string.cancel)) } },
    )
}

/**
 * The settings page of "Qwen real-time speech recognition": three tabs side by side at the top - self-hosted, Bailian Beijing, Bailian Singapore, each managing its own settings.
 * Self-hosted: fill in the service address (when only "host:port" is written ws is assumed and the default port is filled in). Bailian: the API key (one per region, a stored one is not filled back, leave empty to keep it) and the model.
 * "Connect and use" first connects once and goes through the opening (sending no audio), and only if that works is it stored and used.
 */
@Composable
fun FunAsrSetupPage(
    start: FunAsrTab, saved: FunAsrSaved, probe: LiveProbeUi,
    onTab: () -> Unit,
    onSaveLocal: (url: String, language: AsrLanguage) -> Unit,
    onSaveBailian: (BailianInput) -> Unit,
    onClearBailian: (BailianRegion) -> Unit,
    onBack: () -> Unit,
) {
    var tab by remember { mutableStateOf(start) }
    Page(tr(R.string.speech_funasr_service), onBack) {
        SegmentedControl(
            FunAsrTab.entries.map(::funAsrTabName), tab.ordinal,
            onSelect = { tab = FunAsrTab.entries[it]; onTab() },
            Modifier.padding(top = 4.dp, bottom = 8.dp).testTag("speech-funasr-tabs"),
        )
        when (val region = tab.region) {
            null -> LocalFunAsr(saved.url, saved.localLanguage, probe, onSaveLocal)
            // When the region changes the whole block is rebuilt, so the input box does not carry one region's text to another
            else -> androidx.compose.runtime.key(region) {
                BailianFunAsr(
                    region, region in saved.keys, saved.models[region] ?: BailianProtocol.DEFAULT_MODEL, saved.workspaces[region].orEmpty(),
                    saved.languages[region] ?: AsrLanguage.Auto,
                    probe, onSaveBailian, onClearBailian,
                )
            }
        }
    }
}

@Composable
private fun LocalFunAsr(savedUrl: String?, savedLanguage: AsrLanguage, probe: LiveProbeUi, onSave: (String, AsrLanguage) -> Unit) {
    val c = AiraTheme.colors
    var address by remember { mutableStateOf(savedUrl.orEmpty()) }
    var language by remember { mutableStateOf(savedLanguage) }
    val url = FunAsrProtocol.normalize(address)
    Text(tr(R.string.speech_funasr_setup_hint), Modifier.padding(top = 4.dp, bottom = 4.dp), style = AiraType.Body, color = c.ink2)
    // How to deploy each of the two models is written in the repository documentation; when there is no app that can open web pages openUri throws, and then nothing is done
    val context = androidx.compose.ui.platform.LocalContext.current
    Text(
        tr(R.string.speech_funasr_deploy_guide),
        Modifier.clip(AiraShapes.Pill).clickable { runCatching { com.ganguydhrubo.aira.ui.openInBrowser(context, FunAsrProtocol.DEPLOY_GUIDE) } }
            .padding(vertical = 6.dp).testTag("speech-funasr-guide"),
        style = AiraType.Body, color = c.accent,
    )
    GroupLabel(tr(R.string.speech_funasr_server))
    GroupCard {
        InputRow(
            tr(R.string.speech_funasr_address), address, { address = it }, tr(R.string.speech_funasr_enter_address),
            first = true, keyboard = KeyboardType.Uri, labelWidth = 84.dp, modifier = Modifier.testTag("speech-funasr-address"),
        )
    }
    if (address.isNotBlank() && url == null) FooterNote(tr(R.string.speech_funasr_invalid), Modifier.padding(top = 8.dp), color = c.bad)
    else if (url != null && url != address.trim()) FooterNote(url, Modifier.padding(top = 8.dp))
    LanguagePicker(language) { language = it }
    FooterNote(tr(R.string.speech_funasr_privacy), Modifier.padding(top = 8.dp))
    AiraButton(
        tr(if (probe.testing) R.string.speech_live_testing else R.string.speech_live_save),
        onClick = { url?.let { onSave(it, language) } },
        Modifier.fillMaxWidth().padding(top = 8.dp).testTag("speech-funasr-save"),
        enabled = url != null && !probe.testing,
    )
    probe.error?.let { FooterNote(it, Modifier.padding(top = 8.dp).testTag("speech-live-failed"), color = c.bad) }
}

@Composable
private fun BailianFunAsr(
    region: BailianRegion, configured: Boolean, savedModel: String, savedWorkspace: String, savedLanguage: AsrLanguage, probe: LiveProbeUi,
    onSave: (BailianInput) -> Unit, onClear: (BailianRegion) -> Unit,
) {
    val c = AiraTheme.colors
    var key by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(savedModel) }
    var workspaceText by remember { mutableStateOf(savedWorkspace) }
    var language by remember { mutableStateOf(savedLanguage) }
    val workspace = BailianProtocol.workspace(workspaceText)
    val modelOk = BailianProtocol.validModel(model)
    Text(tr(R.string.speech_bailian_setup_hint), Modifier.padding(top = 4.dp, bottom = 4.dp), style = AiraType.Body, color = c.ink2)
    GroupLabel(tr(R.string.speech_doubao_credentials))
    GroupCard {
        InputRow(
            "API Key", key, { key = it },
            tr(if (configured) R.string.speech_bailian_keep_key else R.string.speech_bailian_enter_key),
            first = true, secret = true, labelWidth = 116.dp, modifier = Modifier.testTag("speech-bailian-key"),
        )
        InputRow(
            tr(R.string.speech_bailian_workspace), workspaceText, { workspaceText = it }, tr(R.string.speech_bailian_workspace_hint),
            labelWidth = 116.dp, modifier = Modifier.testTag("speech-bailian-workspace"),
        )
    }
    when {
        workspace == null -> FooterNote(tr(R.string.speech_bailian_workspace_invalid), Modifier.padding(top = 8.dp), color = c.bad)
        else -> FooterNote(
            if (workspace.isEmpty()) tr(R.string.speech_bailian_workspace_note) else region.endpoint(workspace).removeSuffix("/api-ws/v1/inference"),
            Modifier.padding(top = 8.dp),
        )
    }
    GroupLabel(tr(R.string.speech_bailian_model_label))
    GroupCard {
        val listed = BailianProtocol.MODELS
        listed.forEachIndexed { i, id ->
            RadioRow(id, selected = model == id, first = i == 0, onClick = { model = id }, titleStyle = ModelIdStyle)
        }
        InputRow(
            tr(R.string.speech_bailian_other_model), if (model in listed) "" else model,
            { model = it.trim().ifEmpty { BailianProtocol.DEFAULT_MODEL } }, BailianProtocol.DEFAULT_MODEL, labelWidth = 116.dp,
        )
    }
    LanguagePicker(language) { language = it }
    FooterNote(tr(R.string.speech_bailian_privacy), Modifier.padding(top = 8.dp))
    AiraButton(
        tr(if (probe.testing) R.string.speech_live_testing else R.string.speech_live_save),
        onClick = { workspace?.let { onSave(BailianInput(key.trim(), model.trim(), region, it, language)) }; key = "" },
        Modifier.fillMaxWidth().padding(top = 8.dp).testTag("speech-bailian-save"),
        enabled = !probe.testing && modelOk && workspace != null && (key.isNotBlank() || configured),
    )
    probe.error?.let { FooterNote(it, Modifier.padding(top = 8.dp).testTag("speech-live-failed"), color = c.bad) }
    if (configured) {
        Box(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
            Text(
                tr(R.string.speech_bailian_remove),
                Modifier.clip(AiraShapes.Pill).clickable(onClick = { onClear(region) }).padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag("speech-bailian-remove"),
                style = AiraType.Body, color = c.bad,
            )
        }
    }
}

package com.ganguydhrubo.aira.settings.ui.models

import com.ganguydhrubo.aira.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.core.model.ModelRole
import com.ganguydhrubo.aira.settings.ModelContextSettings
import com.ganguydhrubo.aira.settings.RoleChoice
import com.ganguydhrubo.aira.settings.VoiceChoice
import com.ganguydhrubo.aira.ui.components.FooterNote
import com.ganguydhrubo.aira.ui.components.GroupCard
import com.ganguydhrubo.aira.ui.components.Hairline
import com.ganguydhrubo.aira.ui.components.ListRow
import com.ganguydhrubo.aira.ui.components.RowChevron
import com.ganguydhrubo.aira.ui.components.RowValue
import com.ganguydhrubo.aira.ui.components.TileTone
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType

/** Providers: one row each (saying which roles it works for), plus "Add provider"; when there is no provider or Add was tapped, the form is spread out here. */
@Composable
internal fun ProvidersSection(ui: ModelSetupUi, actions: ModelSetupActions) {
    val c = AiraTheme.colors
    if (ui.providers.isNotEmpty()) {
        GroupCard {
            ui.providers.forEachIndexed { i, p ->
                val line = if (ui.signedOut(p)) ModelsCopy.CHATGPT_SIGNED_OUT else ModelsCopy.providerLine(p, ui.listing[p.id], ui.rolesOf(p))
                // A model in use that did not pass the trial, or one saved without testing and already in use: this row reminds "Test did not pass"
                val warning = ModelsCopy.UNVERIFIED.takeIf {
                    ui.unverified(p).isNotEmpty() || (ui.untested(p) && ui.rolesOf(p).isNotEmpty())
                }
                ProviderRow(p, line, first = i == 0, warning = warning) { actions.openProvider(p.id) }
            }
            if (!ui.showForm) {
                ListRow(
                    AiraIcons.Plus, ModelsCopy.ADD_PROVIDER, titleColor = c.accent, tone = TileTone.Accent,
                    onClick = actions.openForm,
                )
            }
        }
    }
    ProbeNote(ui, actions)
    if (ui.providers.isEmpty()) AddProviderForm(ui, actions)
    FooterNote(ModelsCopy.KEY_NOTE)
}

/** Note when a provider is saved; if the recommended model did not pass the trial and there is no main model yet, give "Pick main model" (it does a trial call when picking). */
@Composable
internal fun ProbeNote(ui: ModelSetupUi, actions: ModelSetupActions) {
    val c = AiraTheme.colors
    // First setup: once a provider is saved the open form collapses and the recommended model is still being tried, so say a word here
    if (ui.form.test == ListState.Running && !ui.formOpen && ui.providers.isNotEmpty()) {
        FooterNote(ModelSetupCopy.TESTING, Modifier.testTag("setup-probe-running"))
    }
    ui.probeNote?.let { FooterNote(it, Modifier.testTag("setup-probe-note"), color = c.warn) }
    // None of the models of the provider just saved passed the trial: go straight to picking a main model (it does a trial call when picking)
    if (ui.pickToProbe != null && !ui.roles.hasMain) {
        Text(
            ModelSetupCopy.PICK_MAIN,
            Modifier.padding(start = 16.dp, bottom = 12.dp).clickable { actions.pickRole(ModelRole.Main) }.testTag("setup-pick-main").padding(vertical = 4.dp),
            style = AiraType.Label, color = c.accent,
        )
    }
}

/** One group of role cards shared by chat and voice models. */
@Composable
internal fun RolesSection(ui: ModelSetupUi, onPick: (ModelRole) -> Unit, onReasoning: (ModelRole, String?) -> Unit,
    onContext: ((String, ModelContextSettings) -> Boolean)? = null,
    onVoice: (() -> Unit)? = null, voiceChoice: VoiceChoice? = null,
) {
    GroupCard {
        ModelRole.entries.forEachIndexed { i, role ->
            RoleCard(ModelsCopy.roleIcon(role), ModelsCopy.roleLabel(role), ModelsCopy.roleLine(ui, role), first = i == 0, tag = "role-${role.name.lowercase()}") {
                onPick(role)
            }
            if (ui.roles[role] == RoleChoice.SameAsMain) {
                ReasoningControl(ui, role) { onReasoning(role, it) }
            } else {
                val reasoning = hasReasoningAction(ui, role)
                val context = onContext != null && hasModelContextControl(ui, role)
                if (reasoning || context) {
                    Column(Modifier.padding(start = 70.dp, end = 16.dp)) {
                        Hairline(start = 0.dp)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            if (reasoning) ReasoningControl(ui, role, Modifier.weight(1f)) { onReasoning(role, it) }
                            if (reasoning && context) Box(Modifier.width(0.5.dp).height(14.dp).background(AiraTheme.colors.hair))
                            if (onContext != null && context) ModelContextControl(ui, role, onContext, Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        if (onVoice != null) {
            RoleCard(
                ModelsCopy.VOICE_ICON, stringResource(R.string.role_voice), ModelsCopy.voiceLine(ui.providers, voiceChoice),
                tag = "role-voice", onClick = onVoice,
            )
        }
    }
}

/** Speech to text, set independently. */
@Composable
internal fun SpeechSection(ui: ModelSetupUi, onSpeech: (() -> Unit)?) {
    if (onSpeech == null) return
    GroupCard {
        ListRow(ModelsCopy.SPEECH_ICON, stringResource(R.string.role_speech), first = true, onClick = onSpeech) {
            RowValue(ModelsCopy.speechLine(ui).title)
            RowChevron()
        }
    }
}

/** Image model: the model used to generate/edit images, one row on its own like voice. */
@Composable
internal fun ImageModelSection(ui: ModelSetupUi, onImage: (() -> Unit)?) {
    if (onImage == null) return
    GroupCard {
        ListRow(ModelsCopy.IMAGE_ICON, stringResource(R.string.role_image), first = true, onClick = onImage) {
            RowValue(ModelsCopy.imageLine(ui).title)
            RowChevron()
        }
    }
}

/** Video model: the model used to generate short videos, one row on its own like images. */
@Composable
internal fun VideoModelSection(onVideo: (() -> Unit)?) {
    if (onVideo == null) return
    GroupCard {
        ListRow(ModelsCopy.VIDEO_ICON, stringResource(R.string.role_video), first = true, onClick = onVideo) {
            RowValue(ModelsCopy.videoLine().title)
            RowChevron()
        }
    }
}

/** Entry to the unified voice model catalog: capabilities and protocols are declared there; the voice input, read-aloud and call pages only handle choice and usage preferences. */
@Composable
internal fun VoiceCatalogSection(onOpenVoiceCatalog: (() -> Unit)?) {
    if (onOpenVoiceCatalog == null) return
    GroupCard {
        ListRow(
            ModelsCopy.VOICE_ICON, stringResource(R.string.models_voice_catalog),
            first = true, onClick = onOpenVoiceCatalog,
        ) { RowChevron() }
    }
}

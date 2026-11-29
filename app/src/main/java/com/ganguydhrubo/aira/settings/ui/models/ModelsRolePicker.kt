package com.ganguydhrubo.aira.settings.ui.models

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.core.model.ModelRole
import com.ganguydhrubo.aira.settings.ModelOption
import com.ganguydhrubo.aira.settings.Provider
import com.ganguydhrubo.aira.settings.ProviderPresets
import com.ganguydhrubo.aira.settings.RoleChoice
import com.ganguydhrubo.aira.ui.components.FooterNote
import com.ganguydhrubo.aira.ui.components.GroupCard
import com.ganguydhrubo.aira.ui.components.GroupLabel
import com.ganguydhrubo.aira.ui.components.InputRow
import com.ganguydhrubo.aira.ui.components.ListRow
import com.ganguydhrubo.aira.ui.components.RadioRow
import com.ganguydhrubo.aira.ui.components.SearchField
import com.ganguydhrubo.aira.ui.components.TileTone
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType

class RolePickerActions(
    /** (provider id, model name) */
    val pick: (String, String) -> Unit = { _, _ -> },
    /** A typed model name (provider id, model name): do a trial call first, only chosen if it works. */
    val pickManual: (String, String) -> Unit = { _, _ -> },
    /** Fixed options for vision and light ("Use main model", "Don't use"). */
    val choose: (RoleChoice) -> Unit = {},
    /** Pick a model group. */
    val chooseGroup: (String) -> Unit = {},
    /** Open the model group management page. */
    val manageGroups: () -> Unit = {},
    val addProvider: () -> Unit = {},
)

/** Fixed options at the top of the picker page: vision has "Use main model" and "Don't use", light has "Use main model"; the main model has none. */
internal fun fixedChoices(role: ModelRole): List<RoleChoice> = when (role) {
    ModelRole.Main -> emptyList()
    ModelRole.Vision -> listOf(RoleChoice.SameAsMain, RoleChoice.Off)
    ModelRole.Light -> listOf(RoleChoice.SameAsMain)
}

/**
 * Pick the chat role, showing selectable models grouped by provider. Vision and light also offer fixed options.
 * When picking the main model it does a trial call first (see [ModelSetupViewModel.pick]), progress and reason are shown under that provider.
 */
@Composable
fun RolePickerContent(ui: ModelSetupUi, role: ModelRole, actions: RolePickerActions, onBack: () -> Unit,
    titleOverride: String? = null, hintOverride: String? = null,
    pickedOverride: ((String, String) -> Boolean)? = null,
    exclude: ((String, String) -> Boolean)? = null,
    clearAction: (() -> Unit)? = null, clearSelected: Boolean = false,
) {
    val c = AiraTheme.colors
    val providers = ui.providers
    val groups = providers.map { p -> p to ui.options(p) }
    Page(titleOverride ?: ModelsCopy.roleName(role), onBack) {
        val hint = hintOverride ?: ModelsCopy.roleHint(role)
        if (hint.isNotEmpty()) {
            Text(hint, Modifier.padding(top = 4.dp, bottom = 12.dp), style = AiraType.Body, color = c.ink2)
        }
        if (ui.groups.isNotEmpty()) {
            GroupLabel(ModelsCopy.GROUPS)
            GroupCard {
                ui.groups.forEachIndexed { i, g ->
                    val ok = ui.usable(g, role)
                    RadioRow(
                        g.name, selected = ui.roles[role] == RoleChoice.Group(g.id),
                        onClick = { if (ok) actions.chooseGroup(g.id) }, first = i == 0, enabled = ok,
                        subtitle = if (ok) ModelsCopy.groupCount(g.enabledMembers.size)
                        else if (role == ModelRole.Vision) ModelsCopy.GROUP_VISION_NEEDS_EYES else ModelsCopy.GROUP_MAIN_NEEDS_TOOLS,
                    )
                }
            }
            GroupCard(Modifier.padding(top = 8.dp)) {
                ListRow(AiraIcons.Plus, ModelsCopy.GROUPS, first = true, titleColor = c.accent, tone = TileTone.Accent, onClick = actions.manageGroups)
            }
        }
        val fixed = fixedChoices(role)
        if (fixed.isNotEmpty()) {
            GroupCard {
                fixed.forEachIndexed { i, choice ->
                    RadioRow(
                        ModelsCopy.choiceTitle(choice), selected = ui.roles[role] == choice, onClick = { actions.choose(choice) },
                        subtitle = ModelsCopy.choiceNote(role, choice), first = i == 0,
                    )
                }
            }
        }
        if (clearAction != null) {
            GroupCard {
                RadioRow(ModelsCopy.FALLBACK_CLEAR, selected = clearSelected, onClick = clearAction, first = true)
            }
        }
        ModelPickerRows(
            groups = groups,
            pick = actions.pick,
            isSelected = { providerId, model -> pickedOverride?.invoke(providerId, model) ?: ui.picked(role, providerId, model) },
            forVision = role == ModelRole.Vision,
            exclude = exclude,
            pickManual = actions.pickManual,
            manualState = ui.manualPick,
            listing = ui.listing,
        )
        if (providers.isEmpty()) FooterNote(ModelsCopy.ROLE_EMPTY)
        GroupCard(Modifier.padding(top = 8.dp)) {
            ListRow(AiraIcons.Plus, ModelsCopy.ADD_PROVIDER, first = true, titleColor = c.accent, tone = TileTone.Accent, onClick = actions.addProvider)
        }
        FooterNote(ModelsCopy.PICKER_NOTE)
    }
}

/** Single-choice list grouped by provider. */
@Composable
internal fun ModelPickerRows(
    groups: List<Pair<Provider, List<ModelOption>>>,
    pick: (String, String) -> Unit,
    isSelected: (String, String) -> Boolean,
    forVision: Boolean = false,
    exclude: ((String, String) -> Boolean)? = null,
    pickManual: ((String, String) -> Unit)? = null,
    manualState: Map<String, ListState> = emptyMap(),
    listing: Map<String, ListState> = emptyMap(),
) {
    val c = AiraTheme.colors
    var filter by rememberSaveable { mutableStateOf("") }
    val q = filter.trim()
    if (groups.sumOf { it.second.size } > FILTER_FROM) {
        GroupLabel(ModelsCopy.PICK_FROM, Modifier.padding(top = 8.dp))
        Box(Modifier.padding(bottom = 4.dp)) {
            SearchField(filter, { filter = it }, ModelsCopy.FILTER_HINT, Modifier.testTag("model-filter"))
        }
    }
    var anyShown = false
    groups.forEach { (provider, options) ->
        val shown = options.filter { (q.isEmpty() || it.id.contains(q, ignoreCase = true)) && exclude?.invoke(provider.id, it.id) != true }
        if (shown.isEmpty() && (q.isNotEmpty() || pickManual == null)) return@forEach
        anyShown = true
        GroupLabel(ModelsCopy.providerName(provider))
        val manual = manualState[provider.id]
        GroupCard {
            shown.take(PICK_AT_MOST).forEachIndexed { i, option ->
                RadioRow(
                    option.id, selected = isSelected(provider.id, option.id),
                    onClick = { pick(provider.id, option.id) }, first = i == 0,
                    enabled = manual != ListState.Running, titleStyle = ModelIdStyle,
                    below = { Tags(option, forVision = forVision) },
                )
            }
            if (pickManual != null) {
                ManualModel(provider, manual, first = shown.isEmpty()) { pickManual(provider.id, it) }
            }
        }
        val state = listing[provider.id]
        when {
            manual is ListState.Failed -> FooterNote(manual.message, Modifier.testTag("manual-model-failed"), color = c.bad)
            // Picking the main model does a trial call first; the typed row shows its own progress
            manual == ListState.Running && shown.isNotEmpty() -> FooterNote(ModelSetupCopy.TESTING, Modifier.testTag("pick-probe-running"))
            state == ListState.Running -> FooterNote(ModelsCopy.LISTING)
            state is ListState.Failed -> FooterNote(ModelSetupCopy.failed(state.message), color = c.bad)
            shown.size > PICK_AT_MOST -> FooterNote(ModelsCopy.more(shown.size - PICK_AT_MOST))
        }
    }
    if (q.isNotEmpty() && !anyShown) FooterNote(ModelsCopy.NO_MATCH)
}

/** A model name typed that is not in the list, handled by the caller on submit; [state] is the progress (setting the main model does a trial call first). */
@Composable
internal fun ManualModel(p: Provider, state: ListState?, first: Boolean, onUse: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val running = state == ListState.Running
    val enabled = name.isNotBlank() && !running
    val example = ModelSetupCopy.modelExample(ProviderPresets.forHost(p.baseUrl)?.kind ?: p.kind)
    InputRow(ModelsCopy.MODEL_NAME, name, { name = it }, example, first = first, modifier = Modifier.testTag("manual-model")) {
        Text(
            if (running) ModelSetupCopy.TESTING else ModelsCopy.USE, Modifier.clickable(enabled = enabled) { onUse(name.trim()) }.testTag("manual-model-use"),
            style = AiraType.Label, color = if (enabled) AiraTheme.colors.accent else AiraTheme.colors.ink3,
        )
    }
}

private const val FILTER_FROM = 8
private const val PICK_AT_MOST = 80

/** At most how many models are shown in the provider details; the rest go to the "All models" page. */
internal const val MODEL_PREVIEW = 3

// ---------- ---------- One provider ----------

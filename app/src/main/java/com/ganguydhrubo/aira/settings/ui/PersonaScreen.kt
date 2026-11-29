package com.ganguydhrubo.aira.settings.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import com.ganguydhrubo.aira.ui.components.AiraTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.agent.TokenEstimate
import com.ganguydhrubo.aira.core.prompt.PersonaPrompt
import com.ganguydhrubo.aira.core.prompt.PersonaStyle
import com.ganguydhrubo.aira.settings.Persona
import com.ganguydhrubo.aira.settings.PersonaStore
import com.ganguydhrubo.aira.settings.assistant
import com.ganguydhrubo.aira.settings.changesNothing
import com.ganguydhrubo.aira.ui.components.ButtonSize
import com.ganguydhrubo.aira.ui.components.ActionSheet
import com.ganguydhrubo.aira.ui.components.FooterNote
import com.ganguydhrubo.aira.ui.components.GroupCard
import com.ganguydhrubo.aira.ui.components.GroupLabel
import com.ganguydhrubo.aira.ui.components.InputRow
import com.ganguydhrubo.aira.ui.components.ListRow
import com.ganguydhrubo.aira.ui.components.AiraButton
import com.ganguydhrubo.aira.ui.components.AiraDialog
import com.ganguydhrubo.aira.ui.components.PageScaffold
import com.ganguydhrubo.aira.ui.components.PillTone
import com.ganguydhrubo.aira.ui.components.RadioRow
import com.ganguydhrubo.aira.ui.components.RowChevron
import com.ganguydhrubo.aira.ui.components.RowValue
import com.ganguydhrubo.aira.ui.components.SheetAction
import com.ganguydhrubo.aira.ui.components.StatusPill
import com.ganguydhrubo.aira.ui.components.keepsKeyboard
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import com.ganguydhrubo.aira.settings.ui.models.pick

/**
 * Settings > Persona. Opening it shows the one currently in use: change anything on the page, only tapping "Save" at the bottom writes it, taking effect for all chats from the next message;
 * leaving with unsaved changes asks first. When none is in use the page shows all defaults, and the first save creates one (named "My style") and sets it in use.
 * Several personas are kept in "Manage personas" at the bottom of the page, people who use only one do not need to go in.
 */
@Composable
fun PersonaScreen(store: PersonaStore, onBack: () -> Unit) {
    var managing by rememberSaveable { mutableStateOf(false) }
    if (managing) {
        // The system back key behaves like the top-left back: return to the persona page, do not exit directly
        BackHandler { managing = false }
        ManagePersonas(store, onBack = { managing = false })
    } else {
        PersonaPage(store, onBack, onManage = { managing = true })
    }
}

@Composable
private fun PersonaPage(store: PersonaStore, onBack: () -> Unit, onManage: () -> Unit) {
    val c = AiraTheme.colors
    val personas by store.personas.collectAsState()
    val activeId by store.activeId.collectAsState()
    val active = personas.firstOrNull { it.id == activeId }
    val savedStyle = active?.style ?: PersonaStyle.DEFAULT
    val savedPrompt = active?.prompt.orEmpty()
    val savedNickname = active?.nickname.orEmpty()
    val context = LocalContext.current
    val myStyle = stringResource(R.string.persona_my_style)
    val saveFailed = stringResource(R.string.persona_save_failed)

    // This page edits a draft, only "Save" writes it; if the one in use was replaced or changed elsewhere, the draft is fetched again
    var style by remember(active?.id, active?.revision) { mutableStateOf(savedStyle) }
    var prompt by remember(active?.id, active?.revision) { mutableStateOf(savedPrompt) }
    var nickname by remember(active?.id, active?.revision) { mutableStateOf(savedNickname) }
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    // When there are unsaved changes, leaving (back, going to Manage personas) asks first; here it remembers where to go after the answer
    var leaving by remember { mutableStateOf<(() -> Unit)?>(null) }

    val dirty = style != savedStyle || prompt.trim() != savedPrompt || nickname.trim() != savedNickname
    val tooLong = prompt.length > PersonaPrompt.MAX_PROMPT_CHARS
    val nicknameOk = PersonaPrompt.nicknameAccepted(nickname)
    fun leave(go: () -> Unit) { if (dirty) leaving = go else go() }
    BackHandler(enabled = dirty) { leaving = onBack }

    PageScaffold(stringResource(R.string.persona_title), onBack = { leave(onBack) }) {
        // When more than one is stored, make clear which one this page edits
        if (active != null && personas.size > 1) FooterNote(stringResource(R.string.persona_editing, active.name))

        // Name: Aira's name for itself, empty means Aira; only characters that belong in a name are accepted, others are flagged on the spot, not silently removed
        GroupCard {
            InputRow(
                stringResource(R.string.persona_nickname), nickname, { nickname = it.replace('\n', ' ') },
                placeholder = PersonaPrompt.DEFAULT_NICKNAME, first = true, modifier = Modifier.testTag("persona-nickname"),
            )
        }
        if (nicknameOk) FooterNote(stringResource(R.string.persona_nickname_about))
        else FooterNote(stringResource(R.string.persona_nickname_invalid, PersonaPrompt.MAX_NICKNAME), color = c.bad)

        GroupLabel(stringResource(R.string.persona_style_base))
        GroupCard {
            PersonaStyle.Base.entries.forEachIndexed { i, base ->
                RadioRow(
                    title = stringResource(baseLabel(base)), selected = style.base == base,
                    onClick = { style = style.copy(base = base) },
                    note = stringResource(baseAbout(base)), first = i == 0,
                )
            }
        }

        GroupCard {
            levelOptions(style).forEachIndexed { i, o ->
                ListRow(
                    null, stringResource(o.title), first = i == 0,
                    onClick = { picking = o.tag }, modifier = Modifier.testTag("persona-opt-${o.tag}"),
                ) {
                    RowValue(stringResource(o.choices[o.selected]))
                    RowChevron()
                }
            }
            if (!style.isDefault) {
                ListRow(
                    null, stringResource(R.string.persona_style_reset),
                    onClick = { style = PersonaStyle.DEFAULT }, modifier = Modifier.testTag("persona-style-reset"),
                )
            }
        }

        GroupLabel(stringResource(R.string.persona_prompt))
        // The card itself has the shape of an input box: inside is an input area without an outline (like the input rows in the card), no extra square frame around it
        GroupCard {
            Box(Modifier.fillMaxWidth().heightIn(min = 132.dp).padding(horizontal = 16.dp, vertical = 14.dp)) {
                if (prompt.isEmpty()) Text(stringResource(R.string.persona_prompt_hint), style = AiraType.Body, color = c.ink3)
                BasicTextField(
                    prompt, { prompt = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 104.dp).keepsKeyboard().testTag("persona-prompt"),
                    textStyle = AiraType.Body.copy(color = c.ink, textDirection = TextDirection.Content),
                    cursorBrush = SolidColor(c.accent),
                )
            }
        }
        // The character count and limit hint sit below the card, the same look as footer small text elsewhere
        if (tooLong) FooterNote(stringResource(R.string.persona_prompt_too_long, PersonaPrompt.MAX_PROMPT_CHARS), color = c.bad)
        else FooterNote(stringResource(R.string.persona_counter, prompt.length, TokenEstimate.of(prompt)))
        FooterNote(stringResource(R.string.persona_empty_sub))
        FooterNote(stringResource(R.string.persona_applies_note))

        // Cannot be tapped when nothing changed or the instruction is too long; on a successful save go back to the previous page
        AiraButton(
            stringResource(R.string.save),
            {
                val saved = store.editActive(myStyle) { it.copy(style = style, prompt = prompt.trim(), nickname = nickname.trim()) }
                if (saved.isSuccess) onBack() else Toast.makeText(context, saveFailed, Toast.LENGTH_SHORT).show()
            },
            size = ButtonSize.Medium, enabled = dirty && !tooLong && nicknameOk,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 12.dp).testTag("persona-save"),
        )

        GroupCard {
            ListRow(
                null, stringResource(R.string.persona_manage), first = true,
                onClick = { leave(onManage) }, modifier = Modifier.testTag("persona-manage"),
            ) { RowChevron() }
        }
    }

    levelOptions(style).firstOrNull { it.tag == picking }?.let { open ->
        AiraDialog(
            onDismissRequest = { picking = null },
            title = { Text(stringResource(open.title)) },
            text = {
                Column {
                    open.about?.let { Text(stringResource(it), Modifier.padding(bottom = 8.dp)) }
                    open.choices.forEachIndexed { i, label ->
                        RadioRow(
                            title = stringResource(label), selected = i == open.selected,
                            onClick = { style = open.pick(style, i); picking = null }, first = i == 0,
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { picking = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    leaving?.let { go ->
        AiraDialog(
            onDismissRequest = { leaving = null },
            title = { Text(stringResource(R.string.persona_discard_title)) },
            text = { Text(stringResource(R.string.persona_discard_body)) },
            confirmButton = {
                TextButton({ leaving = null; go() }, Modifier.testTag("persona-discard")) {
                    Text(stringResource(R.string.teach_discard), color = c.bad)
                }
            },
            dismissButton = { TextButton({ leaving = null }) { Text(stringResource(R.string.persona_keep_editing)) } },
        )
    }
}

/** What the naming dialog is doing: creating a new one, or renaming an existing one. */
private sealed interface Naming {
    data object New : Naming
    data class Rename(val persona: Persona) : Naming
}

/**
 * Manage personas: the saved ones, tap a row to open an action sheet (use this one, rename, duplicate, delete), the one in use carries "In use".
 * To change content you must first choose to use it, then adjust it on the persona page; this page only handles "which ones exist, which one is used".
 */
@Composable
private fun ManagePersonas(store: PersonaStore, onBack: () -> Unit) {
    val personas by store.personas.collectAsState()
    val activeId by store.activeId.collectAsState()
    val active = personas.firstOrNull { it.id == activeId }
    val context = LocalContext.current
    val saveFailed = stringResource(R.string.persona_save_failed)
    // The "copy" suffix is written differently in each language: first get the format through a placeholder, put the name in when copying
    val copyName = stringResource(R.string.persona_copy_name, NAME_SLOT)
    var acting by remember { mutableStateOf<Persona?>(null) }
    var deleting by remember { mutableStateOf<Persona?>(null) }
    var naming by remember { mutableStateOf<Naming?>(null) }
    var preview by rememberSaveable { mutableStateOf(false) }
    val full = personas.size >= PersonaStore.MAX_PERSONAS

    fun done(result: Result<*>) {
        if (result.isFailure) Toast.makeText(context, saveFailed, Toast.LENGTH_SHORT).show()
    }

    PageScaffold(stringResource(R.string.persona_manage), onBack) {
        GroupCard {
            if (personas.isEmpty()) {
                ListRow(AiraIcons.Spark, stringResource(R.string.persona_empty), subtitle = stringResource(R.string.persona_empty_sub), first = true)
            }
            personas.forEachIndexed { i, p ->
                ListRow(
                    null, p.name, subtitle = summary(p).takeIf { it.isNotEmpty() }, first = i == 0,
                    onClick = { acting = p }, modifier = Modifier.testTag("persona-row"),
                ) { if (p.id == activeId) StatusPill(stringResource(R.string.persona_in_use), PillTone.Accent) }
            }
            if (!full) {
                ListRow(
                    AiraIcons.Plus, stringResource(R.string.persona_new), first = false,
                    onClick = { naming = Naming.New }, modifier = Modifier.testTag("persona-new"),
                )
            }
        }
        if (full) FooterNote(stringResource(R.string.persona_limit, PersonaStore.MAX_PERSONAS))
        FooterNote(stringResource(R.string.persona_manage_note))

        // Only when the one in use really assembled a prompt is there "Preview full prompt"; tap to expand, tap again to collapse
        val layer = active?.let { PersonaPrompt.layer(it.name, it.prompt, it.style, it.assistant) }
        if (layer != null) {
            GroupCard {
                ListRow(
                    null, stringResource(R.string.persona_preview), first = true,
                    onClick = { preview = !preview }, modifier = Modifier.testTag("persona-preview"),
                ) { RowChevron() }
                if (preview) {
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
                        Text(stringResource(R.string.persona_preview_note), style = AiraType.Hint, color = AiraTheme.colors.ink3)
                        Text(previewText(layer, PersonaPrompt.content(active.prompt, active.style)), Modifier.padding(top = 8.dp), style = AiraType.Caption)
                    }
                }
            }
        }
    }

    acting?.let { p ->
        ActionSheet(
            p.name,
            listOfNotNull(
                if (p.id != activeId) SheetAction(stringResource(R.string.persona_use)) { store.setActive(p.id) } else null,
                SheetAction(stringResource(R.string.drawer_rename)) { naming = Naming.Rename(p) },
                if (!full) SheetAction(stringResource(R.string.persona_copy)) {
                    done(store.duplicate(p.id) { name -> copyName.replace(NAME_SLOT, name) })
                } else null,
                // Delete asks for confirmation first: if the one in use is deleted, Aira returns to its default way of speaking
                SheetAction(stringResource(R.string.confirm_delete), destructive = true) { deleting = p },
            ),
            onDismiss = { acting = null },
        )
    }

    naming?.let { n ->
        NameDialog(
            initial = (n as? Naming.Rename)?.persona?.name.orEmpty(),
            note = if (n is Naming.New) stringResource(R.string.persona_new_note) else null,
            title = stringResource(if (n is Naming.New) R.string.persona_new else R.string.drawer_rename),
            onSave = { name ->
                when (n) {
                    // A newly created one is in use right away, go back to the persona page to adjust it
                    is Naming.New -> store.create(name).also(::done).onSuccess { onBack() }
                    is Naming.Rename -> done(store.rename(n.persona.id, name))
                }
                naming = null
            },
            onDismiss = { naming = null },
        )
    }

    deleting?.let { p ->
        AiraDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.persona_delete_title, p.name)) },
            text = { Text(stringResource(R.string.persona_delete_body)) },
            confirmButton = {
                TextButton({ store.delete(p.id); deleting = null }, Modifier.testTag("persona-delete-confirm")) {
                    Text(stringResource(R.string.confirm_delete), color = AiraTheme.colors.bad)
                }
            },
            dismissButton = { TextButton({ deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** Naming: a single-line input, when empty or too long it explains why and disables save. */
@Composable
private fun NameDialog(initial: String, note: String?, title: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    var touched by remember { mutableStateOf(false) }
    val trimmed = name.trim()
    val problem = when {
        trimmed.isEmpty() -> stringResource(R.string.persona_name_required)
        trimmed.length > PersonaPrompt.MAX_NAME -> stringResource(R.string.persona_name_too_long)
        else -> null
    }
    AiraDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                note?.let { Text(it, style = AiraType.Hint, color = AiraTheme.colors.ink3) }
                AiraTextField(
                    name, { name = it; touched = true }, singleLine = true,
                    label = { Text(stringResource(R.string.persona_name)) },
                    isError = touched && problem != null,
                    supportingText = if (touched && problem != null) ({ Text(problem) }) else null,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("persona-name"),
                )
            }
        },
        confirmButton = {
            TextButton({ onSave(trimmed) }, enabled = problem == null, modifier = Modifier.testTag("persona-name-save")) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Preview of the full prompt: fixed rules in grey, this persona's own content ([own]: the option sentences and the user's instruction) in body colour,
 * so you can see at a glance which parts can be changed. When [own] cannot be found in [layer] (should not happen) the whole text is shown in grey.
 */
@Composable
private fun previewText(layer: String, own: String): AnnotatedString {
    val fixed = SpanStyle(color = AiraTheme.colors.ink3)
    val mine = SpanStyle(color = AiraTheme.colors.ink)
    val at = if (own.isEmpty()) -1 else layer.lastIndexOf(own)
    return buildAnnotatedString {
        if (at < 0) {
            withStyle(fixed) { append(layer) }
        } else {
            withStyle(fixed) { append(reflow(layer.substring(0, at))) }
            withStyle(mine) { append(own) }
            withStyle(fixed) { append(layer.substring(at + own.length)) }
        }
    }
}

/**
 * The fixed rules in the prompt file are wrapped at a fixed column width; shown as is on a phone every line would break mid-sentence. In the preview, line breaks inside a paragraph are joined with spaces,
 * so the text wraps by screen width; blank lines between paragraphs and tags on their own line such as `<persona ...>` are left alone.
 */
private fun reflow(fixed: String): String = fixed.split("\n\n").joinToString("\n\n") { para ->
    if (para.trimStart().startsWith("<")) para else para.replace("\n", " ")
}

/** The small line under a persona in the list: use the short description if there is one (imported ones may have it), otherwise join the items that are not default. */
@Composable
private fun summary(p: Persona): String {
    if (p.description.isNotBlank()) return oneLine(p.description)
    val parts = mutableListOf<String>()
    if (p.assistant != PersonaPrompt.DEFAULT_NICKNAME) parts += stringResource(R.string.persona_nickname) + " " + p.assistant
    if (p.style.base != PersonaStyle.Base.Default) parts += stringResource(baseLabel(p.style.base))
    levelOptions(p.style).filter { it.selected != DEFAULT_LEVEL }.forEach { o ->
        parts += stringResource(o.title) + " " + stringResource(o.choices[o.selected])
    }
    if (p.prompt.isNotBlank()) parts += stringResource(R.string.persona_prompt)
    return oneLine(parts.joinToString(" · "))
}

/** The value at the end of the "Persona" row on the Settings home: default / the name of the one in use when several are stored / the name of the base style / adjusted. */
@Composable
internal fun personaSummaryValue(store: PersonaStore): String {
    val personas by store.personas.collectAsState()
    val activeId by store.activeId.collectAsState()
    val active = personas.firstOrNull { it.id == activeId }
    return when {
        active == null || active.changesNothing -> stringResource(R.string.persona_default)
        personas.size > 1 -> clip(active.name, 6)
        active.style.base != PersonaStyle.Base.Default -> stringResource(baseLabel(active.style.base))
        else -> stringResource(R.string.persona_adjusted)
    }
}

/** How a three-level option looks in the UI: title, (optional) one-line description, names of the three levels, which level is selected now, and the [PersonaStyle] after choosing level i. */
private class StyleOption(
    val tag: String,
    val title: Int,
    val about: Int?,
    val choices: List<Int>,
    val selected: Int,
    val pick: (PersonaStyle, Int) -> PersonaStyle,
)

/** "Default" sits in the middle of the three levels. */
private const val DEFAULT_LEVEL = 1

/** The character that stands in the name's place when taking the "copy" format; the name cannot contain it (control characters cannot be stored). */
private const val NAME_SLOT = "\u0001"

/** Three three-level options: emoji, answer length, progress notes, in one card. */
private fun levelOptions(style: PersonaStyle): List<StyleOption> {
    val levels = PersonaStyle.Level.entries
    val scale = listOf(R.string.persona_level_less, R.string.persona_level_default, R.string.persona_level_more)
    fun level(
        tag: String, title: Int, about: Int?, value: PersonaStyle.Level, labels: List<Int> = scale,
        set: (PersonaStyle, PersonaStyle.Level) -> PersonaStyle,
    ) = StyleOption(tag, title, about, labels, levels.indexOf(value)) { s, i -> set(s, levels[i]) }
    return listOf(
        level("emoji", R.string.persona_opt_emoji, null, style.emoji) { s, v -> s.copy(emoji = v) },
        level(
            "length", R.string.persona_opt_length, R.string.persona_opt_length_about, style.length,
            listOf(R.string.persona_length_less, R.string.persona_level_default, R.string.persona_length_more),
        ) { s, v -> s.copy(length = v) },
        level(
            "progress", R.string.persona_opt_progress, R.string.persona_opt_progress_about, style.progress,
            listOf(R.string.persona_progress_less, R.string.persona_level_default, R.string.persona_progress_more),
        ) { s, v -> s.copy(progress = v) },
    )
}

private fun baseLabel(base: PersonaStyle.Base): Int = when (base) {
    PersonaStyle.Base.Default -> R.string.persona_level_default
    PersonaStyle.Base.Crisp -> R.string.persona_base_crisp
    PersonaStyle.Base.Warm -> R.string.persona_base_warm
    PersonaStyle.Base.Playful -> R.string.persona_base_playful
}

/** The description under each base style, written as the sentence the model actually receives in style.md. */
private fun baseAbout(base: PersonaStyle.Base): Int = when (base) {
    PersonaStyle.Base.Default -> R.string.persona_default_sub
    PersonaStyle.Base.Crisp -> R.string.persona_base_crisp_sub
    PersonaStyle.Base.Warm -> R.string.persona_base_warm_sub
    PersonaStyle.Base.Playful -> R.string.persona_base_playful_sub
}

/** Only one line shows in the list: compress to one line, cut with an ellipsis if too long, so a long instruction does not stretch the whole page. */
private fun oneLine(text: String): String = clip(text.replace(Regex("\\s+"), " ").trim(), 60)

/** Cut to [max] characters by code point, add an ellipsis if cut (do not split an emoji in two). */
private fun clip(text: String, max: Int): String {
    if (text.codePointCount(0, text.length) <= max) return text
    return text.substring(0, text.offsetByCodePoints(0, max)) + "…"
}

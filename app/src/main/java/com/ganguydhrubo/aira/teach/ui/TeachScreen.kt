package com.ganguydhrubo.aira.teach.ui

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import com.ganguydhrubo.aira.ui.components.PlainListTheme
import com.ganguydhrubo.aira.ui.theme.AiraShapes
import com.ganguydhrubo.aira.ui.theme.AiraSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.learn.knowledge.FrontMatter
import com.ganguydhrubo.aira.core.learn.skills.PersonalSkill
import com.ganguydhrubo.aira.core.learn.teach.TeachPhase
import com.ganguydhrubo.aira.core.learn.teach.TeachSession
import com.ganguydhrubo.aira.teach.TeachNotice
import com.ganguydhrubo.aira.teach.TeachRuntime
import com.ganguydhrubo.aira.teach.TeachUi
import com.ganguydhrubo.aira.ui.components.ButtonKind
import com.ganguydhrubo.aira.ui.components.ButtonSize
import com.ganguydhrubo.aira.ui.components.AiraButton
import com.ganguydhrubo.aira.ui.components.AiraCard
import com.ganguydhrubo.aira.ui.components.TopBar
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import com.ganguydhrubo.aira.chat.ui.draft
import com.ganguydhrubo.aira.skills.ui.SkillReadingView
import com.ganguydhrubo.aira.skills.ui.skillPreviewBody

/** What the summary page displays, kept apart from the runtime, to make separate preview and testing easy. */
internal data class TeachSummaryView(
    val display: String,
    val description: String,
    val body: String,
    val folded: List<String>,
    val basic: Boolean,
)

@Composable
fun TeachScreen(runtime: TeachRuntime, onBack: () -> Unit) {
    val ui by runtime.ui.collectAsState()
    val session = ui.session
    PlainListTheme {
    Column(Modifier.fillMaxSize().background(AiraTheme.colors.bg)) {
        TopBar(stringResource(R.string.teach_title), AiraIcons.Back, onBack, stringResource(R.string.back))
        Notice(ui.notice)
        val draft = ui.draft
        when (session?.phase) {
            null, TeachPhase.Idle, TeachPhase.Ready -> Intro(ui.hint.orEmpty(), runtime)
            TeachPhase.Recording, TeachPhase.Paused -> Live(runtime, session.phase, session.steps.size)
            TeachPhase.Interrupted -> Interrupted(runtime)
            TeachPhase.Drafting -> Summarizing(failed = false, notice = ui.notice, onRetry = runtime::retry, onDiscard = runtime::discard)
            TeachPhase.Reviewing -> if (draft != null) {
                TeachSummaryPage(
                    view = summaryView(draft, ui),
                    onAccept = { runtime.accept() },
                    onRedo = { teachAgain(runtime, session.goal) },
                    onDiscard = runtime::discard,
                )
            } else {
                Summarizing(failed = true, notice = ui.notice, onRetry = runtime::retry, onDiscard = runtime::discard)
            }
            // After accepting, entering again with a new goal: the question is about the new goal, and it must not stay on the previous one's "Learned"
            TeachPhase.Saved -> if (showDone(session, ui.hint)) TeachDonePage(
                name = ui.acceptedName ?: metaValue(draft, "display") ?: session.goal,
                description = metaValue(draft, "description").orEmpty(),
                onBackToChat = onBack,
                onTeachAgain = { teachAgain(runtime, session.goal) },
            ) else Intro(ui.hint.orEmpty(), runtime)
        }
    }
    }
}

/** Only when it has been accepted and was not entered with a new goal does it stay on the "Learned" page. */
internal fun showDone(session: TeachSession?, hint: String?): Boolean =
    session?.phase == TeachPhase.Saved && (hint.isNullOrBlank() || hint == session.goal)

@Composable
private fun Intro(hint: String, runtime: TeachRuntime) {
    val context = LocalContext.current
    TeachIntroPage(hint) { goal ->
        val problem = runtime.start(goal)
        if (problem == null) (context as? Activity)?.moveTaskToBack(true)
    }
}

@Composable
private fun Notice(notice: TeachNotice?) {
    val text = when (notice) {
        TeachNotice.Busy -> stringResource(R.string.teach_busy)
        TeachNotice.NoAccessibility -> stringResource(R.string.teach_need_a11y)
        TeachNotice.NeedGoal -> stringResource(R.string.teach_need_goal)
        TeachNotice.SecretGoal -> stringResource(R.string.teach_secret_goal)
        TeachNotice.DraftFailed -> stringResource(R.string.teach_draft_failed)
        TeachNotice.NoSteps -> stringResource(R.string.teach_no_steps)
        TeachNotice.SecretNote -> stringResource(R.string.teach_sensitive_note)
        TeachNotice.NoVisibleStop -> stringResource(R.string.teach_no_visible)
        TeachNotice.WatchLost -> stringResource(R.string.teach_watch_lost)
        null -> return
    }
    Text(text, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = AiraTheme.colors.warn, style = AiraType.Body)
}

@Composable
internal fun TeachIntroPage(initial: String, onStart: (String) -> Unit) {
    val c = AiraTheme.colors
    var goal by remember(initial) { mutableStateOf(initial) }
    var detailed by remember { mutableStateOf(false) }
    var empty by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).testTag("teach-form"),
        ) {
            // The opening: an icon, and one sentence making clear what this is
            Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(AiraIcons.Hand, null, Modifier.size(34.dp), tint = c.ink)
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.teach_intro_title), style = AiraType.Title, color = c.ink)
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.teach_intro_body), style = AiraType.Caption, color = c.ink3, textAlign = TextAlign.Center)
            }
            // Three steps: after reading them you know what will happen once you tap start
            AiraCard {
                TeachStep(1, stringResource(R.string.teach_step1), stringResource(R.string.teach_step1_note), first = true)
                TeachStep(2, stringResource(R.string.teach_step2), stringResource(R.string.teach_step2_note))
                TeachStep(3, stringResource(R.string.teach_step3), stringResource(R.string.teach_step3_note))
            }
            // Make clear what is worth teaching: things Aira cannot figure out by itself
            Text(
                stringResource(R.string.teach_good_for),
                Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), style = AiraType.Caption, color = c.ink3,
            )
            Text(
                stringResource(R.string.teach_goal_label),
                Modifier.padding(start = 16.dp, top = 20.dp, bottom = 6.dp), style = AiraType.Caption, color = c.ink3,
            )
            Box(
                Modifier.fillMaxWidth().background(if (empty) c.badSoft else c.surface, RoundedCornerShape(18.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                if (goal.isEmpty()) Text(stringResource(R.string.teach_goal_hint), style = AiraType.Body, color = c.ink3)
                BasicTextField(
                    goal, { goal = it; empty = false },
                    Modifier.fillMaxWidth().testTag("teach-goal"),
                    textStyle = AiraType.Body.copy(color = c.ink),
                    cursorBrush = SolidColor(c.ink),
                )
            }
            if (empty) {
                Text(stringResource(R.string.teach_need_goal), Modifier.padding(start = 16.dp, top = 6.dp), style = AiraType.Caption, color = c.bad)
            }
            // Privacy: one line of small text, tap to read the full explanation
            Row(
                Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 16.dp).clip(AiraShapes.Tile)
                    .clickable { detailed = !detailed }.padding(horizontal = 4.dp, vertical = 4.dp).testTag("teach-disclosure"),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(AiraIcons.Shield, null, Modifier.size(15.dp).padding(top = 1.dp), tint = c.ink3)
                Text(
                    stringResource(if (detailed) R.string.teach_disclosure else R.string.teach_disclosure_short),
                    style = AiraType.Caption, color = c.ink3,
                )
            }
        }
        InkButton(
            stringResource(R.string.teach_start),
            { if (goal.isBlank()) empty = true else onStart(goal) },
            Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp).testTag("teach-start"),
        )
    }
}

/** One of the three steps: a black-background number on the left, a title and a one-line explanation on the right. */
@Composable
private fun TeachStep(n: Int, title: String, note: String, first: Boolean = false) {
    val c = AiraTheme.colors
    Row(
        Modifier.fillMaxWidth()
            .then(if (first) Modifier else Modifier.drawBehind {
                drawLine(c.hair, Offset(52.dp.toPx(), 0f), Offset(size.width, 0f), strokeWidth = 0.5.dp.toPx())
            })
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(22.dp).background(c.ink, CircleShape), contentAlignment = Alignment.Center) {
            Text("$n", style = AiraType.Caption, color = c.surface)
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = AiraType.Body, color = c.ink)
            Text(note, style = AiraType.Caption, color = c.ink3)
        }
    }
}

/** The main button at the bottom of the page: full width, white text on black, consistent with the black switches and radio buttons in settings. */
@Composable
internal fun InkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = AiraTheme.colors
    Box(
        modifier.fillMaxWidth().height(AiraSize.Button).clip(AiraShapes.Button).background(c.ink)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = AiraType.BodyStrong, color = c.surface) }
}

@Composable
private fun Live(runtime: TeachRuntime, phase: TeachPhase, steps: Int) {
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(if (phase == TeachPhase.Recording) R.string.teach_learning else R.string.teach_paused),
            style = AiraType.Title, color = AiraTheme.colors.ink,
        )
        Text(stringResource(R.string.teach_notification), style = AiraType.Body, color = AiraTheme.colors.ink2)
        Text(steps.toString(), style = AiraType.Hint, color = AiraTheme.colors.ink3)
        val context = LocalContext.current
        if (phase == TeachPhase.Recording) AiraButton(stringResource(R.string.teach_pause), runtime::pause, size = ButtonSize.Medium)
        else AiraButton(stringResource(R.string.teach_resume), {
            if (runtime.resume() == null) (context as? Activity)?.moveTaskToBack(true)
        }, kind = ButtonKind.Primary, size = ButtonSize.Medium)
        AiraButton(stringResource(R.string.teach_end), runtime::end, kind = ButtonKind.Primary, size = ButtonSize.Medium)
        AiraButton(stringResource(R.string.teach_discard), runtime::discard, kind = ButtonKind.Tonal, size = ButtonSize.Medium)
    }
}

@Composable
private fun Interrupted(runtime: TeachRuntime) {
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val context = LocalContext.current
        Text(stringResource(R.string.teach_interrupted), style = AiraType.Body, color = AiraTheme.colors.ink)
        AiraButton(stringResource(R.string.teach_resume), {
            if (runtime.resume() == null) (context as? Activity)?.moveTaskToBack(true)
        }, kind = ButtonKind.Primary, size = ButtonSize.Medium)
        AiraButton(stringResource(R.string.teach_end), runtime::end, size = ButtonSize.Medium)
        AiraButton(stringResource(R.string.teach_discard), runtime::discard, kind = ButtonKind.Tonal, size = ButtonSize.Medium)
    }
}

@Composable
internal fun Summarizing(failed: Boolean, notice: TeachNotice?, onRetry: () -> Unit, onDiscard: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (failed) {
            Text(
                stringResource(if (notice == TeachNotice.NoSteps) R.string.teach_no_steps_again else R.string.teach_draft_failed),
                style = AiraType.Title, color = AiraTheme.colors.ink,
            )
            AiraButton(
                stringResource(R.string.teach_retry), onRetry,
                kind = ButtonKind.Primary, size = ButtonSize.Medium,
                modifier = Modifier.testTag("teach-retry"),
            )
        } else {
            Text(stringResource(R.string.teach_summarizing), style = AiraType.Title, color = AiraTheme.colors.ink)
            Text(stringResource(R.string.teach_summary_head), style = AiraType.Body, color = AiraTheme.colors.ink2)
        }
        AiraButton(
            stringResource(R.string.teach_discard), onDiscard, kind = ButtonKind.Tonal, size = ButtonSize.Medium,
            modifier = Modifier.testTag("teach-discard"),
        )
    }
}

@Composable
internal fun TeachSummaryPage(
    view: TeachSummaryView,
    onAccept: () -> Unit,
    onRedo: () -> Unit,
    onDiscard: () -> Unit,
) {
    var foldedOpen by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(top = 8.dp).testTag("teach-summary"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(stringResource(R.string.teach_summary_ready), style = AiraType.Label, color = AiraTheme.colors.ink3)
            Text(view.display, style = AiraType.Title, color = AiraTheme.colors.ink)
            if (view.description.isNotBlank()) {
                Text(view.description, style = AiraType.Caption, color = AiraTheme.colors.ink2)
            }
            Text(stringResource(R.string.teach_summary_head), style = AiraType.Hint, color = AiraTheme.colors.ink3)
            if (view.folded.isNotEmpty()) {
                AiraCard(Modifier.clickable { foldedOpen = !foldedOpen }.testTag("teach-folded")) {
                    Text(
                        stringResource(R.string.teach_folded_n, view.folded.size),
                        Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        style = AiraType.Label, color = AiraTheme.colors.ink,
                    )
                    if (foldedOpen) {
                        view.folded.forEach {
                            Text(
                                "· $it",
                                Modifier.padding(start = 12.dp, end = 12.dp, bottom = 4.dp),
                                style = AiraType.Hint, color = AiraTheme.colors.ink3,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }
            if (view.basic) {
                Text(stringResource(R.string.teach_basic_note), style = AiraType.Caption, color = AiraTheme.colors.warn)
            }
            SkillReadingView(view.body)
            Spacer(Modifier.height(8.dp))
        }
        Column(
            Modifier.padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            InkButton(stringResource(R.string.teach_accept), onAccept, Modifier.testTag("teach-accept"))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    stringResource(R.string.teach_redo),
                    Modifier.clickable(onClick = onRedo).padding(8.dp).testTag("teach-redo"),
                    style = AiraType.Label, color = AiraTheme.colors.ink3,
                )
                Text(
                    stringResource(R.string.teach_discard),
                    Modifier.clickable {
                        if (confirmDiscard) onDiscard() else confirmDiscard = true
                    }.padding(8.dp).testTag("teach-discard"),
                    style = AiraType.Label,
                    color = if (confirmDiscard) AiraTheme.colors.warn else AiraTheme.colors.ink3,
                )
            }
        }
    }
}

@Composable
internal fun TeachDonePage(
    name: String,
    description: String,
    onBackToChat: () -> Unit,
    onTeachAgain: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().padding(20.dp).testTag("teach-done"),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(AiraIcons.Check, null, Modifier.size(36.dp), tint = AiraTheme.colors.ok)
        Text(stringResource(R.string.teach_accepted_title), style = AiraType.Label, color = AiraTheme.colors.ink3)
        Text(
            stringResource(R.string.teach_accepted_body, name),
            style = AiraType.Title, color = AiraTheme.colors.ink, textAlign = TextAlign.Center,
        )
        if (description.isNotBlank()) {
            Text(description, style = AiraType.Body, color = AiraTheme.colors.ink2, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(8.dp))
        InkButton(stringResource(R.string.teach_back_chat), onBackToChat, Modifier.testTag("teach-back-chat"))
        AiraButton(
            stringResource(R.string.teach_teach_again), onTeachAgain,
            kind = ButtonKind.Tonal, modifier = Modifier.fillMaxWidth().testTag("teach-again"),
        )
    }
}

private fun teachAgain(runtime: TeachRuntime, goal: String) {
    runtime.discard()
    runtime.prefill(goal)
}

private fun summaryView(draft: PersonalSkill, ui: TeachUi) = TeachSummaryView(
    display = metaValue(draft, "display") ?: draft.name,
    description = metaValue(draft, "description").orEmpty(),
    body = skillPreviewBody(draft.markdown),
    folded = ui.folded,
    basic = ui.basic,
)

private fun metaValue(draft: PersonalSkill?, field: String): String? =
    draft?.let { (FrontMatter.parse(it.markdown).first[field] as? String)?.takeIf { v -> v.isNotBlank() } }

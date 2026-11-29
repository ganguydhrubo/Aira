package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.core.agent.GoalChecklist
import com.ganguydhrubo.aira.core.agent.QuoteMessage
import com.ganguydhrubo.aira.core.agent.AttachedPage
import com.ganguydhrubo.aira.ui.components.DirectionalIcon
import android.widget.Toast
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.cap.web.KeptPage
import com.ganguydhrubo.aira.takeover.Takeover
import com.ganguydhrubo.aira.task.SteerNote
import com.ganguydhrubo.aira.task.SteerState
import com.ganguydhrubo.aira.task.unconsumed
import com.ganguydhrubo.aira.ui.components.floatShadow
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraShapes
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.ganguydhrubo.aira.browser.ui.SentPage
import com.ganguydhrubo.aira.settings.ui.StatusCopy
import com.ganguydhrubo.aira.ui.MarkdownModel
import com.ganguydhrubo.aira.ui.MarkdownText

/** Short highlight of the jump target row: a full-width pale background, fading out after about 1.8 seconds. */
@Composable
internal fun JumpHighlight(active: Boolean, reduceMotion: Boolean, content: @Composable () -> Unit) {
    val c = AiraTheme.colors
    val alpha by animateFloatAsState(if (active) 1f else 0f, if (reduceMotion) snap() else tween(260), label = "jump-highlight")
    Box(
        Modifier.fillMaxWidth()
            .background(c.accent.copy(alpha = 0.12f * alpha), AiraShapes.Card),
    ) { content() }
}

internal fun LazyListScope.exchange(
    index: Int, ex: Exchange, conversationId: String?, stage: Takeover.Stage, vm: ChatViewModel, reduceMotion: Boolean, backgroundNote: Boolean,
    openRun: (String) -> Unit,
    kept: KeptPage? = null,
    /** Row key to highlight when jumping in from search or the file library. */
    highlightKey: String? = null,
    /** Two new run entries after a final state: true continues from the summary breakpoint, false restarts from the original goal. */
    recover: (Boolean) -> Unit = {},
    /** The foreground reply directly below the previous foreground reply (Aira sending in a row): top-left corner shrunk, close to the previous one. */
    joinedAbove: Boolean = false,
    /** The next foreground reply directly below this one. */
    joinedBelow: Boolean = false,
) {
    // One foreground turn: the user words and the foreground reply; it does not use the steps and status card of tasks
    if (ex.deskReply != null) {
        deskExchange(index, ex, conversationId, reduceMotion, highlightKey, joinedAbove, joinedBelow)
        return
    }
    if (ex.goal.isNotEmpty()) item("u$index") {
        JumpHighlight(highlightKey == "u$index", reduceMotion) { UserBubble(ex.goal, conversationId, key = "u$index") }
    }
    val paused = ex.status is ExchangeStatus.Paused || ex.status is ExchangeStatus.WaitingUnlock ||
        ex.status is ExchangeStatus.NeedsTakeover || ex.status is ExchangeStatus.NeedsConfirmation ||
        ex.status is ExchangeStatus.NeedsInput || ex.status is ExchangeStatus.Queued
    val active = ex.status.isActive()
    val answering = ex.status == ExchangeStatus.Working && !ex.draft.isNullOrBlank()
    // Interjection: while working it is a step inserted on the right in the steps (see [StepLine]); when no steps are running (finished, or writing the summary) it folds into
    // a weakened small line right under the user message, to separate primary from secondary against the main conversation. Withdrawn interjections are not shown.
    val steers = ex.steers.filterNot { it.state == SteerState.Withdrawn }
    if (active && !answering) {
        item("s$index") { WorkBlock(ex, steers.map { it.text }, reduceMotion, backgroundNote, openRun) }
    } else {
        steers.forEach { n ->
            item("m$index-${n.id}") {
                JumpHighlight(highlightKey == "m$index-${n.id}", reduceMotion) { SteerSupplement(n.text) }
            }
        }
    }
    ex.draft?.takeIf(String::isNotBlank)?.let { draft -> item("d$index") { DraftText(draft, ex.waitingForModel) } }
    item("r$index") {
        JumpHighlight(highlightKey == "r$index", reduceMotion) {
            StatusCard(ex.status, stage, vm, ex.recordedRun, "r$index", conversationId = conversationId, recover = recover)
        }
    }
    // The page kept running in the background after this turn: while still open it is one green line (can be closed), once closed it is a reason sentence
    keptPageRow(index, ex, kept, vm::closeKeptPage)
    if (ex.audios.isNotEmpty()) item("au$index") { GeneratedAudioCards(ex.audios, vm) }
    if (ex.photos.isNotEmpty()) item("p$index") {
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) { GeneratedPhotos(ex.photos, conversationId, 292.dp) }
    }
    if (ex.videos.isNotEmpty()) item("vi$index") { GeneratedVideoCards(ex.videos, vm) }
    if (ex.files.isNotEmpty()) item("f$index") {
        JumpHighlight(highlightKey == "f$index", reduceMotion) { FileCards(ex.files) }
    }
    learningNotes(index, ex, vm)
}

/**
 * Interjections split in two parts: those before the first one not yet handed to the model ([SteerState.unconsumed]), and it together with those after.
 * The answer being generated sits between the two parts.
 */
internal fun steersAroundDraft(steers: List<SteerNote>): Pair<List<SteerNote>, List<SteerNote>> {
    val visible = steers.filterNot { it.state == SteerState.Withdrawn }
    val first = visible.indexOfFirst { it.state.unconsumed }.let { if (it < 0) visible.size else it }
    return visible.take(first) to visible.drop(first)
}

/**
 * [key] of the long press: for a phone interjection in the question and answer in progress that the model has not taken yet, it is given, and the menu offers withdraw and edit accordingly (edit see [editableSteer]).
 * Not given for ones the computer appended ([SteerNote.remote]): editing would turn words belonging only to the current task into a phone interjection, possibly becoming the next job; whether to withdraw is up to the computer.
 */
internal fun withdrawableSteer(exchanges: List<Exchange>, key: String): SteerNote? = exchanges.mapIndexedNotNull { i, ex ->
    if (ex.status.isActive()) ex.steers.firstOrNull { key == "m$i-${it.id}" && it.state.unconsumed && !it.remote } else null
}.firstOrNull()

internal fun ExchangeStatus.isActive() =
    this !is ExchangeStatus.Done && this !is ExchangeStatus.Failed && this !is ExchangeStatus.Cancelled

/**
 * User words: pale blue bubble (dark text), corner radius 20, bottom-right tail 6, at most eighty percent wide. [note] is where the interjection went.
 * With the current screen of the user, on top is the screenshot thumbnail and "Your screen right now · App · time", the note is in the bubble below (see [UserMessage]).
 * With attachments, on top are the photo grid and file cards (see [SentAttachments]), tapping opens the viewer page in the app; the text written starts another bubble below, the path lines are not shown.
 * When quoting an earlier message the quoted one is on top (see [SentQuote]). Long press on the bubble pops up Copy / Quote / Select text ([key] tells which one, see [MessageArea]).
 * For a question asked on a page in the browser, on top is "Web · site" and the selected text (see [SentPage]), the page description lines are not shown.
 */
@Composable
internal fun UserBubble(text: String, conversationId: String?, note: String? = null, key: String = "") {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val paged = remember(text) { AttachedPage.parse(text) }
    val quoted = remember(text) { QuoteMessage.parse(paged.words) }
    val attached = remember(text) { AttachmentMessage.parse(quoted.words) }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 14.dp), contentAlignment = Alignment.CenterEnd) {
        val max = maxWidth * 0.8f
        Column(horizontalAlignment = Alignment.End) {
            paged.page?.let { SentPage(it, max) }
            quoted.quote?.let { SentQuote(it, max) }
            if (attached.hasAttachments) {
                SentAttachments(attached, conversationId, max) { item ->
                    val id = conversationId ?: return@SentAttachments
                    scope.launch { if (!AttachFiles.openSent(context, id, item.path)) Toast.makeText(context, AttachCopy.GONE, Toast.LENGTH_SHORT).show() }
                }
            }
            if (attached.hasAttachments && attached.words.isNotEmpty()) Spacer(Modifier.size(6.dp))
            if ((!attached.hasAttachments || attached.words.isNotEmpty()) && (paged.page == null || quoted.words.isNotEmpty())) UserMessage(conversationId, attached.words.takeIf { attached.hasAttachments } ?: quoted.words, ChatThumbWidth) { words ->
                // The user bubble is a solid pale accent colour + dark text: the selection background uses a slightly stronger accent, the handles stay the accent colour (drawn outside the bubble)
                val colors = AiraTheme.colors
                val bubble = colors.userBubble
                CompositionLocalProvider(LocalTextSelectionColors provides TextSelectionColors(colors.accent, colors.accent.copy(alpha = 0.3f))) {
                    MessageArea(
                        key, QuoteMessage.From.You, words, "selectable-user",
                        Modifier.widthIn(max = max).background(bubble, AiraShapes.UserBubble),
                        lifted = { LiftedMessage(AiraShapes.UserBubble, bubble) { UserBubbleText(words) } },
                    ) { UserBubbleText(words) }
                }
            }
            note?.let { Text(it, Modifier.padding(top = 3.dp, end = 4.dp), style = AiraType.Hint, color = AiraTheme.colors.ink3) }
        }
    }
}

@Composable
private fun UserBubbleText(words: String) {
    Text(words, Modifier.padding(horizontal = 13.dp, vertical = 9.dp), style = BubbleText, color = AiraTheme.colors.ink)
}

/** The message lifted by long press: [color] background, with shadow; when too long (at most half a screen) only the start shows and the rest is cropped. */
@Composable
private fun LiftedMessage(shape: Shape, color: Color, content: @Composable () -> Unit) {
    Box(
        Modifier.floatShadow(AiraTheme.colors, shape).background(color, shape).clip(shape)
            .wrapContentHeight(Alignment.Top, unbounded = true),
    ) { content() }
}

/** Width of the screenshot thumbnail on the conversation page. */
private val ChatThumbWidth = 110.dp

/** The answer being generated: sits on a pale grey background like the finished answer. */
@Composable
private fun DraftText(text: String, generating: Boolean) {
    MarkdownText(
        text, AnswerText.copy(color = AiraTheme.colors.ink),
        Modifier.padding(bottom = ReplyGap).answerSurface(), streaming = generating,
    )
}

/** Weakened small text an interjection folds into after the end: right aligned, a tiny bit paler than the body, right under the user message, separating primary from secondary against the main answer. */
@Composable
private fun SteerSupplement(text: String) {
    Box(
        Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Text(text, Modifier.padding(horizontal = 4.dp), style = SupplementText, color = AiraTheme.colors.inkSoft)
    }
}

/** An interjection while working as a "step inserted on the right": pale blue capsule, right aligned, to tell it apart from the model steps on the left. */
@Composable
private fun SteerStepPill(text: String) {
    val c = AiraTheme.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.End) {
        Text(
            text,
            Modifier.background(c.accentSoft, SteerPillShape).clip(SteerPillShape).padding(horizontal = 12.dp, vertical = 6.dp),
            style = StepText, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * One part of an Aira answer: long press pops up Copy / Quote / Select text (see [MessageArea]), copy and quote use plain text with Markdown symbols removed;
 * [modifier] is the base of the answer, the lifted one is the same text on a white card. When selecting text the selection handles are in a separate popup window, dragging a handle does not pull out the sidebar.
 */
@Composable
internal fun AnswerArea(key: String, answer: String, modifier: Modifier, content: @Composable () -> Unit) {
    val plain = remember(answer) { MarkdownModel.toPlainText(answer) }
    MessageArea(
        key, QuoteMessage.From.Aira, plain, "selectable-answer", modifier,
        lifted = {
            LiftedMessage(AiraShapes.AnswerBubble, AiraTheme.colors.surface) {
                MarkdownText(answer, AnswerText.copy(color = AiraTheme.colors.ink), Modifier.padding(horizontal = 14.dp, vertical = 12.dp), streaming = false)
            }
        },
    ) { content() }
}

/** Distance between several replies under the same message. */
internal val ReplyGap = 8.dp

/**
 * Base of an Aira answer: light theme is a light grey solid, dark theme is a solid one step brighter; no transparency layered, no shadow. Bottom-left tail.
 * Short ones hug the text width, long ones fill; foreground replies, reports and old-style answers all use this one.
 */
@Composable
internal fun Modifier.answerSurface(joinedAbove: Boolean = false): Modifier =
    background(AiraTheme.colors.answer, if (joinedAbove) AiraShapes.AnswerBubbleJoined else AiraShapes.AnswerBubble)
        .padding(horizontal = 13.dp, vertical = 10.dp)

/** Distance between two replies when Aira sends in a row. */
internal val JoinedReplyGap = 3.dp

/**
 * Whether the foreground reply of turn [i] sits directly below the previous foreground reply: this turn has no user words, the previous reply was drawn,
 * and no timeline or call line separates them.
 */
internal fun replyJoinsAbove(exchanges: List<Exchange>, i: Int, calls: CallMarks): Boolean {
    if (i <= 0 || i > exchanges.lastIndex) return false
    val ex = exchanges[i]
    val prev = exchanges[i - 1]
    if (ex.deskReply == null || ex.goal.isNotEmpty() || !deskReplyShown(ex) || !deskReplyShown(prev)) return false
    return calls.before(i).isEmpty() && timeMarkAt(exchanges, i, calls) == null
}

// ---------- Progress ----------

/**
 * In progress: one status line (breathing dot + current progress + elapsed time), below a vertical-line list of steps (finished grey dots, current blue dot; when stopped waiting for you the current step is an orange dot).
 * When operating the phone in the background, a small line at the very bottom.
 */
@Composable
internal fun WorkBlock(ex: Exchange, steers: List<String>, reduceMotion: Boolean, backgroundNote: Boolean, openRun: (String) -> Unit) {
    val c = AiraTheme.colors
    val paused = ChatCopy.paused(ex.status)
    val elapsed = rememberElapsed(ex.startedAt)
    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 24.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BreathingDot(paused, reduceMotion)
            Text(
                ChatCopy.progressLine(ex), Modifier.weight(1f), style = NowText, color = c.ink,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (elapsed != null) Text(ChatCopy.clock(elapsed), style = ClockText, color = c.ink3)
        }
        ex.goals?.let { GoalChecklistRow(it, ex.runId) }
        if (ex.steps.isNotEmpty() || steers.isNotEmpty()) StepLine(ex.steps, ex.stepActions, steers, live = true, paused = paused)
        // While running you can enter the run process (the page keeps growing by the second); after the end it folds into the "Did N steps · View process" line
        ex.recordedRun?.let { id ->
            Row(
                Modifier.padding(top = 2.dp).clip(AiraShapes.Pill).clickable(role = Role.Button) { openRun(id) }
                    .padding(horizontal = 4.dp, vertical = 4.dp).testTag("work-view-process"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.chat_view_process), style = DoneText, color = c.ink3)
                DirectionalIcon(AiraIcons.Chevron, null, Modifier.size(12.dp), tint = c.ink3)
            }
        }
        if (backgroundNote) {
            Row(
                Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(AiraIcons.Eye, null, Modifier.size(15.dp), tint = c.ink3)
                Text(ChatCopy.BACKGROUND_NOTE, style = NoteText, color = c.ink3)
            }
        }
    }
}

@Composable
private fun GoalChecklistRow(goals: GoalChecklist, runId: String?) {
    val c = AiraTheme.colors
    var expanded by rememberSaveable(runId) { mutableStateOf(false) }
    Column {
        Row(
            Modifier.clickable(role = Role.Button) { expanded = !expanded }.padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(StatusCopy.goals(goals), style = NoteText, color = c.ink2)
            Icon(AiraIcons.Chevron, null, Modifier.size(16.dp).rotate(if (expanded) -90f else 90f), tint = c.ink3)
        }
        if (expanded) goals.items.forEachIndexed { i, goal ->
            Text("${if (i + 1 in goals.confirmed) "✓" else "○"}  $goal", style = NoteText, color = c.ink2)
        }
    }
}

/** Elapsed time from [startedAt]; updates every second; null when the start time is unknown (0). */
@Composable
private fun rememberElapsed(startedAt: Long): Long? {
    if (startedAt <= 0L) return null
    val now by produceState(System.currentTimeMillis(), startedAt) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1_000L - value % 1_000L)
        }
    }
    return (now - startedAt).coerceAtLeast(0L)
}

private enum class Dot { Done, Current, Paused, Dim }

/**
 * Vertical-line steps. With [live] the last step gets a blue or orange dot by the current task state; while running only the latest [ChatCopy.VISIBLE_STEPS] steps are listed,
 * the earlier ones fold into one line, tap to see all.
 */
@Composable
private fun StepLine(steps: List<StepRow>, actions: Map<Int, List<StepAction>>, steers: List<String>, live: Boolean, paused: Boolean) {
    val c = AiraTheme.colors
    var all by rememberSaveable { mutableStateOf(!live) }
    // Which steps are expanded: recorded by the index within this screen, so it does not get confused when the list grows
    val expanded = remember { mutableStateMapOf<Int, Boolean>() }
    // The step count is large enough to be worth collapsing (more than the latest steps listed in this screen) before the "Expand/Collapse" toggle is given
    val collapsible = steps.size > ChatCopy.VISIBLE_STEPS
    val hidden = if (all) 0 else (steps.size - ChatCopy.VISIBLE_STEPS).coerceAtLeast(0)
    Column(
        Modifier.padding(top = 6.dp).fillMaxWidth().drawBehind {
            val x = StepRail.toPx()
            drawLine(c.hair, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
        },
    ) {
        // Top toggle: when folded "N earlier steps", when expanded "Collapse", one tap switches back and forth
        if (collapsible) {
            val label = if (all) stringResource(R.string.collapse) else ChatCopy.earlierSteps(hidden)
            StepItem(label, "", Dot.Dim, current = false, link = true, onClick = { all = !all })
        }
        val visible = steps.drop(hidden)
        visible.forEachIndexed { i, row ->
            val key = hidden + i
            val isLast = key == steps.lastIndex
        // User interjection: a step on the right, inserted between the finished steps and the current step
            if (isLast) steers.forEach { SteerStepPill(it) }
            val dot = when {
                live && isLast && paused -> Dot.Paused
                live && isLast && row.state == StepState.Run -> Dot.Current
                row.state == StepState.Dim -> Dot.Dim
                else -> Dot.Done
            }
            val open = expanded[key] == true
            val detail = actions[row.step].orEmpty()
            StepItem(
                row.text, row.subtitle, dot, current = dot == Dot.Current || dot == Dot.Paused,
                actions = detail, open = open,
                // Only ones with a concrete action can be expanded: expanding shows what this step actually did, to what, and with what result
                onClick = if (detail.isEmpty()) null else ({ expanded[key] = !open }),
            )
        }
        // When there are no steps yet (the interjection was just handed to the task) only the interjection step is shown
        if (visible.isEmpty()) steers.forEach { SteerStepPill(it) }
        // Bottom "Collapse": after expanding, with many steps, scroll to the bottom and collapse without climbing back
        if (all && collapsible) {
            StepItem(stringResource(R.string.collapse), "", Dot.Dim, current = false, link = true, onClick = { all = false })
        }
    }
}

@Composable
private fun StepItem(
    text: String, subtitle: String, dot: Dot, current: Boolean, link: Boolean = false, onClick: (() -> Unit)? = null,
    actions: List<StepAction> = emptyList(), open: Boolean = false,
) {
    val c = AiraTheme.colors
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(
        Modifier.fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier.clickable(onClickLabel = stringResource(if (open) R.string.collapse else R.string.chat_expand_steps), onClick = onClick)
                } else Modifier,
            )
            .heightIn(min = 28.dp).padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(StepRail * 2), contentAlignment = Alignment.Center) { StepDot(dot) }
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text, style = if (current) StepCurrentText else StepText,
                color = when {
                    link -> c.accent
                    current -> c.ink
                    else -> c.ink2
                },
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotEmpty()) Text(subtitle, style = AiraType.Hint, color = c.ink3, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // Tap to expand: the few things this step actually did, one per line "what was done · to what · result", worded the same as the run process page
            if (open) actions.forEach { a ->
                Text(
                    ChatCopy.actionLine(a), Modifier.padding(top = 2.dp),
                    style = AiraType.Hint, color = if (a.failed) c.bad else c.ink3, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // Only ones with actions can be expanded: a small arrow at the right, pointing down when expanded
        if (actions.isNotEmpty()) DirectionalIcon(
            AiraIcons.Chevron, null,
            Modifier.padding(start = 6.dp).size(12.dp).graphicsLayer { rotationZ = if (open) if (rtl) -90f else 90f else 0f },
            tint = c.ink3,
        )
    }
}

/** Step dot: 6dp solid; the current step has a 3dp pale halo ring around it. */
@Composable
private fun StepDot(dot: Dot) {
    val c = AiraTheme.colors
    val (fill, ring) = when (dot) {
        Dot.Done -> c.ink3 to null
        Dot.Dim -> c.hair to null
        Dot.Current -> c.accent to c.accentSoft
        Dot.Paused -> c.warnSolid to c.warnSoft
    }
    // The base colour covers the vertical line first, so the dot is clean
    val bg = c.bg
    Box(
        Modifier.size(12.dp).drawBehind {
            val center = Offset(size.width / 2, size.height / 2)
            if (ring != null) {
                drawCircle(bg, 6.dp.toPx(), center)
                drawCircle(ring, 6.dp.toPx(), center)
            }
            drawCircle(fill, 3.dp.toPx(), center)
        },
    )
}

/** Spinner: a pale ring with a solid arc on top. [spinning] false (animation off, stopped waiting for you) stays in place. */
@Composable
internal fun Spinner(modifier: Modifier, spinning: Boolean, track: Color, head: Color) {
    val turn = if (!spinning) 0f else rememberInfiniteTransition(label = "spin").animateFloat(
        0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "spin",
    ).value
    Box(
        modifier.graphicsLayer { rotationZ = turn }
            .border(2.dp, track, CircleShape)
            .border(
                2.dp,
                Brush.sweepGradient(0f to Color.Transparent, 0.62f to Color.Transparent, 0.63f to head, 0.88f to head, 0.89f to Color.Transparent),
                CircleShape,
            ),
    )
}

/** The "alive" signal of the working line: a breathing small dot (pale to solid, slightly enlarging); when stopped waiting for you it turns orange and stays still. */
@Composable
private fun BreathingDot(paused: Boolean, reduceMotion: Boolean) {
    val c = AiraTheme.colors
    val active = !paused && !reduceMotion
    val breathe = if (active) rememberInfiniteTransition(label = "breathe").animateFloat(
        0f, 1f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breathe",
    ).value else 1f
    val scale = if (active) 0.8f + 0.38f * breathe else 1f
    val alpha = if (active) 0.28f + 0.72f * breathe else 1f
    Box(
        Modifier.padding(top = 5.dp).size(9.dp).graphicsLayer { scaleX = scale; scaleY = scale; this.alpha = alpha }
            .background(if (paused) c.warnSolid else c.accent, CircleShape),
    )
}

package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.ui.components.DirectionalIcon
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.chat.SharedFile
import com.ganguydhrubo.aira.task.ConfirmationCopy
import com.ganguydhrubo.aira.takeover.Takeover
import com.ganguydhrubo.aira.task.TaskService
import com.ganguydhrubo.aira.ui.components.ButtonKind
import com.ganguydhrubo.aira.ui.components.ButtonSize
import com.ganguydhrubo.aira.ui.components.AiraButton
import com.ganguydhrubo.aira.ui.components.AiraCard
import com.ganguydhrubo.aira.ui.components.cardSurface
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraShapes
import com.ganguydhrubo.aira.ui.theme.AiraSize
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.viewer.FileViewer
import com.ganguydhrubo.aira.ui.theme.AiraType
import com.ganguydhrubo.aira.voice.VoicePlayback
import kotlinx.coroutines.launch
import com.ganguydhrubo.aira.settings.ui.StatusCopy
import com.ganguydhrubo.aira.ui.MarkdownText

/**
 * Which task the buttons on the cards that need your hands (take over, approve once, pause) go to: the chat page own question and answer uses [of],
 * and a task being handled (by its number) is given by the question card of the main chat, where a tap affects only that task.
 */
internal class NeedOps(
    val cancel: () -> Unit, val resume: () -> Unit, val takeOver: () -> Unit, val handBack: () -> Unit,
    val finishedMyself: () -> Unit, val skip: () -> Unit, val approve: (Int) -> Unit, val decline: (Int) -> Unit,
) {
    companion object {
        fun of(vm: ChatViewModel) = NeedOps(vm::cancel, vm::resume, vm::takeOver, vm::handBack, vm::finishedMyself, vm::skip, vm::approve, vm::decline)
    }
}

/** The three cards for take over, approve once and pause; when [title] is given it overrides the default title (the question card of the main chat carries the name of the task). Other states are not drawn. */
@Composable
internal fun NeedStatusCard(status: ExchangeStatus, stage: Takeover.Stage, ops: NeedOps, title: String? = null) {
    when (status) {
        is ExchangeStatus.NeedsTakeover -> {
            val label = takeoverReasonLabel(status.reason)
            val heading = title ?: if (label != null) stringResource(R.string.takeover_title_reason, stringResource(label)) else stringResource(R.string.takeover_title)
            val handedOver = stage == Takeover.Stage.HandedOver
            val text = if (handedOver) stringResource(R.string.takeover_handed_over_hint) else status.message
            // The goods, amount and address of a payment each get their own line: this card is the confirmation before paying
            val body = listOfNotNull(text, StatusCopy.paymentLines(status.item, status.amount, status.address)).joinToString("\n")
            NeedCard(heading, body, footer = { TextLink(stringResource(R.string.action_cancel_task), ops.cancel) }) {
                if (handedOver) {
                    CardButton(stringResource(R.string.action_finished_myself), onClick = ops.finishedMyself)
                    CardButton(stringResource(R.string.action_hand_back), primary = true, onClick = ops.handBack)
                } else {
                    CardButton(stringResource(R.string.action_skip), onClick = ops.skip)
                    CardButton(stringResource(R.string.action_take_over), primary = true, onClick = ops.takeOver)
                }
            }
        }
        // Only actions that spend money need your approval, and each approval covers just this one time
        is ExchangeStatus.NeedsConfirmation -> NeedCard(status.title, status.body + "\n" + ConfirmationCopy.NOTE) {
            CardButton(stringResource(R.string.chat_refuse), onClick = { ops.decline(status.key) })
            CardButton(stringResource(R.string.chat_allow_once), primary = true, onClick = { ops.approve(status.key) })
        }
        is ExchangeStatus.Paused -> NeedCard(title ?: stringResource(if (status.resumable) R.string.chat_paused else R.string.chat_waiting_for_you), status.why) {
            CardButton(stringResource(R.string.action_cancel_task), onClick = ops.cancel)
            if (status.resumable) CardButton(stringResource(R.string.chat_continue), primary = true, onClick = ops.resume)
        }
        else -> Unit
    }
}

@StringRes
fun takeoverReasonLabel(reason: String): Int? = when (reason) {
    "captcha" -> R.string.takeover_reason_captcha
    "login" -> R.string.takeover_reason_login
    "access_blocked" -> R.string.takeover_reason_access_blocked
    "payment" -> R.string.takeover_reason_payment
    "decision" -> R.string.takeover_reason_decision
    else -> null
}

/** The state of a question and answer right now: what you need to do is a white card ([NeedCard]), and the result is laid directly on the background. */
@Composable
internal fun StatusCard(
    status: ExchangeStatus, stage: Takeover.Stage, vm: ChatViewModel, runId: String?,
    /** Used by the long-press menu of an answer to recognize this one (see [MessageArea]). */
    key: String,
    /** The /workspace reference cards inside an answer must go through the workspace of this conversation when opened. */
    conversationId: String?,
    recover: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    when (status) {
        ExchangeStatus.Working -> Unit
        ExchangeStatus.WaitingUnlock -> NeedCard(stringResource(R.string.chat_wait_unlock), stringResource(R.string.chat_unlock_body))
        is ExchangeStatus.NeedsTakeover -> NeedStatusCard(status, stage, NeedOps.of(vm))
        is ExchangeStatus.NeedsInput -> {
            val options = status.options.orEmpty()
            val note = stringResource(R.string.no_answer_note, TaskService.INPUT_TIMEOUT_MINUTES)
            NeedCard(
                stringResource(R.string.input_title), stringResource(R.string.chat_input_body, status.prompt, note),
                options = if (options.isEmpty()) null else ({
                    options.forEach { o -> AiraButton(o, { vm.answer(o) }, Modifier.fillMaxWidth(), kind = ButtonKind.Tonal, size = ButtonSize.Medium) }
                }),
            ) {
                if (options.isEmpty()) CardButton(stringResource(R.string.action_cancel_task), onClick = vm::cancel)
            }
        }
        is ExchangeStatus.NeedsConfirmation, is ExchangeStatus.Paused -> NeedStatusCard(status, stage, NeedOps.of(vm))
        // Queued waiting to start: it starts by itself when its turn comes, tapping continue cannot jump the queue, and only Cancel is offered
        is ExchangeStatus.Queued -> NeedCard(stringResource(R.string.chat_queued), status.why) {
            CardButton(stringResource(R.string.action_cancel_task), onClick = vm::cancel)
        }
        // Long-press the whole answer to pop up the menu; copy and quote take only the text of the answer, without the hint above. The same kind of gray block as the foreground replies: no head, no tail buttons, and short ones hug the text width
        is ExchangeStatus.Done -> Box(Modifier.padding(bottom = ReplyGap)) {
            AnswerArea(key, status.answer, Modifier.answerSurface()) {
                Column {
                    status.unverifiedLine?.let { line ->
                        Row(Modifier.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(18.dp).background(AiraTheme.colors.warnSoft, CircleShape), contentAlignment = Alignment.Center) {
                                Icon(AiraIcons.Exclaim, null, Modifier.size(11.dp), tint = AiraTheme.colors.warn)
                            }
                            Text(line, style = AiraType.Caption, fontWeight = FontWeight.SemiBold, color = AiraTheme.colors.ink2)
                        }
                    }
                    MarkdownText(status.answer, AnswerText.copy(color = AiraTheme.colors.ink))
                    OutputRefs(status.answer, conversationId) { item ->
                        val id = conversationId ?: return@OutputRefs
                        scope.launch { if (!AttachFiles.openSent(context, id, item.path)) Toast.makeText(context, AttachCopy.GONE, Toast.LENGTH_SHORT).show() }
                    }
                }
            }
        }
        is ExchangeStatus.Failed -> Column(Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).background(AiraTheme.colors.bad, CircleShape))
                Text(stringResource(R.string.chat_not_done), style = AiraType.BodyStrong, color = AiraTheme.colors.ink)
            }
            MarkdownText(status.reason, AnswerText.copy(color = AiraTheme.colors.ink), Modifier.padding(top = 6.dp).answerSurface())
            RecoveryActions(runId, recover)
        }
        // The note added after a stop counts as the answer of this turn, placed below "Stopped"; one line of small text while it is still being written
        is ExchangeStatus.Cancelled -> Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
            Text(stringResource(R.string.chat_stopped), Modifier.padding(start = 2.dp), style = AiraType.Body, color = AiraTheme.colors.ink2)
            if (status.summarizing) Text(
                StatusCopy.STOP_SUMMARIZING, Modifier.padding(start = 2.dp, top = 4.dp), style = AiraType.Caption, color = AiraTheme.colors.ink3,
            )
            status.summary?.let { summary ->
                Box(Modifier.padding(top = 8.dp)) {
                    AnswerArea(key, summary, Modifier.answerSurface()) {
                        Column {
                            MarkdownText(summary, AnswerText.copy(color = AiraTheme.colors.ink))
                            OutputRefs(summary, conversationId) { item ->
                                val id = conversationId ?: return@OutputRefs
                                scope.launch { if (!AttachFiles.openSent(context, id, item.path)) Toast.makeText(context, AttachCopy.GONE, Toast.LENGTH_SHORT).show() }
                            }
                        }
                    }
                }
            }
            RecoveryActions(runId, recover)
        }
    }
}

/** The audio generated in this turn: name/start of the script, duration, play/stop; tapping the whole card plays, and tapping again stops. */
@Composable
internal fun GeneratedAudioCards(audios: List<com.ganguydhrubo.aira.core.chat.GeneratedAudio>, vm: ChatViewModel) {
    val playback by vm.voice.collectAsState()
    val playing = playback is VoicePlayback.Playing || playback is VoicePlayback.Loading
    val c = AiraTheme.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        audios.forEach { a ->
            Row(
                Modifier.fillMaxWidth().cardSurface(c, AiraShapes.Card).clip(AiraShapes.Card)
                    .clickable(role = Role.Button) { if (playing) vm.stopSpeaking() else vm.playAudio(a.path) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(36.dp).background(c.neutralSoft, FileTileShape), contentAlignment = Alignment.Center) {
                    Icon(AiraIcons.Sound, null, Modifier.size(20.dp), tint = c.ink)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        a.text?.lineSequence()?.firstOrNull()?.take(80)?.takeIf { it.isNotBlank() } ?: stringResource(R.string.chat_audio),
                        style = FileName, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        listOfNotNull(
                            a.durationMs?.let { secondsLabel(it) },
                            stringResource(if (playing) R.string.chat_audio_stop else R.string.chat_audio_play),
                        ).joinToString(" · "),
                        style = FileMeta, color = if (playing) c.accent else c.ink3, maxLines = 1,
                    )
                }
            }
        }
    }
}

/** The video generated in this turn: first-frame cover, duration, opens in the system player on tap. */
@Composable
internal fun GeneratedVideoCards(videos: List<com.ganguydhrubo.aira.core.chat.GeneratedVideo>, vm: ChatViewModel) {
    val c = AiraTheme.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        videos.forEach { v ->
            val poster by produceState<android.graphics.Bitmap?>(null, v.path) { value = vm.loadVideoPoster(v.path) }
            Row(
                Modifier.fillMaxWidth().cardSurface(c, AiraShapes.Card).clip(AiraShapes.Card)
                    .clickable(role = Role.Button) { vm.playVideo(v.path) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier.size(64.dp, 40.dp).background(c.neutralSoft, FileTileShape).clip(FileTileShape),
                    contentAlignment = Alignment.Center,
                ) {
                    val frame = poster
                    if (frame != null) Image(frame.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else Icon(AiraIcons.Camera, null, Modifier.size(20.dp), tint = c.ink)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        v.prompt?.lineSequence()?.firstOrNull()?.take(80)?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.chat_video),
                        style = FileName, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        listOfNotNull(
                            v.durationMs?.let { secondsLabel(it) },
                            v.width.takeIf { it > 0 }?.let { w -> "$w×${v.height}" },
                            stringResource(R.string.chat_video_play),
                        ).joinToString(" · "),
                        style = FileMeta, color = c.ink3, maxLines = 1,
                    )
                }
            }
        }
    }
}

private fun secondsLabel(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

/** After the end state the old scene has been released: both buttons start a new run, and the only difference is whether the confirmed progress in the summary is reused. */
@Composable
private fun RecoveryActions(runId: String?, recover: (Boolean) -> Unit) {
    if (runId == null) return
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CardButton(stringResource(R.string.chat_restart_task), onClick = { recover(false) })
        CardButton(stringResource(R.string.chat_resume_checkpoint), primary = true, onClick = { recover(true) })
    }
}

/**
 * The "Needs you" card (needs your action, a question, confirmation, pause, screen lock, blocked): a white card with an orange dot before the title and the explanation below;
 * [options] is a column of tappable answers; the buttons sit side by side, the secondary on the left (light) and the primary on the right (blue); [footer] is at the very bottom.
 */
@Composable
internal fun NeedCard(
    title: String,
    body: String,
    footer: (@Composable () -> Unit)? = null,
    options: (@Composable () -> Unit)? = null,
    buttons: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = AiraTheme.colors
    AiraCard(Modifier.padding(top = 8.dp, bottom = 12.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).background(c.warnSolid, CircleShape))
                Text(title, style = NeedTitle, color = c.ink)
            }
            Text(body, Modifier.padding(top = 6.dp), style = CardBody, color = c.ink2)
            if (options != null) {
                Column(Modifier.padding(top = 14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) { options() }
            }
            if (buttons != null) {
                Row(
                    Modifier.padding(top = 14.dp).fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) { buttons() }
            }
            footer?.let { Box(Modifier.padding(top = 10.dp).fillMaxWidth(), contentAlignment = Alignment.Center) { it() } }
        }
    }
}

@Composable
internal fun RowScope.CardButton(text: String, primary: Boolean = false, onClick: () -> Unit) {
    AiraButton(
        text, onClick, Modifier.weight(1f).fillMaxHeight(),
        kind = if (primary) ButtonKind.Primary else ButtonKind.Tonal, size = ButtonSize.Medium, maxLines = 2,
    )
}

@Composable
internal fun TextLink(text: String, onClick: () -> Unit) {
    Text(text, Modifier.clip(AiraShapes.Pill).clickable(onClick = onClick).padding(4.dp), style = AiraType.Caption, color = AiraTheme.colors.ink3)
}

/** A file exported to "Downloads/Aira": a small card with name, size and location; one that can be viewed opens in the App ([FileViewer]), and the rest are handed to an App on the system that can open it. */
@Composable
internal fun FileCards(files: List<SharedFile>) {
    val context = LocalContext.current
    val c = AiraTheme.colors
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (f in files) {
            Row(
                Modifier.fillMaxWidth().cardSurface(c, AiraShapes.Card).clip(AiraShapes.Card)
                    .clickable(onClickLabel = stringResource(R.string.chat_open), role = Role.Button) { openShared(context, f) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(36.dp).background(c.neutralSoft, FileTileShape), contentAlignment = Alignment.Center) {
                    Icon(AiraIcons.Doc, null, Modifier.size(20.dp), tint = c.ink)
                }
                Column(Modifier.weight(1f)) {
                    Text(f.name, style = FileName, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${ChatViewModel.sizeLabel(f.size)} · ${f.savedAs.substringBeforeLast('/')}",
                        style = FileMeta, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                DirectionalIcon(AiraIcons.Chevron, null, Modifier.size(AiraSize.SmallIcon), tint = c.ink3)
            }
        }
    }
}

private fun openShared(context: Context, f: SharedFile) = FileViewer.open(context, Uri.parse(f.uri), f.name)

// ---------- Input bar ----------

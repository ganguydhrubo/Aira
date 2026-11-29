package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.cap.sandbox.AttachmentFailure
import com.ganguydhrubo.aira.cap.sandbox.AttachmentFailureReason
import com.ganguydhrubo.aira.core.agent.QuoteMessage
import com.ganguydhrubo.aira.ui.components.keepsKeyboard
import com.ganguydhrubo.aira.ui.components.pageBackground
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.ui.components.GlassBackdrop
import com.ganguydhrubo.aira.ui.components.GlassBar
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraSize
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import com.ganguydhrubo.aira.voice.HoldToTalk
import com.ganguydhrubo.aira.voice.VoiceSource
import com.ganguydhrubo.aira.i18n.trPlural
import com.ganguydhrubo.aira.voice.ui.VoiceBarCover
import com.ganguydhrubo.aira.voice.ui.VoiceConverting
import com.ganguydhrubo.aira.voice.ui.VoiceFloat
import com.ganguydhrubo.aira.voice.ui.VoicePlaceholder
import com.ganguydhrubo.aira.voice.ui.VoiceSheetHost
import com.ganguydhrubo.aira.voice.ui.holdToTalk
import com.ganguydhrubo.aira.voice.ui.rememberVoiceHold
import com.ganguydhrubo.aira.voice.ui.voiceState

/**
 * Glass capsule input bar: "+" on the left, send on the right (grey when empty); while a task runs there is an extra stop, and extra messages queue above the input bar first.
 * Chat runs in the foreground: what the foreground is handling is a strip above the input bar ([DeskTray]), the input bar does not turn busy because of background tasks.
 * "+" opens the feature panel ([onPlus], on the conversation page a list rising from the bottom). Pending attachments are in a row above the input bar ([PendingTray]).
 */
@Composable
internal fun Composer(
    modifier: Modifier,
    text: String,
    onText: (String) -> Unit,
    mode: ComposerMode,
    hasHistory: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    /** The foreground is replying or the work it dispatched is still running: like [ComposerMode.Busy], with no text the right side is stop. */
    working: Boolean = false,
    /** The next item of this conversation that is explicitly queued and not started yet. */
    queued: List<com.ganguydhrubo.aira.task.QueuedFollowUp> = emptyList(),
    onQueueActions: (com.ganguydhrubo.aira.task.QueuedFollowUp) -> Unit = {},
    onCancelQueued: (String) -> Unit = {},
    onEditQueued: (String) -> Unit = {},
    onStartQueued: () -> Unit = {},
    /** When the sandbox is ready there is a "+"; tapping opens the feature panel. */
    onPlus: (() -> Unit)? = null,
    /** Attachments are enabled but cannot be added now: "+" stays, tapping only shows a hint. */
    attachBlocked: Boolean = false,
    attachments: List<PendingAttachment> = emptyList(),
    importing: Boolean = false,
    rejected: List<AttachmentFailure> = emptyList(),
    overLimit: Int = 0,
    onRemove: (String) -> Unit = {},
    onDismissRejected: () -> Unit = {},
    /** Entry above the input box for the main model of this conversation. */
    mainModel: MainModelUi = MainModelUi(),
    onMainModel: () -> Unit = {},
    /** Quote to send with the next message; sometimes a small strip above the input box, x removes it. */
    quote: QuoteMessage.Quote? = null,
    onRemoveQuote: () -> Unit = {},
    editRequest: Int = 0,
    /** Picture of the layer behind the input bar; when null the input bar does no blur and uses an opaque background. */
    backdrop: GlassBackdrop? = null,
    reduceMotion: Boolean = false,
    /** Hold to talk opens a session from here; when null the input box can only type. */
    voice: VoiceSource? = null,
    /** Text after speaking; the caller appends it after the existing text, no auto send. */
    onVoiceText: (String) -> Unit = {},
    /** Text spoken after release in the "Listening" card ("Release to send"): the caller appends it to the existing text and sends directly. Without it there is no "Release to send". */
    onVoiceSend: ((String) -> Unit)? = null,
    /** The "Choose" in "Voice input is not available yet": go to settings to choose speech to text. */
    onPickSpeech: () -> Unit = {},
    /** The "Download offline voice pack" in "Voice input is not available yet": go to the offline voice pack page. */
    onOpenVoicePacks: () -> Unit = {},
    /** Earpiece button: enter a voice call; not shown when null. */
    /** Who the words spoken while a task runs go to: the top of the card reads "Interject to ...". */
    steerTarget: String? = null,
    /** True while holding to talk: the conversation content is blurred along with it. */
    onVoiceHolding: (Boolean) -> Unit = {},
    sendFromIme: Boolean = false,
    draftKey: String? = null,
    /** Tasks the foreground dispatched for this session: when some are in progress there is a progress strip above the input bar. */
    deskTasks: List<com.ganguydhrubo.aira.core.frontdesk.DeskTaskView> = emptyList(),
    /** "Stop" for one item in the progress strip. */
    onStopTask: (String) -> Unit = {},
    /** "View detailed process" for one item in the progress strip. */
    onTaskDetail: (String) -> Unit = {},
) {
    val c = AiraTheme.colors
    var fieldFocused by remember { mutableStateOf(false) }
    // The bottom fades from the page background to transparent; the input bar is glass floating above it
    val fade = remember(c) { Brush.verticalGradient(0f to c.bg.copy(alpha = 0f), 0.25f to c.bg, 1f to c.bg) }
    val busy = mode == ComposerMode.Busy
    val context = LocalContext.current
    // With the attachment feature on keep "+"; when it cannot add now only show a hint, do not expand the panel
    val showAttach = onPlus != null || attachBlocked
    val density = LocalDensity.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val field = remember { FocusRequester() }
    val ime = WindowInsets.ime
    val nav = WindowInsets.navigationBars
    // "Release to send" sends directly, like the send key
    val vh = androidx.compose.runtime.key(draftKey) { rememberVoiceHold(voice, onVoiceText, onVoiceSend?.let { send -> { text -> send(text) } }) }
    val vState = voiceState(vh)
    val voiceHolding = vh?.holding == true
    LaunchedEffect(voiceHolding) { onVoiceHolding(voiceHolding) }
    LaunchedEffect(editRequest) {
        if (editRequest > 0) {
            field.requestFocus()
            keyboard?.show()
        }
    }
    // While the input box is focused, long press is left to the system text selection and paste (also floating, split and physical keyboard); when not focused, a hold-to-talk gesture is laid over the input box
    val voiceGesture = vh != null && (!fieldFocused || voiceHolding)
    // Keyboard from shown to hidden (back key, the keyboard own hide key): the input box loses focus too, and hold to talk works again. Only the keyboard change is watched, physical keyboards (never shown) are unaffected
    LaunchedEffect(ime, density, vh != null) {
        if (vh == null) return@LaunchedEffect
        var wasUp = false
        snapshotFlow { ime.getBottom(density) > 0 }.collect { up ->
            if (wasUp && !up && fieldFocused) focus.clearFocus()
            wasUp = up
        }
    }
    // When the text outside the input box changes (filled in after speaking, tapped an example), the cursor goes to the end, so talking or typing continues after it
    var fieldValue by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    val shownValue = if (fieldValue.text == text) fieldValue else TextFieldValue(text, TextRange(text.length))
    Box(
        modifier.fillMaxWidth()
            .pageBackground(c.bg, fade)
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            .padding(start = ComposerInset, end = ComposerInset, top = 10.dp, bottom = 6.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            DeskTray(deskTasks, reduceMotion, backdrop, onStopTask, onTaskDetail)
            FollowUpTray(
                queued, active = mode != ComposerMode.Idle,
                onEdit = onEditQueued, onCancel = onCancelQueued, onStartNow = onStartQueued, onActions = onQueueActions,
            )
            quote?.let { QuoteChip(it, onRemoveQuote, Modifier.padding(bottom = 6.dp)) }
            MainModelChip(mainModel, busy = busy || working, onClick = onMainModel, modifier = Modifier.padding(bottom = 6.dp))
            if (attachments.isNotEmpty()) PendingTray(attachments, onRemove, Modifier.padding(bottom = 2.dp))
            if (importing || rejected.isNotEmpty() || overLimit > 0) {
                Column(Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (importing) Text(AttachCopy.IMPORTING, style = AiraType.Caption, color = c.ink3)
                    if (rejected.isNotEmpty() || overLimit > 0) {
                        // The over-limit hint states the current tier, no more hard-coded 200 MiB
                        val ctx = LocalContext.current
                        val attachmentLimitLabel = remember(ctx) {
                            trPlural(R.plurals.settings_attachment_file_limit_mb_n, com.ganguydhrubo.aira.settings.FeatureFlags.get(ctx).attachmentMaxMb())
                        }
                        val why = listOfNotNull(
                            rejected.takeIf { it.isNotEmpty() }?.map { failure ->
                                when (failure.reason) {
                                    AttachmentFailureReason.TOO_LARGE -> stringResource(R.string.chat_attach_too_large, failure.name, attachmentLimitLabel)
                                    AttachmentFailureReason.LOW_DEVICE_SPACE -> stringResource(R.string.chat_attach_low_device_space, failure.name)
                                    AttachmentFailureReason.WORKSPACE_LIMIT -> stringResource(R.string.chat_attach_workspace_limit, failure.name)
                                    AttachmentFailureReason.IO_ERROR -> stringResource(R.string.chat_attach_io_error, failure.name)
                                }
                            }?.joinToString("\n"),
                            overLimit.takeIf { it > 0 }?.let(AttachCopy::overLimit),
                        ).joinToString("\n")
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(why, Modifier.weight(1f), style = AiraType.Caption, color = c.warn)
                            TextLink(stringResource(R.string.ok_got_it), onDismissRejected)
                        }
                    }
                }
            }
            if (vh != null) {
                val title = if (busy && !steerTarget.isNullOrBlank()) stringResource(R.string.voice_steer_to, steerTarget)
                else stringResource(R.string.voice_listening)
                VoiceFloat(vh, vState, title, backdrop, reduceMotion)
            }
            Box(Modifier.fillMaxWidth()) {
            // Solid card: translucent glass would show two colours when the backing behind the two rows differs, the input bar does not use Gaussian blur
            GlassBar(Modifier.fillMaxWidth().keepsKeyboard()) {
                val canSend = AttachTray.canSend(text, attachments, importing)
                // Two rows: the first is pure input, the second is buttons; however much text, the button layout does not move
                Column(Modifier.weight(1f)) {
                    // start 14dp: the left edge of the text aligns with the visible left edge of the + icon (20dp icon centred in the 40dp button, the glyph itself inset about another 4dp)
                    Box(Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 4.dp)) {
                        val converting = vState is HoldToTalk.State.Converting
                        if (text.isEmpty() && !converting) {
                            if (vh != null) VoicePlaceholder(mode)
                            else Text(ChatCopy.placeholder(mode, hasHistory), style = AiraType.Body, color = c.ink3, maxLines = 1)
                        }
                        BasicTextField(
                            shownValue,
                            { v -> fieldValue = v; if (v.text != text) onText(v.text) },
                            Modifier.fillMaxWidth().testTag("composer-field").focusRequester(field)
                                .alpha(if (converting) 0f else 1f)
                                .onFocusChanged { fieldFocused = it.isFocused },
                            textStyle = AiraType.Body.copy(color = c.ink, textDirection = TextDirection.Content),
                            cursorBrush = SolidColor(c.accent),
                            maxLines = 5,
                            keyboardOptions = if (sendFromIme) KeyboardOptions(imeAction = ImeAction.Send) else KeyboardOptions.Default,
                            keyboardActions = if (sendFromIme) KeyboardActions(onSend = {
                                if (AttachTray.canSend(text, attachments, importing)) onSend()
                            }) else KeyboardActions.Default,
                        )
                        // After the provider is released it is transcribing: a spinner in the input box, the transcribed text is filled in
                        if (converting) VoiceConverting(Modifier.align(Alignment.CenterStart))
                        if (voiceGesture && vh != null) {
                            Box(Modifier.matchParentSize().holdToTalk(vh) { field.requestFocus(); keyboard?.show() })
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (showAttach) {
                            val label = AttachCopy.ADD
                            val blockedHint = stringResource(R.string.attach_blocked_running)
                            Box(
                                Modifier.size(AiraSize.IconButton).clip(CircleShape)
                                    .clickable(enabled = !importing, onClickLabel = label, onClick = {
                                        if (attachBlocked) {
                                            Toast.makeText(context, blockedHint, Toast.LENGTH_SHORT).show()
                                        } else onPlus?.invoke()
                                    }),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(AiraIcons.Plus, label, Modifier.size(20.dp), tint = c.ink)
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        // The mic is always there: hold to listen, tap to hint to hold (if the engine is unavailable the explanation page pops up directly); once the keyboard is out, long press on the input box is left to the system text selection
                        if (vh != null) {
                            val hint = stringResource(R.string.voice_hold_to_talk)
                            Box(
                                Modifier.size(AiraSize.IconButton).testTag("composer-mic").holdToTalk(vh) { if (vh.engineUsable) vh.toast = hint else vh.explainUnavailable() },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(AiraIcons.Mic, hint, Modifier.size(AiraSize.Icon), tint = c.ink)
                            }
                        }
                        // While working (task running, Aira replying or dispatched work running) with no text it is stop; once text is written stop yields to send, and the message sent is handed to Aira
                        if ((busy || working) && !canSend) {
                            Box(
                                Modifier.size(AiraSize.IconButton).clip(CircleShape)
                                    .clickable(onClickLabel = stringResource(R.string.chat_stop), onClick = onStop),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(AiraIcons.Stop, stringResource(R.string.chat_stop), Modifier.size(26.dp), tint = c.ink)
                            }
                        }
                        if (!(busy || working) || canSend) {
                        // Black background with white arrow when sendable (primary action); grey background with grey arrow when input is empty: send is the primary action, the empty state also has a round background and +/mic to separate the levels, but the grey arrow shows it is not usable yet. All tokens, dark theme inverts automatically
                            Box(
                                Modifier.size(AiraSize.IconButton)
                                    .clip(CircleShape)
                                    .background(if (canSend) c.ink else c.neutralSoft)
                                    .clickable(enabled = canSend, onClickLabel = stringResource(R.string.chat_send)) { onSend() },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(AiraIcons.Up, stringResource(R.string.chat_send), Modifier.size(20.dp), tint = if (canSend) c.bg else c.ink3)
                            }
                        }
                    }
                }
            }
            if (vh != null) VoiceBarCover(vh, vState, reduceMotion, Modifier.matchParentSize())
            }
            if (vh != null) VoiceSheetHost(vh, onPickSpeech, onOpenVoicePacks)
        }
    }
}

package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.chat.SharedDraft
import com.ganguydhrubo.aira.chat.SharedFile
import com.ganguydhrubo.aira.cap.sandbox.AttachmentFailure
import com.ganguydhrubo.aira.core.agent.QuoteMessage
import com.ganguydhrubo.aira.core.agent.GoalChecklist
import com.ganguydhrubo.aira.core.agent.NoticeTurn
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.learn.memory.MemoryNote
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.learn.skills.SkillNote
import com.ganguydhrubo.aira.settings.Problem
import com.ganguydhrubo.aira.takeover.Takeover
import com.ganguydhrubo.aira.task.SteerNote
import com.ganguydhrubo.aira.task.SteerState
import com.ganguydhrubo.aira.task.QueuedFollowUp
import com.ganguydhrubo.aira.core.agent.AttachedPage
import com.ganguydhrubo.aira.core.screen.user.UserScreenMessage

enum class StepState { Ok, Run, Wait, Dim }

/**
 * One action within a step: what was done ([label], the UI wording of the tool, not the tool name), to what, and with what result (the effect in the run record).
 * Listed one by one when the step is expanded: the one-line title is a summary, to see what exactly was tapped or typed, look here.
 */
data class StepAction(val label: String, val target: String?, val effect: String?, val failed: Boolean)

/**
 * One line of the execution process, from what was actually done (activity in run events): [title] is what was done (reads are merged into "Looked at the chat list of an app"),
 * [reason] is the purpose the model wrote for that step (empty when not written), [subtitle] is the explanation when it did not succeed, normally empty.
 */
data class StepRow(val step: Int, val title: String, val subtitle: String, val state: StepState, val reason: String = "") {
    /** How this step is worded in the UI: the model own words, or the tool wording when there are none. */
    val text: String get() = if (shouldHideRawReason(reason)) title else reason.ifEmpty { title }

    companion object {
        /**
         * When the model did not follow the language instruction and wrote a purpose in Han characters only,
         * avoid showing it in the UI and fall back to the localised action title (such as Tap · Settings).
         * The rule needs Han characters and no kana: written Japanese almost always mixes in kana (particles/inflection),
         * otherwise a Japanese purpose written by the model under the language instruction would be hidden whole in a Japanese UI.
         */
        internal fun shouldHideRawReason(reason: String): Boolean {
            if (reason.isEmpty()) return false
            return reason.any { it in '\u4e00'..'\u9fa5' } && reason.none { it in '\u3040'..'\u30ff' }
        }
    }
}

sealed interface ExchangeStatus {
    data object Working : ExchangeStatus
    data object WaitingUnlock : ExchangeStatus
    /** When payment takeover happens [item]/[amount]/[address] are listed separately on the card. */
    data class NeedsTakeover(
        val reason: String, val message: String,
        val item: String? = null, val amount: String? = null, val address: String? = null,
    ) : ExchangeStatus
    data class NeedsInput(val prompt: String, val options: List<String>?) : ExchangeStatus
    /**
     * Waiting for the user to approve one action that costs money (this one time only); [title] "Your approval needed: <action>", [body] one field per line (app, object, full content, amount).
     * [key] is the id of this request, the button carries it, a tap on an old card does not count.
     */
    data class NeedsConfirmation(val title: String, val body: String, val key: Int) : ExchangeStatus
    /** Stopped and waiting; when [resumable], tapping "Continue" carries on, otherwise it continues automatically once the condition is met (the card gives no "Continue"). */
    data class Paused(val why: String, val resumable: Boolean = true) : ExchangeStatus
    /** Not started yet, in the start queue; starts automatically when its turn comes, can only be cancelled. */
    data class Queued(val why: String) : ExchangeStatus
    /**
     * [verified] false means it finished but could not be verified, [note] is the reason; no green tick then. [unconfirmed] are the few places in the answer where no source was found after checking,
     * listed one by one on the card. [reviewed] false means nothing was checked (chat, no checkable values in the answer): no mark at all. [evidence] exists only in the "Basis:" section the model wrote itself in old records; new answer sources are taken from the run record (see [evidenceSource]).
     */
    data class Done(
        val answer: String, val evidence: String?, val verified: Boolean = true, val note: String? = null,
        val unconfirmed: List<String> = emptyList(), val reviewed: Boolean = true,
    ) : ExchangeStatus {
        val unverifiedLine: String? get() = when {
            unconfirmed.isNotEmpty() -> tr(R.string.chat_unconfirmed, unconfirmed.joinToString(tr(R.string.list_sep)))
            verified || !reviewed -> null
            else -> note?.let { tr(R.string.chat_unverified_because, it) } ?: tr(R.string.chat_unverified)
        }
    }
    data class Failed(val reason: String) : ExchangeStatus
    /**
     * The user stopped. [summary] is the note added after stopping (what was done, what was not finished), used as the answer of this turn; null when not yet written or nothing to say.
     * While [summarizing] the note is still being written ("Summarising what was done...").
     */
    data class Cancelled(val summary: String? = null, val summarizing: Boolean = false) : ExchangeStatus
}

/**
 * One question and answer: the user words, the execution process, the current state or result. [live] means a task run since this opening of the app (with steps).
 * [runId] is the run record viewable after the task ends; null while running or when there is no record.
 */
data class Exchange(
    val goal: String,
    val steps: List<StepRow>,
    val status: ExchangeStatus,
    val live: Boolean,
    val runId: String? = null,
    /** While a model request is in flight only the status is shown, the wait is not disguised as an execution step. */
    val waitingForModel: Boolean = false,
    /** Visible text the model has already given in this request; before completion it may become a progress note or the reply. */
    val draft: String? = null,
    /** Memory hints under the result card (remembered / updated / forgotten / do you want me to always do this). */
    val memoryNotes: List<MemoryNote> = emptyList(),
    /** Ids of the memory entries used this time (recorded by code, not self-reported by the model). */
    val usedMemory: List<String> = emptyList(),
    /** Skill hints under the result card (learned / disabled for now because it recently failed). */
    val skillNotes: List<SkillNote> = emptyList(),
    /** Files of this turn exported to "Download/Aira", shown as file cards. */
    val files: List<SharedFile> = emptyList(),
    /** Audio generated by Aira in this turn and kept in the workspace, shown as audio cards. */
    val audios: List<com.ganguydhrubo.aira.core.chat.GeneratedAudio> = emptyList(),
    /** Images generated by Aira in this turn and kept in the workspace, shown as a photo grid. */
    val photos: List<com.ganguydhrubo.aira.core.chat.GeneratedPhoto> = emptyList(),
    /** Videos generated by Aira in this turn and kept in the workspace, shown as video cards. */
    val videos: List<com.ganguydhrubo.aira.core.chat.GeneratedVideo> = emptyList(),
    /** The time (milliseconds) tracking began since this opening of the app; 0 when unknown. */
    val startedAt: Long = 0L,
    /** Elapsed time computed at the end; null when not ended or when the start time is unknown. */
    val elapsedMs: Long? = null,
    /** What was actually done up to now (run events); [steps] is derived from it. */
    val activities: List<RunEvent.Activity> = emptyList(),
    /** The words the model wrote for each step (progress note or call purpose), by step number. */
    val notes: Map<Int, String> = emptyMap(),
    /** What is being done now: the model words for this step, or the progress when several steps run without the model; empty when none. */
    val line: String = "",
    /** Interjections the user made here while the task is running, and where they went. */
    val steers: List<SteerNote> = emptyList(),
    /** The site of the page kept running in the background after this turn (see [Turn.keptPage]); null when none kept. */
    val keptPage: String? = null,
    /** The reason that page was closed later ([Turn.keptPageClosed]); null when still open or unknown. */
    val keptPageClosed: String? = null,
    /** The action actually done in each step (by step number): the title is a summary, look here for the details when a step is expanded. */
    val stepActions: Map<Int, List<StepAction>> = emptyMap(),
    val goals: GoalChecklist? = null,
    /**
     * Reply of the foreground in this turn (when chat goes through the foreground): non-null means this row is a foreground question and answer, drawn as a foreground bubble, no task card;
     * an empty string means still thinking (draws three dots). When done but the foreground said nothing (only dispatched), no empty bubble is drawn.
     */
    val deskReply: String? = null,
    /** Ids of the tasks dispatched (or reported on) by the foreground in this turn, in order; each gets a task card under this question and answer. */
    val deskTasks: List<String> = emptyList(),
    /** A small label when the foreground adds words to, replies to or cancels an existing task in this turn (shown only in this opening, not saved). */
    val deskTool: String? = null,
    /** Which voice call this turn was spoken in ([com.ganguydhrubo.aira.core.agent.Turn.callId]); null for typed chat. */
    val callId: String? = null,
    /** The time this turn was saved; null for one not yet saved (in progress). Calls with no speech are ordered into the conversation by it. */
    val atMs: Long? = null,
)

/**
 * The run that has a run record to view. The notification reminder turn ([NoticeTurn]) was written into the conversation by Aira directly, it ran no task, its id is only used to recognise it:
 * The "View process", sources and restart in the UI all go by this, so that turn has none of them (otherwise tapping in would only say "record expired").
 * Recognising turns and matching them with the saved copy (by [Exchange.runId] in [ChatViewModel]) still uses the original id as before.
 */
val Exchange.recordedRun: String? get() = runId?.takeUnless { it.startsWith(NoticeTurn.RUN_PREFIX) || it.startsWith(DeskChatOps.RUN_PREFIX) }

/**
 * Tasks newly dispatched in this turn. The first item of the foreground report line (which has no user words) is the one being reported ([deskRef]), not counted as newly dispatched;
 * ones the foreground dispatched along the way after the report turn are listed after it and count as new. The "things in this conversation" list goes by it.
 */
val Exchange.deskCards: List<String> get() = if (goal.isEmpty()) deskTasks.drop(1) else deskTasks

/** Which item the foreground report line reports on; null when it is not a report. */
val Exchange.deskRef: String? get() = if (goal.isEmpty()) deskTasks.firstOrNull() else null

/** Whether this foreground line draws text: still thinking (three dots), spoke, or failed to reply are drawn; done but said nothing (only dispatched) draws no empty bubble. */
internal fun deskReplyShown(ex: Exchange): Boolean =
    ex.deskReply != null && (ex.status == ExchangeStatus.Working || ex.deskReply.isNotBlank() || ex.status is ExchangeStatus.Failed)

/** The progress line while running: when waiting for you it says what for; while a model request is in flight only a neutral status; otherwise the words of this step, or if none the latest thing done. */
fun liveLine(ex: Exchange): String? {
    when (ex.status) {
        is ExchangeStatus.NeedsTakeover -> return tr(R.string.takeover_title)
        is ExchangeStatus.NeedsInput -> return tr(R.string.chat_wait_answer)
        is ExchangeStatus.NeedsConfirmation -> return tr(R.string.chat_wait_approval)
        is ExchangeStatus.Queued -> return tr(R.string.chat_queued)
        else -> Unit
    }
    if (ex.waitingForModel) return tr(R.string.chat_working)
    return ex.line.ifEmpty { null } ?: ex.steps.lastOrNull()?.text
}

/** The small text line under an interjection; not written when it has no destination yet. [paused] means the task is waiting for the user, the note says this message only takes effect after continuing. */
fun steerLabel(state: SteerState, paused: Boolean = false): String? = when (state) {
    SteerState.Pending, SteerState.Withdrawn -> null
    SteerState.Received -> tr(if (paused) R.string.steer_received_paused else R.string.steer_received)
    SteerState.Joined -> tr(R.string.steer_joined)
    SteerState.Next -> tr(R.string.steer_next)
    SteerState.Cancelled -> tr(R.string.steer_cancelled)
}

/**
 * Whether an interjection can be taken back for editing. One inserted from the floating pill carries the screen, and one with selected text on a browser page carries the page description; when taken back the input box would start with
 * the `[[screen:...]]` line or the original page description lines, deleting them loses the screen and page, breaking them makes the page unrecognisable, so these two kinds cannot be edited.
 */
internal fun editableSteer(text: String): Boolean = !UserScreenMessage.has(text) && AttachedPage.parse(text).page == null

/**
 * Attachments chosen and waiting to be sent with the next message: content address ([uri]), name and size; they are copied into the conversation workspace only when sending.
 * [photo] ones are thumbnails above the input box, the rest are small file cards.
 */
data class PendingAttachment(
    val uri: String,
    val name: String,
    val size: Long,
    val photo: Boolean = AttachmentMessage.isPhoto(name),
    val workspaceConversationId: String? = null,
    val workspacePath: String? = null,
)

enum class PipMode { Running, NeedsYou, Done }

/**
 * Picture-in-picture shows only the picture: status only by border glow (green while working, orange breathing when you are needed), what you need to do is in the conversation cards.
 * [closed]: the user closed the mini view of this task, leaving only a small button at the bottom right (tap it to open again; it turns orange when you are needed).
 * Closing affects only this one task, the next task shows its mini view as usual.
 */
data class PipUi(
    val visible: Boolean = false,
    val mode: PipMode = PipMode.Running,
    val expanded: Boolean = false,
    val closed: Boolean = false,
)

enum class ComposerMode {
    /** No task, sending makes a new task. */
    Idle,
    /** A task started directly in this conversation is running (started with attachments, or in an old conversation): shows the stop button when nothing is typed; typed text still goes to the foreground. */
    Busy,
    /** The Agent is waiting for an answer, sending is the answer. */
    Answer,
}

/** Who the message goes to when an extra message is sent while a task is in progress in the floating pill: the current task (taken at the next step), or the next task of this conversation (the chat page goes through the foreground and no longer uses it). */
enum class FollowUpMode { Steer, Queue }

data class ChatUi(
    val conversationId: String? = null,
    val exchanges: List<Exchange> = emptyList(),
    /** Id of the project group it belongs to; for a new conversation before the first message it is kept only in the draft / UI state, and written to the side file when the first message is sent. */
    val projectId: String? = null,
    /** The main model used by the next task of this conversation; before the first message the choice stays only inside the UI process. */
    val mainModel: MainModelUi = MainModelUi(),
    /** The condition that was missing when the last send was blocked; empty means it was not blocked. */
    val blocked: List<Problem>? = null,
    val pip: PipUi = PipUi(),
    val composer: ComposerMode = ComposerMode.Idle,
    /** The next item of this conversation explicitly queued and not started yet (in order); removed from here after it starts or is cancelled. */
    val queued: List<QueuedFollowUp> = emptyList(),
    /** Tasks this session foreground dispatched and their phases (in dispatch order); ones in progress show in the "In progress" strip above the input box, each matching a card in the conversation. */
    val deskTasks: List<com.ganguydhrubo.aira.core.frontdesk.DeskTaskView> = emptyList(),
    val takeoverStage: Takeover.Stage = Takeover.Stage.None,
    /** The attachment button next to the input box exists only when the sandbox is ready. */
    val attachEnabled: Boolean = false,
    val input: String = "",
    val attachments: List<PendingAttachment> = emptyList(),
    /** Attachments are being copied into the workspace (while sending). */
    val importing: Boolean = false,
    /** Attachments not accepted (too large or unreadable); empty shows no hint. */
    val rejectedAttachments: List<AttachmentFailure> = emptyList(),
    /** Number not added because it exceeded the count allowed at one time ([AttachTray.LIMIT]); 0 shows no hint. */
    val overLimit: Int = 0,
    /** Content just prefilled into a new conversation by system share; only shown in the input box, does not trigger a task. */
    val sharedDraft: SharedDraft? = null,
    /** When the current session already has a draft, a system share received in the background is held here until the user confirms replacing or cancels. */
    val pendingSharedDraft: SharedDraft? = null,
    /** Quote above the input box to be sent with the next message (long press a message and choose "Quote"); null when none. Kept with the session draft. */
    val quote: QuoteMessage.Quote? = null,
) {
    /** The task is operating on the background virtual screen right now (the hint line above the input box): a screen was opened, it is working, not waiting for you or for unlock. */
    val operatingPhone: Boolean
        get() = pip.visible && pip.mode == PipMode.Running && exchanges.lastOrNull()?.status == ExchangeStatus.Working
}

internal data class ComposerDraft(
    val input: String = "",
    val attachments: List<PendingAttachment> = emptyList(),
    val quote: QuoteMessage.Quote? = null,
    val sharedDraft: SharedDraft? = null,
    val importing: Boolean = false,
    val rejected: List<AttachmentFailure> = emptyList(),
    val overLimit: Int = 0,
    val projectId: String? = null,
) {
    val hasContent: Boolean get() = input.isNotEmpty() || attachments.isNotEmpty() || quote != null || importing || rejected.isNotEmpty()
    fun applyTo(ui: ChatUi) = ui.copy(input = input, attachments = attachments, quote = quote,
        sharedDraft = sharedDraft, importing = importing,
        rejectedAttachments = rejected, overLimit = overLimit, projectId = projectId ?: ui.projectId)
}

internal fun ChatUi.draft() = ComposerDraft(input, attachments, quote, sharedDraft,
    importing, rejectedAttachments, overLimit, projectId)

/**
 * Unified rebuild of the UI when switching conversation: tasks and input content belong to their own conversations, the attachment button capability belongs to the device, and is not lost on rebuild.
 * Every switching path goes through here, then restores the draft of the target conversation itself. A system share can explicitly fill in its own text and attachments.
 */
internal fun ChatUi.rebuildForConversation(
    conversationId: String?,
    exchanges: List<Exchange> = emptyList(),
    takeoverStage: Takeover.Stage = Takeover.Stage.None,
    input: String = "",
    sharedDraft: SharedDraft? = null,
    attachments: List<PendingAttachment> = emptyList(),
    projectId: String? = null,
) = copy(
    conversationId = conversationId,
    exchanges = exchanges,
    projectId = projectId,
    blocked = null,
    pip = PipUi(),
    composer = ComposerMode.Idle,
    input = input,
    queued = emptyList(),
    deskTasks = emptyList(),
    takeoverStage = takeoverStage,
    attachments = attachments,
    importing = false,
    rejectedAttachments = emptyList(),
    overLimit = 0,
    sharedDraft = sharedDraft,
    pendingSharedDraft = null,
    quote = null,
)

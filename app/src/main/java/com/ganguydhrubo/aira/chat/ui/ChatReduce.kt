package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.core.agent.isSitePlace
import com.ganguydhrubo.aira.core.agent.siteHost

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.i18n.uiLocale
import com.ganguydhrubo.aira.task.ConfirmationCopy
import com.ganguydhrubo.aira.task.ConfirmationNotifier
import com.ganguydhrubo.aira.core.agent.AttachmentLines
import com.ganguydhrubo.aira.core.agent.Conversation
import com.ganguydhrubo.aira.core.agent.RunProgress
import com.ganguydhrubo.aira.core.agent.StopSummary
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.task.TaskGate
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.agent.DeskTurn
import com.ganguydhrubo.aira.task.SteerNote
import com.ganguydhrubo.aira.task.SteerState
import kotlinx.coroutines.flow.map
import com.ganguydhrubo.aira.settings.ui.StatusCopy

/** Folds the task state and run events into the question and answer on the chat card (pure functions). */
internal object ChatReduce {
    internal fun TaskState.active() = when (this) {
        TaskState.Idle, is TaskState.Succeeded, is TaskState.Failed, TaskState.Cancelled -> false
        else -> true
    }

    internal fun ExchangeStatus.active() = when (this) {
        is ExchangeStatus.Done, is ExchangeStatus.Failed, is ExchangeStatus.Cancelled -> false
        else -> true
    }

    internal fun ExchangeStatus.needsUser() =
        this is ExchangeStatus.NeedsTakeover || this is ExchangeStatus.NeedsInput || this is ExchangeStatus.Paused ||
            this is ExchangeStatus.NeedsConfirmation

    internal fun reduce(ex: Exchange, s: TaskState, appLabel: (String) -> String = { it }, toolLabel: (String) -> String = { it }): Exchange =
        state(ex, s, appLabel).let {
            it.copy(steps = rows(it, toolLabel, appLabel), stepActions = actionsOf(it.activities, appLabel, toolLabel))
        }

    /** Action details grouped by step number: listed when a step is opened. */
    internal fun actionsOf(activities: List<RunEvent.Activity>, appLabel: (String) -> String, toolLabel: (String) -> String) =
        activities.groupBy { it.step }.mapValues { (_, list) ->
            // Use the UI wording of the tool (the same copy as the run process page), and do not expose the tool name to the user; calls through MCP say the connector name
            list.map { a ->
                val label = a.mcpConnector?.let(StatusCopy::calledMcp) ?: toolLabel(a.label)
                StepAction(label, a.target?.let { where(it, appLabel) }, a.effect, a.failed)
            }
        }

    /**
     * The card for what a task being handled needs your hands for right now (take over, approve once, get something done first), the same kind as in the chat page question and answer;
     * null when it is none of these (including queued, and automatic continue on screen lock). The question card of the main chat uses it, and the buttons act directly on that task.
     */
    internal fun needStatus(s: TaskState, appLabel: (String) -> String): ExchangeStatus? = when (s) {
        is TaskState.WaitingTakeover -> ExchangeStatus.NeedsTakeover(s.reason, s.message, s.item, s.amount, s.address)
        is TaskState.WaitingConfirmation -> ExchangeStatus.NeedsConfirmation(
            ConfirmationCopy.title(s.request), ConfirmationCopy.detail(s.request, appLabel(s.request.app)),
            ConfirmationNotifier.requestKey(s),
        )
        is TaskState.Held -> if (s.reason == TaskGate.LOCKED || s.reason.queued) null else ExchangeStatus.Paused(s.reason.why, s.reason.resumable)
        else -> null
    }

    internal fun state(ex: Exchange, s: TaskState, appLabel: (String) -> String): Exchange = when (s) {
        TaskState.Idle -> ex
        is TaskState.Running -> {
            val goals = (s.progress as? RunProgress.Task)?.goals
            // While calling MCP, say which connector first, overriding what the model wrote
            val progress = s.mcpConnector?.let(StatusCopy::callingMcp) ?: s.progress?.takeIf { goals == null }?.let(StatusCopy::progress)
            // For "what is being done", first use the words the model wrote with the call, and if none, use the purpose in the call
            val said = (s.narration ?: s.reason)?.takeIf(String::isNotBlank)
            val waiting = progress == null && s.tool == null && said == null
            ex.copy(
                status = ExchangeStatus.Working, waitingForModel = waiting, draft = s.preview, goals = goals ?: ex.goals,
                line = if (waiting) "" else progress ?: said.orEmpty(),
                notes = if (s.step > 0 && said != null) ex.notes + (s.step to said) else ex.notes,
            )
        }
        // Preconditions waiting for a capability: continue automatically on screen lock; queued waiting to start; for the rest, only the ones where continue can be tapped get a continue
        is TaskState.Held -> ex.copy(
            status = when {
                s.reason == TaskGate.LOCKED -> ExchangeStatus.WaitingUnlock
                s.reason.queued -> ExchangeStatus.Queued(s.reason.why)
                else -> ExchangeStatus.Paused(s.reason.why, s.reason.resumable)
            },
            waitingForModel = false, draft = null,
        )
        is TaskState.WaitingTakeover ->
            ex.copy(status = ExchangeStatus.NeedsTakeover(s.reason, s.message, s.item, s.amount, s.address), waitingForModel = false, draft = null)
        is TaskState.WaitingInput -> ex.copy(status = ExchangeStatus.NeedsInput(s.prompt, s.options), waitingForModel = false, draft = null)
        is TaskState.WaitingConfirmation -> ex.copy(
            waitingForModel = false,
            draft = null,
            status = ExchangeStatus.NeedsConfirmation(
                ConfirmationCopy.title(s.request), ConfirmationCopy.detail(s.request, appLabel(s.request.app)),
                ConfirmationNotifier.requestKey(s),
            ),
        )
        // The answer is shown as it is (there is no longer an evidence section written by the model); the source is given by the record the code wrote down in the run record
        is TaskState.Succeeded -> ex.copy(status = ExchangeStatus.Done(s.answer.trim(), null, s.verified, s.note, s.unconfirmed, s.reviewed),
            waitingForModel = false, draft = null, line = "")
        is TaskState.Failed -> ex.copy(status = ExchangeStatus.Failed(s.reason), waitingForModel = false, draft = null, line = "")
        TaskState.Cancelled -> ex.copy(status = ExchangeStatus.Cancelled(), waitingForModel = false, draft = null, line = "")
    }

    /**
     * The step list: one line for each thing actually done. Reads appear only when it is known where was read, and consecutive reads of the same place are merged into one line ("Looked at the chat list of Messages");
     * an action is written "Tap · Messages", and if the model wrote words for that step they are used; if it did not succeed it only says it did not succeed, with no error code shown.
     * The status of the last row follows this question and answer: running, waiting for you, finished.
     */
    /** The small line under a step that did not get done: for ones refused by rule it gives the reason, and for the rest it says "Did not succeed". */
    internal fun failedLabel(a: RunEvent.Activity) = ChatCopy.declinedLabel(a.effect) ?: tr(R.string.step_failed)

    internal fun rows(ex: Exchange, toolLabel: (String) -> String, appLabel: (String) -> String): List<StepRow> {
        val out = mutableListOf<StepRow>()
        val said = mutableSetOf<Int>()
        for (a in ex.activities) {
            val where = a.target?.let { where(it, appLabel) }
            val mcp = a.mcpConnector?.let(StatusCopy::calledMcp)
            if (mcp != null) {
                // A call through MCP gets its own line saying the connector; even on failure you can see which connector it was
                out += StepRow(a.step, mcp, if (a.failed) failedLabel(a) else "", StepState.Ok)
            } else if (a.kind == "observe") {
                // A read that succeeded but where it is not known what was read: not listed; reads that did not succeed are still listed
                if (where == null && !a.failed) continue
                val text = if (where == null) toolLabel(a.label)
                    else a.title?.takeIf(String::isNotBlank)?.let { tr(R.string.step_viewed_part, where, it) } ?: tr(R.string.step_viewed, where)
                val subtitle = if (a.failed) failedLabel(a) else ""
                val last = out.lastOrNull()
                if (last?.title != text || last.subtitle != subtitle) out += StepRow(a.step, text, subtitle, StepState.Ok)
            } else {
                val reason = if (said.add(a.step)) ex.notes[a.step].orEmpty() else ""
                val title = listOfNotNull(toolLabel(a.label), where).joinToString(" · ")
                out += StepRow(a.step, title, if (a.failed) failedLabel(a) else "", StepState.Ok, reason)
            }
        }
        if (out.isEmpty()) return out
        val last = when (ex.status) {
            ExchangeStatus.Working -> StepState.Run
            is ExchangeStatus.Done -> StepState.Ok
            is ExchangeStatus.Failed, is ExchangeStatus.Cancelled -> StepState.Dim
            else -> StepState.Wait
        }
        out[out.lastIndex] = out.last().copy(state = last)
        return out
    }

    /** How an activity object is shown to people: a package name becomes the App name, and for "Site domain" only the domain is kept. */
    internal fun where(target: String, appLabel: (String) -> String): String? = when {
        target.isBlank() -> null
        target.isSitePlace() -> target.siteHost()
        com.ganguydhrubo.aira.core.tool.PACKAGE_NAME_RE.matches(target) -> appLabel(target)
        else -> target
    }

    internal fun fromTurn(t: Turn): Exchange {
        // A turn written by the foreground (what the foreground says in chat or calls, and its report): drawn as one foreground row, and each dispatched task gets a card
        if (DeskTurn.isDesk(t)) {
            val status = DeskTurn.failure(t)?.let { ExchangeStatus.Failed(it) } ?: ExchangeStatus.Done(t.outcome, null)
            return Exchange(t.userText, emptyList(), status, live = false, runId = t.runId, deskReply = t.outcome, deskTasks = t.deskTasks,
                callId = t.callId, atMs = t.atMs)
        }
        val status = when (t.status) {
            "succeeded" -> answerParts(t.outcome).let { (a, e) -> ExchangeStatus.Done(a, e) }
            "unverified" -> answerParts(t.outcome).let { (a, e) -> ExchangeStatus.Done(a, e, verified = false, note = t.note, unconfirmed = t.unconfirmed) }
            "cancelled" -> {
                ExchangeStatus.Cancelled(Conversation.stopSummary(t))
            }
            else -> ExchangeStatus.Failed(t.outcome)
        }
        return Exchange(t.userText, emptyList(), status, live = false, runId = t.runId,
            memoryNotes = t.memoryNotes, usedMemory = t.usedMemory, skillNotes = t.skillNotes,
            audios = t.audios,
            photos = t.photos,
            videos = t.videos,
            keptPage = t.keptPage, keptPageClosed = t.keptPageClosed, atMs = t.atMs,
            steers = t.steers.mapIndexed { i, text ->
                SteerNote("turn-$i", text, SteerState.Joined, t.interruptedReplies.getOrNull(i)?.takeIf(String::isNotEmpty),
                    t.finishedReplies.getOrNull(i)?.takeIf(String::isNotEmpty))
            })
    }

    /** One line per attachment at the end of the message: "Attachment:/workspace/inbox/<name>(<size>)"; [files] is (path, bytes) after copying into the workspace. */
    internal fun withAttachments(text: String, files: List<Pair<String, Long>>): String =
        AttachmentLines.composeBytes(text, files)

    fun sizeLabel(bytes: Long): String = AttachmentLines.sizeLabel(bytes)
}

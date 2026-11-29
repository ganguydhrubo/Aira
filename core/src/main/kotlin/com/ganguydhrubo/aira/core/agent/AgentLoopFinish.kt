package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.screen.observation.Place
import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.action.ActionRecorder
import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.run.record.Redactor
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.RunInbox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import com.ganguydhrubo.aira.core.agent.AgentLoop.Companion.VERIFYING_NOTE
import com.ganguydhrubo.aira.core.agent.AgentLoop.Companion.UNCONFIRMED_NOTE

// Agent loop: finishing, interruption, redirection and the closing round
/**
 * A reply with no calls was already recorded into history and shown, and now there is an interjection: carry on with the interjection (returns true).
 * The reply on the screen must be kept: the live text in the UI is cleared right at the start of the next step, so `reply_finished_before_steer` is sent to hang it above the interjection.
 * With no interjection it returns false and does nothing.
 */
internal suspend fun AgentLoop.keepFinished(history: MutableList<Message>, inbox: RunInbox?): Boolean {
    val steers = inbox?.takeSteers().orEmpty()
    if (steers.isEmpty()) return false
    val current = _state.value as? TaskState.Running
    val shown = current?.preview?.trim()
    if (current?.preview != null) _state.value = current.copy(preview = null)
    // Not shortened: this is a complete answer, and the UI should show the full text just as when there is no interjection (its length is bounded by the model's output limit anyway)
    if (!shown.isNullOrEmpty()) emit(RunEvent.State(now(), "reply_finished_before_steer", Redactor.text(shown)))
    appendSteers(history, steers)
    return true
}

/** An interjection cancels only the model request that is being waited for (this step is not written into history, and the next step asks again with the interjection); once a tool call has entered the execution entry it finishes by itself. */
internal suspend fun AgentLoop.routedOrRedirect(
    inbox: RunInbox?, history: List<Message>, specs: List<ToolSpec>, track: StepTrack, step: Int, restarted: (Long) -> Unit,
    onText: ((String) -> Unit)?,
): Pair<ModelReply, ChatModel>? {
    if (inbox == null) return caller.routed(history, specs, track, step, restarted, onText)
    return coroutineScope {
        val pending = async { caller.routed(history, specs, track, step, restarted, onText) }
        select<Pair<ModelReply, ChatModel>?> {
            pending.onAwait { it }
            inbox.redirects.onReceive {
                pending.cancelAndJoin()
                null
            }
        }
    }
}

/**
 * An interjection cancelled the request of step [step]: the text the user had already seen (the preview in the UI) is recorded into history as a reply with text only,
 * and then comes the interjection, so what the model sees next time is the same as what the user saw. When no text was seen, or there is no interjection, nothing is recorded.
 * Thinking content and half tool calls are not in the preview anyway. The text in the UI is cleared here, and hung above the interjection by the `reply_interrupted` event instead.
 */
internal suspend fun AgentLoop.keepInterrupted(history: MutableList<Message>, inbox: RunInbox?, step: Int) {
    val steers = inbox?.takeSteers().orEmpty()
    interruptedStep = step
    val current = _state.value as? TaskState.Running
    val partial = current?.takeIf { it.step == step }?.preview?.trim()
    if (current?.preview != null) _state.value = current.copy(preview = null)
    if (!partial.isNullOrEmpty() && steers.isNotEmpty()) {
        history += Message(Role.Assistant, listOf(Part.Text(partial)), Author.Aira)
        emit(RunEvent.State(now(), "reply_interrupted", RunEvent.clip(Redactor.text(partial))))
    }
    appendSteers(history, steers)
}

/**
 * An operation the user consented to and that has not been used up, or a follow-up they answered ([answered] is that question; null if something else was done afterwards): the follow-up still owed before the answer is handed over;
 * null if neither.
 */
internal fun AgentLoop.owedFollowUp(answered: String?): String? {
    confirmations?.granted?.let { r ->
        val what = listOfNotNull(r.action.name, r.target.takeIf(String::isNotBlank), r.content.takeIf(String::isNotBlank)?.let { "\"$it\"" }).joinToString(" ")
        return Feedback.format("followup_approved", "action" to what)
    }
    return answered?.let { Feedback.format("followup_answered", "prompt" to it.take(200)) }
}

/**
 * The reply of step [step] called no tool, and the text [answer] is the final answer: check it by risk ([AnswerReview]), with the sources found by code.
 * If the check does not match: if it can be sent back ([history] is not null and this task has not sent one back yet) the model is reminded once and null is returned to carry on;
 * otherwise it is handed over anyway, with the places that did not match marked unconfirmed. [facts] is the task situation the check needs to see (see [ReviewFacts]).
 */
internal suspend fun AgentLoop.conclude(task: String, answer: String, step: Int, facts: ReviewFacts, history: MutableList<Message>?): TaskState? {
    if (!reviewFinalAnswer) {
        val sources = review.sourcesOnly(task, answer, media)
        if (sources.isNotEmpty()) emit(RunEvent.Sources(now(), sources))
        return TaskState.Succeeded(answer, verified = false, sources = sources, reviewed = false)
    }
    val r = review.review(task, answer, step, facts, earlierGoals, media) {
        _state.value = TaskState.Running(step, VERIFYING_NOTE, reason = VERIFYING_NOTE,
            preview = (_state.value as? TaskState.Running)?.preview)
    }
    val missing = r.unconfirmed
    if (missing.isNotEmpty() && history != null && !gapsNudged) {
        gapsNudged = true
        TurnPolicy.unconfirmed(r.gaps, r.objections).let { history += ctx.notice(it.source, it.text) }
        return null
    }
    if (missing.isNotEmpty()) emit(RunEvent.Unconfirmed(now(), step, missing.map(::detail)))
    if (r.sources.isNotEmpty()) emit(RunEvent.Sources(now(), r.sources))
    return if (missing.isEmpty()) TaskState.Succeeded(answer, r.verified, r.note, r.sources, reviewed = r.reviewed)
    else TaskState.Succeeded(answer, verified = false, note = UNCONFIRMED_NOTE + missing.joinToString(", "), sources = r.sources, unconfirmed = missing)
}

/**
 * After steps run out one last round is given, with only end_not_done left as a tool: if it is done, answer in text (still checked, but not sent back any more, and places that did not match are marked unconfirmed),
 * if it cannot be done, say honestly what was looked up. If this round gives nothing (or is cut off) it still counts as steps used up.
 */
internal suspend fun AgentLoop.finalTurn(
    task: String, history: MutableList<Message>, specs: List<ToolSpec>, step: Int, labels: Map<String, String>, place: Place?, recorder: ActionRecorder,
    facts: ReviewFacts, inbox: RunInbox?, progress: TaskProgressTracker, closeout: Closeout = Closeout.StepLimit,
): TaskState {
    fun acceptProgress(parsed: CompletionPlanBlock.Extracted) = progress.acceptParsed(parsed, step)
    TurnPolicy.closeout(closeout, progress.state(step)).let { history += ctx.notice(it.source, it.text) }
    repeat(3) { attempt ->
        appendSteers(history, inbox)
        appendRuntimeState(history, place, labels, step, progress.pending(step))
        _state.value = TaskState.Running(step, "", progress = progress.state(step))
        val asked = now()
        val (reply, used) = try {
            caller.askRouted(history, TurnPolicy.finalTools(specs, tools::verb), step, onText = previewFor(step))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ModelError.TaskBudgetExceeded) {
            return StopRules.modelFailed(e)
        } catch (e: ModelError.DailyBudgetExceeded) {
            return StopRules.modelFailed(e)
        } catch (e: Exception) {
            return StopRules.closeoutFailed(closeout, maxSteps)
        }
        val rawText = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim()
        val parsed = CompletionPlanBlock.extract(rawText)
        parsed.stage?.let { stages?.reported(it) }
        acceptProgress(parsed)
        val text = parsed.text
        history += Message(Role.Assistant, cleanReplyParts(reply.parts, text), Author.Aira)
            .also { caller.noteReply(it, used, reply.usage) }
        val calls = ReplyCalls(reply.parts, ::acceptProgress)
        val call = calls.actions.firstOrNull { tools.verb(it.name) in TurnPolicy.FINAL_VERBS }
        val retryWaitMs = caller.lastRetryWaitMs
        val repliedAtMs = now()
        val latencyMs = repliedAtMs - asked - retryWaitMs
        emit(RunEvent.ModelReply(
            now(), step, RunEvent.clip(Redactor.text(text)), call?.name, call?.let { Redactor.args(tools.verb(it.name), it.argsJson, secretField = false) },
            reply.usage?.inputTokens, reply.usage?.outputTokens, reply.usage?.cachedInputTokens, latencyMs, retryWaitMs = retryWaitMs,
            model = used.name, role = if (caller.recordRoles) caller.roleOf(used) else null,
            group = caller.groupOf(used), repliedAtMs = repliedAtMs,
        ))
        // The closing-out model may also be generating when an interjection arrives. At most two re-answers, the rest goes to the next task.
        if (attempt < 2 && inbox?.hasSteers() == true) {
            if (!calls.isEmpty) history += calls.results()
            if (keepFinished(history, inbox)) return@repeat
        }
        if (call == null) {
            if (calls.action == null && !calls.isEmpty && text.isEmpty()) {
                history += calls.results()
                return@repeat
            }
            if (calls.action != null || text.isEmpty() || reply.stopReason == StopReason.MaxTokens) return StopRules.closeoutFailed(closeout, maxSteps)
            return conclude(task, text, step, facts, history = null)!!
        }
        val started = now()
        // Only giving up remains, which does not change the phone
        val exec = tools.executeRead(call)
        recorder.result(step, call.name, tools.verb(call.name), exec.content, exec.record, null, null, now() - started, "model", call.id)
        return StopRules.afterFinalTurn(exec.outcome, maxSteps)
    }
    return StopRules.closeoutFailed(closeout, maxSteps)
}

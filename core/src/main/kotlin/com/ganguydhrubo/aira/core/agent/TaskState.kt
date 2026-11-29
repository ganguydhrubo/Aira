package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.safety.gate.ConfirmationRequest
import com.ganguydhrubo.aira.core.safety.verify.AnswerSource

/** Numbered in the order of the first-round list (from 1); contains only goals the model has confirmed with evidence. */
data class GoalChecklist(val items: List<String>, val confirmed: Set<Int>, val stale: Boolean)

/** Progress when several steps are done at once without the model; the task card and notification say what is being done from it. */
sealed interface RunProgress {
    /** Following a remembered route, doing step [step]/[total]. */
    data class Replay(val step: Int, val total: Int) : RunProgress
    /** Executing [steps] steps (do_steps) given by the model in one go. */
    data class Batch(val steps: Int) : RunProgress
    /** The count/boundary progress of the task reported by the main model along with its work; [name] and [boundary] are written in the user's language. */
    data class Task(val name: String, val done: Int?, val total: Int?, val boundary: String?, val goals: GoalChecklist? = null) : RunProgress {
        val display: String get() = listOfNotNull(
            name.ifBlank { null },
            done?.let { d -> total?.let { "$d/$it" } ?: d.toString() },
            boundary?.ifBlank { null },
        ).joinToString(" · ")
    }
    /**
     * Another task is using [app] (its name in the UI), and this step stops to wait for it to let go (the model asked to wait when opening the App).
     * It is only waiting for another task and needs nothing from the user: the UI still counts it as working, not as "needs your attention".
     */
    data class WaitingForApp(val app: String) : RunProgress
}

sealed interface TaskState {
    /** The kinds of ending: answered, failed, cancelled. */
    sealed interface Terminal : TaskState
    /** Not started running yet. */
    data object Idle : TaskState
    /**
     * [note] is the model's latest sentence, or the name of the latest tool called when there are no words.
     * [tool] is the tool to be called at this step; empty means this step is still waiting for the model's reply (then [note] is still the previous step's).
     * When [progress] is non-null this step does several steps without the model (replaying a route, batch execution).
     * [reason] is the intent the model wrote for this call (the reason in the call arguments); null if not written.
     * [narration] is the words the model wrote along with this call (a progress note, not an answer); "what it is doing" in the UI uses it first, and then [reason] if there is none.
     * [preview] is the visible text already streamed out by the current model request, not yet confirmed to be the final reply or tool progress.
     * [mcpConnector] is the external MCP connector being called right now (the name in config); non-empty only while the call is in progress.
     */
    data class Running(
        val step: Int, val note: String, val tool: String? = null, val progress: RunProgress? = null, val reason: String? = null,
        val narration: String? = null,
        val preview: String? = null,
        val mcpConnector: String? = null,
    ) : TaskState
    /** A capability's precondition is not met at the moment, and it stops here to wait (see [GateReason]); Running resumes once the condition is met or the user taps continue. */
    data class Held(val reason: GateReason) : TaskState
    /** For a payment [item]/[amount]/[address] are listed separately on the takeover card; the outcome is handed back with [AgentLoop.resumeAfterTakeover]. */
    data class WaitingTakeover(
        val reason: String, val message: String,
        val item: String? = null, val amount: String? = null, val address: String? = null,
    ) : TaskState
    data class WaitingInput(val prompt: String, val options: List<String>? = null) : TaskState
    /**
     * Waiting for the user to consent once to an operation that costs money (this one time only); answered with [AgentLoop.answerConfirmation], waiting until an answer, cancellation or timeout (a timeout counts as not consenting).
     */
    data class WaitingConfirmation(val request: ConfirmationRequest) : TaskState
    /**
     * A model reply with no tool call is the [answer] (shown to the user as it is). The check has three outcomes:
     * [reviewed] false means nothing was checked (chat, no checkable value in the answer, and no check model requested), and then [verified] is also false and the UI puts no mark;
     * [verified] is true when checked and all matched; when checked but could not be verified [verified] is false and [note] is the reason.
     * [unconfirmed] are the places that still did not match after being sent back once (the answer is still handed over, with these places marked unconfirmed).
     * [sources] are the reads found by code from the evidence ledger that support the answer (the model does not write the basis).
     * Learning (experience routes, personal skills, App knowledge) looks at the judged outcome and not at the check here, see [LearnGate].
     */
    data class Succeeded(
        val answer: String, val verified: Boolean = true, val note: String? = null,
        val sources: List<AnswerSource> = emptyList(), val unconfirmed: List<String> = emptyList(),
        val reviewed: Boolean = true,
    ) : Terminal {
        /** Checked but could not be verified (marked in the UI, recorded as unverified in evaluation). */
        val doubtful: Boolean get() = reviewed && !verified
    }
    /** [kind] is given by the code that produced the failure, and is not guessed from the [reason] text. */
    data class Failed(val reason: String, val kind: FailKind, val code: FailureCode? = null) : Terminal
    data object Cancelled : Terminal
}

/**
 * Why it stops to wait: decided by the capability that gives this precondition (the core does not know what it is). [code] is the name of the state event in the run record,
 * [why] is the explanation shown to the user (may be empty), and when [resumable] is true the user can tap "Continue", otherwise it continues automatically once the condition is met.
 * When [needsYou] is true the user must do something on the phone before it can carry on (counted as "needs your attention" in the UI, not just waiting for a condition).
 */
data class GateReason(val code: String, val why: String = "", val resumable: Boolean = false, val needsYou: Boolean = false) {
    /** Not started yet, in the start queue (parallel slots full, or the same conversation already has a task): it starts automatically when its turn comes, and tapping "Continue" cannot make it jump the queue. */
    val queued: Boolean get() = code == QUEUED

    companion object {
        const val QUEUED = "queued"

        /** Queued waiting to start; [why] is the sentence shown to the user (for example how many tasks are ahead). */
        fun queued(why: String) = GateReason(QUEUED, why)
    }
}

/** A failure reason generated by the program, for the UI to choose the matching localized text. */
enum class FailureCode { ModelRateLimited }

/** The source of a task failure. */
enum class FailKind {
    /** The Agent called end_not_done and honestly said it cannot be done. */
    GaveUp,
    /** The model call errored or returned an anomaly, or stopped operating without giving a result. */
    Model,
    /** An action safeguard triggered, and it stopped safely. */
    Guard,
    StepLimit,
    /** The per-task or per-provider token budget is used up; no closing request is sent. */
    TokenLimit,
    /** A scheduled task ran past the longest run time in settings and stopped; like a used-up budget, it says nothing about whether the way of doing it works. */
    TimeLimit,
    /** The runtime environment is not satisfied or errored (the phone operation helper, accessibility, no model configured, virtual screen disconnected, and so on). */
    Environment,
    /**
     * Accepted, but the task service or process executing it vanished midway (stopped by the system, process killed).
     * Like a runtime environment error, scoring does not count it as the Agent's fault; learning and skill trials do not count it as not done (only [GaveUp] and [StepLimit] count).
     */
    Interrupted,
}


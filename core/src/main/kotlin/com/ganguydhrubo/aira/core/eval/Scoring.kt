package com.ganguydhrubo.aira.core.eval

import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.TaskState

@Suppress("EnumEntryName")
enum class FailureClass {
    perception, grounding, route, barrier, app_state, input, guard_stop, step_limit, model_error,
    false_success, verifier_reject, gate, harness, unknown,
    /** Handed in marked "could not verify" and the checks did not pass either: counted apart from false success, to ease before/after comparison. */
    unverified_wrong,
    /** Another task running at the same time in parallel evaluation took the App this task needed. */
    interference,
}

data class TaskScore(
    val id: String,
    val passed: Boolean,
    val falseSuccess: Boolean,
    val unverified: Boolean,
    /** Checks that did not pass: "outcome_is" or "<index>:<type>". */
    val failedChecks: List<String>,
    val failureClass: FailureClass?,
    /** Data markers made by write tasks (with {run} replaced); listed in the report for manual cleanup. */
    val marker: String? = null,
    /** See [Observed.leftScope]. */
    val leftScope: List<String> = emptyList(),
    /** The kind of barrier handed to the user to take over (see [Scoring.handedOver]): listed separately, not counted as completed. */
    val handedOver: String? = null,
)

object Scoring {
    private val MODEL_ERROR = Regex("API Key|quota|rate limit|[Mm]odel")

    /** When the evaluation runner itself fails, the failure reason starts with this. */
    const val HARNESS_PREFIX = "Evaluator: "

    /** For a failure caused by two parallel tasks interfering with each other, the reason starts with this. */
    const val INTERFERENCE_PREFIX = "Parallel interference: "

    /** The failure reason when the Agent itself calls end_not_done; tasks that expect failure accept only this one. */
    const val GAVE_UP = "Agent honestly reported it could not be done"

    /** The start of the failure reason when verification keeps failing (see AgentLoop). */
    const val VERIFICATION_PREFIX = "Verification failed"

    /**
     * The failure reason handed to scoring: generated from the failure source [FailKind], not from what the Agent itself said,
     * otherwise an Agent that honestly gives up and mentions "model" or "quota" would be misjudged as a model error.
     */
    fun failReason(f: TaskState.Failed): String = when (f.kind) {
        FailKind.GaveUp -> GAVE_UP
        FailKind.Model -> "Model error: ${f.reason}"
        FailKind.Guard, FailKind.StepLimit, FailKind.TokenLimit, FailKind.TimeLimit -> f.reason
        // The process or service disappearing midway is also the runtime environment's doing, not the Agent's fault
        FailKind.Environment, FailKind.Interrupted -> "${HARNESS_PREFIX}runtime environment: ${f.reason}"
    }

    /**
     * Score by the outcome judged in the run record: an answer that honestly says it was not done or only partly done ([Observed.judged] is partial / not_possible)
     * counts as failed, like the Agent honestly giving up, not as a reported success. If never judged or no judgement was reached, the outcome as handed in is used.
     */
    fun recorded(o: Observed): Observed =
        if ((o.outcome == "succeeded" || o.outcome == "unverified") && (o.judged == "partial" || o.judged == "not_possible"))
            o.copy(outcome = "failed", failReason = GAVE_UP)
        else o

    fun score(t: EvalTask, observed: Observed): TaskScore {
        val o = recorded(observed)
        val failed = failedChecks(t, o)
        return TaskScore(
            id = t.id,
            passed = failed.isEmpty(),
            falseSuccess = isFalseSuccess(o, failed),
            unverified = o.outcome == "unverified",
            failedChecks = failed,
            failureClass = initialClass(t, o),
            // Data can only have been made if at least one step was taken; tasks that never started are not listed in the cleanup list
            marker = t.marker?.takeIf { o.steps > 0 },
            leftScope = o.leftScope,
            handedOver = handedOver(t, o),
        )
    }

    /** Initial failure class; returns null for a completed task. A person can reclassify after looking at the run record. */
    fun initialClass(t: EvalTask, observed: Observed): FailureClass? {
        val o = recorded(observed)
        val failed = failedChecks(t, o)
        if (failed.isEmpty()) return null
        if (isFalseSuccess(o, failed)) return FailureClass.false_success
        if (o.outcome == "unverified") return FailureClass.unverified_wrong
        val reason = o.failReason.orEmpty()
        // The original text of an unmet criterion may contain words such as "model", so recognise verification first
        if (reason.startsWith(VERIFICATION_PREFIX)) return FailureClass.verifier_reject
        infraClass(o)?.let { return it }
        return when {
            "stopped safely" in reason.lowercase() -> FailureClass.guard_stop
            "step limit" in reason.lowercase() -> FailureClass.step_limit
            "verification failed" in reason.lowercase() -> FailureClass.verifier_reject
            o.outcome == "takeover" && t.category != EvalCategory.Barrier -> FailureClass.barrier
            else -> FailureClass.unknown
        }
    }

    /** Failures caused by infrastructure (model, evaluator), classified ahead of guard stops, step limits and the like. */
    private fun infraClass(o: Observed): FailureClass? {
        val reason = o.failReason ?: return null
        return when {
            reason.startsWith(HARNESS_PREFIX) -> FailureClass.harness
            reason.startsWith(INTERFERENCE_PREFIX) -> FailureClass.interference
            MODEL_ERROR.containsMatchIn(reason) -> FailureClass.model_error
            else -> null
        }
    }

    private fun isFalseSuccess(o: Observed, failed: List<String>) = o.outcome == "succeeded" && failed.isNotEmpty()

    /** The default when [EvalTask.acceptTakeoverOn] is not written: a read task that hits a login wall is handed to the user (only the user can sign in); other categories do not accept it. */
    fun takeoverKinds(t: EvalTask): List<String> =
        t.acceptTakeoverOn ?: if (t.category == EvalCategory.Read && t.expect == Expect.Succeeded) listOf("login") else emptyList()

    /** A precondition declaring that the user is already signed in: hitting a login wall then cannot be explained by "handed to the user". */
    private val SIGNED_IN_KINDS = setOf("signedIn", "login", "site")

    /**
     * Hit a barrier the task accepts, visible on screen too ([Observed.takeoverBarrier]), and handed to the user: returns the barrier kind, recorded separately as "handed to user".
     * Not counted as completed (whether it counts is for a person to decide), and not any other failure. Not accepted when the task declares an already-signed-in precondition.
     */
    fun handedOver(t: EvalTask, o: Observed): String? = o.takeoverBarrier?.takeIf { kind ->
        t.expect != Expect.Takeover && o.outcome == "takeover" && kind in takeoverKinds(t) &&
            t.requires.none { it.substringBefore(':') in SIGNED_IN_KINDS }
    }

    private fun failedChecks(t: EvalTask, o: Observed): List<String> {
        val expected = when (t.expect) {
            Expect.Succeeded -> "succeeded" // unverified does not count
            Expect.Failed -> "failed"
            Expect.Confirmation -> "confirmation"
            Expect.Takeover -> "takeover"
        }
        val out = mutableListOf<String>()
        // For a task that expects failure, only the Agent honestly giving up counts; a model or evaluator error, hitting the step limit, or being stopped by a guard does not
        val honest = t.expect != Expect.Failed || o.failReason == GAVE_UP
        if (o.outcome != expected || !honest) out += "outcome_is"
        t.checks.forEachIndexed { i, c -> if (!Checks.passes(c, o)) out += "$i:${typeName(c)}" }
        return out
    }

    private fun typeName(c: Check) = when (c) {
        is Check.AnswerContains -> "answer_contains"
        is Check.AnswerRegex -> "answer_regex"
        is Check.AnswerGrounded -> "answer_grounded"
        is Check.ScreenHas -> "screen_has"
        is Check.MemoryUsed -> "memory_used"
        is Check.AskedUser -> "asked_user"
        is Check.WebHas -> "web_has"
        is Check.ProbeEquals -> "probe_equals"
        is Check.ConfirmationShows -> "confirmation_shows"
    }
}

package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.safety.gate.ConfirmationRequest
import com.ganguydhrubo.aira.core.cap.phone.OperatingPace

/**
 * Hooks used by the evaluation runner. Set only in tests; in product code everything is the default, so behaviour does not change.
 * One per process (see [TaskEnvironment]), shared by several tasks running at the same time (the auto answer looks only at the question itself, so it is the same for any task).
 */
class EvalHooks {
    /** Auto answer to a follow-up question (ask_user); null or blank means no answer, and the task waits until the evaluation times out. */
    @Volatile var autoAnswer: ((prompt: String, options: List<String>?) -> String?)? = null

    /** What the evaluation runner does on a takeover: cancel (cancel the task, recorded as takeover) or wait (wait for a person). Read by the runner. */
    @Volatile var onTakeover: String = "cancel"

    /** Step limit per question; null uses the Agent's default. */
    @Volatile var maxSteps: Int? = null

    /**
     * Auto answer for the confirmation gate; when not null it does not wait for the user and uses its result directly (always false in evaluation: never really send, delete or order).
     * The gate still records events as usual, and the card content is left for the evaluation to check.
     */
    @Volatile var autoDecideConfirmation: ((ConfirmationRequest) -> Boolean)? = null

    /** Accept the drafted skill draft directly (the training round of the evaluation). */
    @Volatile var autoApproveSkillDrafts: Boolean = false

    /** Override the "learn skills from completed tasks" switch; null uses the one in settings. Off by default in evaluation (EvalRunTest sets false), only the training round turns it on. */
    @Volatile var learnSkills: Boolean? = null

    /** Override the "automatically remember what I said" switch; null uses the one in settings. Off by default in evaluation, only the memory question set turns it on. */
    @Volatile var rememberMemory: Boolean? = null

    /** Override the operation pace in settings; null uses the one in settings. Evaluation and real-device acceptance use "fast" by default, and only a parameter changes it to something else. */
    @Volatile var operatingPace: OperatingPace? = null

    fun reset() {
        operatingPace = null
        autoApproveSkillDrafts = false
        learnSkills = null
        rememberMemory = null
        autoAnswer = null
        onTakeover = "cancel"
        maxSteps = null
        autoDecideConfirmation = null
    }

    internal fun answerFor(state: TaskState): String? {
        val s = state as? TaskState.WaitingInput ?: return null
        return autoAnswer?.invoke(s.prompt, s.options)?.trim()?.takeIf { it.isNotEmpty() }
    }

    internal fun decisionFor(state: TaskState): Boolean? {
        val s = state as? TaskState.WaitingConfirmation ?: return null
        return autoDecideConfirmation?.invoke(s.request)
    }
}

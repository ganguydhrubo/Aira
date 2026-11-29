package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.tool.Verb

/** A reminder the loop sends to the model: a source label and a body (wrapped into context by [ContextBuilder.notice]). */
internal data class Notice(val source: String, val text: String)

/** The snapshot the turn policy looks at: which step, and the step limit. */
internal data class TurnSnapshot(val step: Int, val maxSteps: Int)

/** The same rule as the base prompt: if the result wanted lacks a needed feature, item or value, it cannot be done; when only asked "is there", an App's search clearly saying there is none is the answer. */
internal val ANSWER_OR_FAILURE: String get() = Feedback["answer_or_failure"]

/** Why further operation is forbidden and only one last closing chance is given. */
internal enum class Closeout { StepLimit, Completed, NoNewData }

/**
 * Turn policy: whether to remind at the start of each step (a mid-way self-check), whether to remind or end when a reply is empty (or cut off by the output limit), how to remind when the check did not match,
 * what to say in the last round after steps run out, and which tools to give. Pure functions that look only at what is passed in.
 * A reply with no calls is itself the answer and is not handled here; only an empty reply is reminded, and only once.
 */
internal object TurnPolicy {
    /** A mid-way self-check: remind once when the steps used reach these shares, and give up honestly once everything has been tried. A task with very few steps is not reminded. */
    private val PROGRESS_CHECKS = listOf(0.5, 0.75)
    private const val PROGRESS_CHECK_MIN_STEPS = 10
    /** The last round after steps run out gives only the give-up tool, and the answer is written as text. */
    val FINAL_VERBS = setOf(Verb.EndNotDone)

    /** A reminder added before this step is sent to the model; null if none. */
    fun beforeStep(s: TurnSnapshot): Notice? {
        if (s.maxSteps < PROGRESS_CHECK_MIN_STEPS) return null
        val used = s.step - 1
        if (PROGRESS_CHECKS.none { (s.maxSteps * it).toInt() == used }) return null
        return Notice(Feedback["progress_source"],
            Feedback.format("progress_check", "used" to used, "max" to s.maxSteps, "answer_or_failure" to ANSWER_OR_FAILURE))
    }

    /**
     * The reply has neither calls nor text ([truncated]: the text was cut off by the output limit and is not a complete answer). [already] true means such a reply was just reminded once:
     * this time it is not reminded again, null is returned, and the task ends here.
     */
    fun afterEmpty(already: Boolean, truncated: Boolean): Notice? =
        if (already) null else Notice(Feedback["nudge_source"], Feedback[if (truncated) "truncated_reply" else "empty_reply"])

    /**
     * The reminder when the answer check did not match and it is sent back once: [gaps] are the places not found in the material read, [objections] are the reasons the check model judged it not done, said separately.
     */
    fun unconfirmed(gaps: List<String>, objections: List<String> = emptyList()): Notice {
        val findings = listOfNotNull(
            gaps.takeIf { it.isNotEmpty() }?.let { Feedback.format("unconfirmed_gaps", "items" to it.joinToString("\n") { g -> "- $g" }) },
            objections.takeIf { it.isNotEmpty() }?.let { Feedback.format("unconfirmed_objection", "reasons" to it.joinToString("\n") { o -> "- $o" }) },
        ).joinToString("\n")
        return Notice(Feedback["unconfirmed_source"], Feedback.format("unconfirmed_nudge", "findings" to findings))
    }

    /** The answer's text is not in the language of the user's sentence ([m] is the language families of both sides, see [ReplyLanguage]): sent back once to be rewritten whole in the user's language. */
    fun language(m: ReplyLanguage.Mismatch): Notice =
        Notice(Feedback["language_source"], Feedback.format("language_nudge", "answer" to m.answer.display, "user" to m.user.display))

    /** A call to [tool] leaked into the reply body (see [LeakedToolCall]): sent back once to call it again through the tool interface, or answer in text. */
    fun leakedToolCall(tool: String): Notice =
        Notice(Feedback["leaked_call_source"], Feedback.format("leaked_call_nudge", "tool" to tool))

    /** The user consented or answered ([what]) and then nothing was done before the answer is about to be handed over: remind once to do as told, or say clearly why not. */
    fun followUp(what: String): Notice = Notice(Feedback["followup_source"], Feedback.format("followup_nudge", "what" to what))

    /** The reminder before the last round after steps run out. */
    fun finalTurn(): Notice = Notice(Feedback["final_source"], Feedback["final_turn"])

    /** Closing after completion or consecutive no-new-data: no more operation tools are given, but the result can still be handed over or partial completion honestly reported. */
    fun closeout(reason: Closeout, progress: RunProgress.Task? = null): Notice {
        val confirmed = progress?.display?.takeIf { it.isNotBlank() }?.let { "\nLatest confirmed progress: $it" }.orEmpty()
        return when (reason) {
            Closeout.StepLimit -> finalTurn()
            Closeout.Completed -> Notice(Feedback["closeout_source"], Feedback.format("completed_closeout", "progress" to confirmed))
            Closeout.NoNewData -> Notice(Feedback["closeout_source"],
                Feedback.format("no_new_data_closeout", "count" to NewDataTracker.LIMIT, "progress" to confirmed))
        }
    }

    /** The tools given to the model in the last round: only give-up; if done, answer directly in text. */
    fun finalTools(specs: List<ToolSpec>, verbOf: (String) -> Verb?): List<ToolSpec> = specs.filter { verbOf(it.name) in FINAL_VERBS }
}

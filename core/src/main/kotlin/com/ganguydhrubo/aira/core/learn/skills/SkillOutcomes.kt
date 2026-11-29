package com.ganguydhrubo.aira.core.learn.skills

import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.LearnGate
import com.ganguydhrubo.aira.core.agent.RunOutcome
import com.ganguydhrubo.aira.core.agent.TaskState

@Suppress("EnumEntryName")
/**
 * [verified]: got done ([LearnGate]); a trial turns official on it (the stored name is kept, and old records are still read);
 * [unverified]: judged done but verification did not pass; [unreviewed]: no outcome was judged, which says nothing about whether the skill works, and it does not count when suspending.
 */
enum class SkillResult { verified, unverified, failed, verifier_rejected, unreviewed }

/**
 * The skill hint under the result card: "Aira learned a skill: ... · Look" ([draftId]),
 * "This skill has not been working lately, so it was suspended · Restore · Delete" ([suspended] is the skill name).
 */
data class SkillNote(val text: String, val draftId: String? = null, val suspended: String? = null)

/** The recent results of using a personal skill and automatic suspension (suspended when it does not work during a run). */
object SkillOutcomes {
    const val KEEP = 5
    private const val WINDOW = 3
    private const val BAD_IN_WINDOW = 2
    /** Result card and verification send-back: when following a skill and being sent back by verification, it is judged verifier_rejected. */
    const val VERIFIER_REJECTED_MARK = "Verification failed"

    /**
     * Appends a result and keeps only the latest [KEEP]; may turn to suspended by the rules.
     * Trial and official use the same suspension threshold: suspended only when "following it was sent back by verification" or "it failed several times among the last few".
     * One [SkillResult.failed] of a trial skill no longer suspends it directly - one failure may be a problem elsewhere in the task (steps used up, gave up),
     * which says nothing about the skill itself not working, and a wrong suspension would also pin "not done" on a skill that never ran (see #569).
     */
    fun record(s: PersonalSkill, r: SkillResult, followed: Boolean): PersonalSkill {
        val outcomes = (s.outcomes + r.name).takeLast(KEEP)
        val suspend = shouldSuspend(outcomes, followed && r == SkillResult.verifier_rejected)
        return s.copy(
            outcomes = outcomes,
            status = when {
                s.status == SkillStatus.trial && r == SkillResult.verified -> SkillStatus.active
                suspend -> SkillStatus.suspended
                else -> s.status
            },
        )
    }

    /** Among the last 3 (unchecked ones do not count), 2 are not verified, or following it was sent back by verification this time. */
    fun shouldSuspend(all: List<String>, lastFollowedRejected: Boolean): Boolean {
        val outcomes = all.filter { it != SkillResult.unreviewed.name }
        return lastFollowedRejected || outcomes.takeLast(WINDOW).count { it != SkillResult.verified.name } >= BAD_IN_WINDOW
    }

    /**
     * The result for a task outcome; cancelled is not recorded (null). [outcome] is the outcome judged after the answer was handed in ([RunOutcome]):
     * an answer honestly saying it was not done, or only partly done, counts as failed; one that was not judged says nothing about whether the skill works and counts as unreviewed;
     * done ones count as verified by [LearnGate] (also without a verification run), and ones where verification ran but did not pass count as unverified;
     * for failed ones, only giving up or running out of steps counts as failed; model errors, environment problems, stopped by operation protection, process interruption and token budget used up count as unreviewed.
     */
    fun resultOf(end: TaskState, outcome: RunOutcome): SkillResult? = when (end) {
        is TaskState.Succeeded -> when {
            outcome == RunOutcome.Partial || outcome == RunOutcome.NotPossible -> SkillResult.failed
            // Still not matching after one send-back: it was not done right following the skill either, the same as being sent back by verification before (whether judged or not)
            end.unconfirmed.isNotEmpty() -> SkillResult.verifier_rejected
            outcome == RunOutcome.Unknown -> SkillResult.unreviewed
            LearnGate.done(end, outcome) -> SkillResult.verified
            else -> SkillResult.unverified
        }
        is TaskState.Failed -> when {
            VERIFIER_REJECTED_MARK in end.reason -> SkillResult.verifier_rejected
            end.kind == FailKind.GaveUp || end.kind == FailKind.StepLimit -> SkillResult.failed
            // Model error, runtime environment problem, stopped by operation protection, process interruption, token budget or scheduled-run time used up: unrelated to whether following the skill works (#569)
            else -> SkillResult.unreviewed
        }
        else -> null
    }
}

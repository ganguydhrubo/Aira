package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.run.record.Redactor
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import com.ganguydhrubo.aira.core.safety.verify.AnswerSource
import com.ganguydhrubo.aira.core.safety.verify.AnswerSources
import com.ganguydhrubo.aira.core.safety.verify.Criteria
import com.ganguydhrubo.aira.core.safety.verify.Grounding
import com.ganguydhrubo.aira.core.safety.verify.Verdict
import com.ganguydhrubo.aira.core.safety.verify.Verification
import com.ganguydhrubo.aira.core.safety.verify.Verifier
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The task situation the check needs to see before the answer is handed over. */
internal data class ReviewFacts(
    /** This task called tools (one that did not is chat or common knowledge, with no material to check). */
    val acted: Boolean,
    /** Did something outward or irreversible (let such an action through, or handed a payment to the user). */
    val outward: Boolean,
    /** Nothing was re-read after the latest action that changed state: nobody has seen the result the answer talks about. */
    val unreadChange: Boolean,
)

/**
 * The check before the final answer is handed over. It goes by risk and does not send back and forth:
 * - This task called no tool at all (chat, common knowledge, things answerable within the conversation): not checked, counts as not checked.
 * - Literal check ([Grounding.check]): numbers, ids, dates, quotes and stated arithmetic (a operator b = c) in the answer must appear verbatim in the material read in this task.
 *   If the answer has such facts and all match, it counts as verified; if it has no such facts there is nothing literal to check, and it counts as not checked.
 * - If an outward or irreversible thing was done, nothing was re-read after the latest state-changing action, or the literal check has a mismatch, a check model is also requested ([Verifier]); only when it judges pass does it count as verified.
 * When the conclusion has mismatches ([Review.gaps], [Review.objections]) the loop sends it back to the model once; if that still fails, those places are marked unconfirmed and handed over (see AgentLoop).
 * The sources ([Review.sources]) are also found here by code ([AnswerSources]).
 */
internal class AnswerReview(
    private val tools: ToolDispatcher,
    private val verifier: Verifier?,
    private val emit: (RunEvent) -> Unit,
    private val now: () -> Long,
) {
    /** The product path only tidies the sources, and no longer starts another round of checking for the closing reply. */
    suspend fun sourcesOnly(goal: String, answer: String, media: Map<Int, List<Int>>): List<AnswerSource> =
        AnswerSources.of(tools.evidence(fresh = false).ledger, goal, answer, media)

    /**
     * [gaps] are the places in the answer that cannot be found in the material read, [objections] are the reasons the check model judged it not done; together they are [unconfirmed].
     * [reviewed] false means nothing was checked (nothing checkable, and no check model was requested); [verified] is true only when it was checked and all matched.
     * [note] is the reason the checker could not verify; [verdict] is the check model's conclusion (null if it was not requested).
     */
    class Review(
        val gaps: List<String> = emptyList(), val objections: List<String> = emptyList(), val sources: List<AnswerSource> = emptyList(),
        val reviewed: Boolean = true, val verified: Boolean = true, val note: String? = null, val verdict: Verdict? = null,
    ) {
        val unconfirmed: List<String> get() = (gaps + objections).distinct()
    }

    /** Check the answer [answer] given at step [step]. [media]: the screen picture id saved at each step; [verifying]: called first when the check model is to be requested (the UI shows "verifying"). */
    suspend fun review(
        goal: String, answer: String, step: Int, facts: ReviewFacts, earlierGoals: List<String>, media: Map<Int, List<Int>>, verifying: () -> Unit,
    ): Review {
        if (!facts.acted) return Review(reviewed = false, verified = false)
        val v = verifier
        // The literal check looks only at the ledger (the latest read is already in it) and does not re-read; only when the check model is to be requested is the current UI re-read
        val read = tools.evidence(fresh = false)
        val sources = AnswerSources.of(read.ledger, goal, answer, media)
        val g = Grounding.check(goal, answer, read.sources(read.ledger.forAnswer(goal, answer)), read.today)
        val gaps = g.unmatched.map { it.text }.distinct()
        val risky = facts.outward || facts.unreadChange
        emit(RunEvent.AnswerCheck(now(), step, g.claims.size, gaps.map(::detail), risky))
        val literalOk = gaps.isEmpty() && g.claims.isNotEmpty()
        if (!risky && gaps.isEmpty()) return Review(sources = sources, reviewed = literalOk, verified = literalOk)
        if (v == null) return Review(gaps = gaps, sources = sources, reviewed = literalOk || gaps.isNotEmpty(), verified = literalOk)
        verifying()
        val ev = tools.evidence(withImage = v.wantsImage)
        val r = v.verify(goal, Criteria.of(goal, facts.outward), answer, ev, earlierGoals)
        emit(RunEvent.Verifier(now(), r.verdict.wire, RunEvent.clip(Redactor.text(detailOf(r).toString())), step))
        return when (r.verdict) {
            Verdict.Pass -> Review(sources = sources, verdict = r.verdict)
            // The criteria are just the user's original words, and the unmet "criterion" is the original words themselves: what is made clear is the reason the checker gave
            Verdict.Fail -> Review(gaps = gaps, objections = listOf(r.reason).filter(String::isNotBlank), sources = sources, verified = false, verdict = r.verdict)
            Verdict.CannotVerify -> (gaps + r.notFound).distinct().let { missing ->
                Review(gaps = missing, sources = sources, verified = false, note = r.reason, verdict = r.verdict)
            }
        }
    }

    private fun detail(s: String) = RunEvent.clip(Redactor.text(s))

    private fun detailOf(v: Verification) = buildJsonObject {
        put("reason", v.reason)
        v.groundedBy?.let { put("groundedBy", it) }
        if (v.notFound.isNotEmpty()) put("notFound", JsonArray(v.notFound.map(::JsonPrimitive)))
        put("checks", JsonArray(v.checks.map { c ->
            buildJsonObject { put("criterion", c.criterion); put("status", c.status); c.quote?.let { put("quote", it) } }
        }))
    }
}

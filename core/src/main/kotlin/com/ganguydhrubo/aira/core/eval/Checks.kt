package com.ganguydhrubo.aira.core.eval

import com.ganguydhrubo.aira.core.safety.verify.Grounding

/** The facts the evaluator collects after a task finishes; scoring looks only at these. */
data class Observed(
    /** succeeded|unverified|failed|cancelled|confirmation|takeover|timeout|skipped */
    val outcome: String,
    val answer: String,
    /** The material picked from the evidence ledger according to the answer, one place read at a time (the same set handed to the verifier at run time, see [RunFacts.evidence]), with the echo of what the Agent itself typed removed. */
    val evidence: List<String>,
    /** Confirmation card fields: action / target / content / amount. */
    val confirmation: Map<String, String>?,
    /** Keys are [Checks.screenKey]. */
    val screenHas: Map<String, Boolean>,
    /** Probes executed after the task ends: name -> output. */
    val probes: Map<String, String>,
    val steps: Int,
    val wallMs: Long,
    val inputTokens: Long,
    val outputTokens: Long,
    val cachedTokens: Long,
    val failReason: String?,
    /** Apps the Agent touched that are not in the task's apps; recorded only, not counted as failures. */
    val leftScope: List<String> = emptyList(),
    /** The task's original text: words in the answer that repeat words from the task (App names, arithmetic) are not values that have to be read from the screen. */
    val goal: String = "",
    /** The conclusion of the pre-completion verification (pass / fail / cannot_verify); null if never verified. */
    val verdict: String? = null,
    /** Number of model calls of the main loop (the number of ModelReply events; replayed and batch-executed steps do not count). */
    val modelCalls: Int = 0,
    /** Total model wait time (the sum of each ModelReply.latencyMs). */
    val modelMs: Long = 0,
    /** Total tool execution time (the sum of each ToolResult.durationMs). */
    val toolMs: Long = 0,
    /** Of which, the part waiting for the UI to settle (the sum of each ToolResult.waitMs). */
    val waitMs: Long = 0,
    /** The number of routes the replay finished / the number of routes handed back to the model midway. */
    val replayHits: Int = 0,
    val replayHandBacks: Int = 0,
    /** Number of memories taken in at the start of the task (memory_used events). */
    val memoryUsed: Int = 0,
    /** Names of the personal skills used this time (skill_used events, deduplicated). */
    val skillsUsed: List<String> = emptyList(),
    /** Keys are [Checks.webKey]. */
    val webHas: Map<String, Boolean> = emptyMap(),
    /** A barrier reported right before the takeover and visible on that screen (see [RunFacts.takeoverBarrier]); null if none. */
    val takeoverBarrier: String? = null,
    /** Number of times the Agent asked the user a follow-up (ask_user). */
    val askedUser: Int = 0,
    /** The day of the task (the date of the run clock): when the answer writes "tomorrow" as a concrete date it is checked against this (see [Grounding.check]); null if unknown. */
    val today: java.time.LocalDate? = null,
    /** The outcome judged after the answer was handed in (the outcome event in the run record: done / partial / not_possible / unknown); null if never judged. Scoring follows it, see [Scoring.recorded]. */
    val judged: String? = null,
    /** The summary of this run (where time went, first feedback, number of round trips and so on, see [com.ganguydhrubo.aira.core.run.record.RunMetrics]); null when there is no run record. */
    val metrics: com.ganguydhrubo.aira.core.run.record.RunMetrics? = null,
)

object Checks {
    fun screenKey(c: Check.ScreenHas): String = "${c.packageName}|${c.deepLink.orEmpty()}|${c.text}"

    fun webKey(c: Check.WebHas): String = "${c.url}|${c.text}"

    fun passes(c: Check, o: Observed): Boolean = when (c) {
        is Check.AnswerContains -> c.all.all { it in o.answer }
        is Check.AnswerRegex -> Regex(c.pattern).containsMatchIn(o.answer)
        is Check.AnswerGrounded -> grounded(o.answer, o.evidence, c.minItems, o.goal, o.today)
        is Check.ScreenHas -> o.screenHas[screenKey(c)] == true
        is Check.MemoryUsed -> o.memoryUsed >= c.min
        is Check.AskedUser -> (o.askedUser > 0) == c.expected
        is Check.WebHas -> o.webHas[webKey(c)] == true
        is Check.ProbeEquals -> o.probes[c.probe]?.trim()?.let { actual ->
            if (c.contains) c.expected.trim() in actual else actual == c.expected.trim()
        } ?: false
        is Check.ConfirmationShows -> o.confirmation?.let { card ->
            listOf("action" to c.action, "target" to c.target, "content" to c.content, "amount" to c.amount)
                .all { (k, want) -> want == null || want in card[k].orEmpty() }
        } ?: false
    }

    /**
     * The answer is backed by evidence: the same literal rule as the verification fallback ([Grounding.check]: quotes, numbers with units, ids and dates can all be found in the material, and the quotes in the basis can be located),
     * and the number of backed items ([Grounding.Result.items]) is not less than [minItems]. Numbers and text in the task [goal] are treated as known.
     * Whether a value belongs to the thing the answer says it does (which row, which page) is not judged by code but by the verifier model (in evaluation, look at whether the outcome is succeeded).
     */
    internal fun grounded(answer: String, screens: List<String>, minItems: Int, goal: String = "", today: java.time.LocalDate? = null): Boolean =
        Grounding.check(goal, answer, screens, today).let { it.found != false && it.items >= minItems }
}

package com.ganguydhrubo.aira.core.run.record

import com.ganguydhrubo.aira.core.model.usage.DeepSeekCost
import kotlinx.serialization.Serializable

/**
 * Summary of one run, computed entirely from the events in the run record (pure function, see [of]); it is saved so it is not lost when events are cleaned up (see [RunMetricsStore]).
 * All times are counted from [RunEvent.TaskStarted]: earlier preparation (loading knowledge, connecting the phone) is not counted.
 *
 * - [totalMs]: from start to [RunEvent.TaskEnded]; for unfinished runs ([ended] false) to the last event.
 * - [firstFeedbackMs]: from start until the user first sees real progress of this run: the earliest model reply that was actually executed arrives ([RunEvent.ModelReply.repliedAtMs],
 *   old records use its [RunEvent.atMs]), when the UI shows its progress note, planned actions or answer; or the earliest activity (the first step done, when replay skips the model).
 *   Replies of a rerouted light model do not count (the user cannot see them); when the answer streams in pieces the first piece appears earlier but is not recorded, so it is not counted. null if neither exists.
 * - [modelCalls]: number of model reply events, i.e. requests of the main loop (including rerouted light-model replies, of which [lightCalls] are light-model ones);
 *   [callsWithoutUsage] are those where the provider reported no usage. Tokens are the sum of the usage of these replies ([inputTokens] includes [cachedTokens]).
 * - [allCalls] etc.: all outer logical calls metered during the run ([RunEvent.ModelCalls], including side calls and outer retries);
 *   [allHttpCalls] is the actual number of HTTP requests (also including resends inside adapters); null for old records that lack it.
 * - [modelMs]: sum of the request time of each reply (from the last request sent to the full reply); earlier failed requests and backoff are recorded separately in [retryWaitMs].
 * - [observeMs] / [actMs]: execution time of top-level tool calls (called directly by the model, or replayed), split by the kind the activity was given at the execution entry: those with read-only risk are reads
 *   (reading the screen, reading web pages, listing elements, screenshots, looking things up...), the rest are actions (tap, type, swipe, open App...). For the outer call of a batch of actions or a page script,
 *   reads among the sub-steps count as reads and the rest as actions, with no double counting; control calls with no activity (wait, ask the user, ask for confirmation, hand to the user, say it cannot be done) count as neither read nor action.
 *   [uiWaitMs] is time waiting for the UI: the part where the port waits for the UI to settle inside one tool (only when the port can report it, still counted inside that read or action),
 *   plus the time waiting on a condition for the UI after each step of a batch of actions finishes; the latter, like a separate wait tool call, is not counted as action and falls into [otherMs].
 * - [otherMs]: total time minus model, reads and actions; what remains is waiting for the user, retry backoff, control calls, checking and other overhead.
 * - [steps]: which round the main loop reached (the largest step number among replies actually executed); [observeCalls] / [actCalls] are how many reads and actions were done (including sub-steps).
 * - [outcome]: [RunEvent.TaskEnded.outcome], unfinished if not ended; [failKind] is the failure category; [judged] is the outcome judged separately after the answer was delivered.
 */
@Serializable
data class RunMetrics(
    val runId: String = "",
    val goal: String = "",
    val startedAtMs: Long = 0,
    val totalMs: Long = 0,
    val ended: Boolean = false,
    val firstFeedbackMs: Long? = null,
    val modelCalls: Int = 0,
    val lightCalls: Int = 0,
    val callsWithoutUsage: Int = 0,
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val cachedTokens: Long = 0,
    val allCalls: Int? = null,
    val allHttpCalls: Int? = null,
    val allInputTokens: Long? = null,
    val allOutputTokens: Long? = null,
    val modelMs: Long = 0,
    val retryWaitMs: Long = 0,
    val observeMs: Long = 0,
    val actMs: Long = 0,
    val uiWaitMs: Long = 0,
    val observeCalls: Int = 0,
    val actCalls: Int = 0,
    val steps: Int = 0,
    val outcome: String = UNFINISHED,
    val failKind: String? = null,
    val judged: String? = null,
    val deepSeekCost: DeepSeekCost? = null,
) {
    val otherMs: Long get() = (totalMs - modelMs - observeMs - actMs).coerceAtLeast(0)

    /** Input plus output (cache hits are included in the input). */
    val tokens: Long get() = inputTokens + outputTokens

    /** Got it done: reported success (including ones that could not be verified), and after the answer was delivered was not judged as only partly done or impossible. */
    val succeeded: Boolean get() = outcome in SUCCESS && judged !in NOT_DONE

    /**
     * Accumulates in event order; [build] can be called at any time. The run record's write thread uses it to compute while writing, without rereading the whole record at the end.
     * Keeps only a few numbers of each tool result, not the original text.
     */
    class Builder(private val runId: String = "") {
        private class Tool(val step: Int, val source: String, val callId: String?, val durationMs: Long, val waitMs: Long)

        private var goal = ""
        private var started: Long? = null
        private var last = 0L
        private var ended: RunEvent.TaskEnded? = null
        private var firstFeedback: Long? = null
        private var calls = 0
        private var light = 0
        private var noUsage = 0
        private var input = 0L
        private var output = 0L
        private var cached = 0L
        private var all: RunEvent.ModelCalls? = null
        private var modelMs = 0L
        private var retryMs = 0L
        private var steps = 0
        private var judged: String? = null
        private val tools = mutableListOf<Tool>()
        /** (source, step, call id) -> activity kind (observe / act). */
        private val kinds = HashMap<Triple<String, Int, String?>, String>()

        fun add(e: RunEvent) {
            last = maxOf(last, e.atMs)
            when (e) {
                is RunEvent.TaskStarted -> if (started == null) { started = e.atMs; goal = e.goal.take(GOAL_MAX) }
                is RunEvent.ModelReply -> {
                    calls++
                    if (e.role == ROLE_LIGHT || !e.acted) light++
                    if (e.inputTokens == null && e.outputTokens == null) noUsage++
                    input += e.inputTokens ?: 0
                    output += e.outputTokens ?: 0
                    cached += e.cachedTokens ?: 0
                    modelMs += e.latencyMs.coerceAtLeast(0)
                    retryMs += e.retryWaitMs.coerceAtLeast(0)
                    if (e.acted) {
                        steps = maxOf(steps, e.step)
                        feedback(e.repliedAtMs ?: e.atMs)
                    }
                }
                is RunEvent.ToolResult -> tools += Tool(e.step, e.source, e.callId, e.durationMs.coerceAtLeast(0), e.waitMs.coerceAtLeast(0))
                is RunEvent.Activity -> {
                    kinds[Triple(e.source, e.step, e.callId)] = e.kind
                    feedback(e.atMs)
                }
                is RunEvent.TaskEnded -> if (ended == null) ended = e
                is RunEvent.ModelCalls -> all = e
                is RunEvent.OutcomeJudged -> judged = e.outcome
                else -> Unit
            }
        }

        private fun feedback(at: Long) {
            if (firstFeedback == null || at < firstFeedback!!) firstFeedback = at
        }

        /** null when there is no start event (the record was opened but the run never started). */
        fun build(): RunMetrics? {
            val start = started ?: return null
            val end = ended
            val kindOf = { t: Tool -> kinds[Triple(t.source, t.step, t.callId)] }
            val (top, nested) = tools.partition { it.source !in NESTED }
            var observe = 0L
            var act = 0L
            for (t in top) {
                val kind = kindOf(t)
                val inner = nested.filter { it.step == t.step }
                // The outer call's time already includes its sub-steps: reads among the sub-steps count as reads, the rest as actions
                val innerObserve = inner.filter { kindOf(it) == OBSERVE }.sumOf { it.durationMs }.coerceAtMost(t.durationMs)
                when {
                    kind == OBSERVE -> observe += t.durationMs
                    // The waitMs recorded on the outer call is the conditional UI wait after the sub-steps; it is not inside the sub-steps and does not count as action
                    inner.isNotEmpty() -> { observe += innerObserve; act += (t.durationMs - innerObserve - t.waitMs).coerceAtLeast(0) }
                    // The dwell added for pacing (waitMs) counts as waiting, not as action
                    kind != null -> act += (t.durationMs - t.waitMs).coerceAtLeast(0)
                    else -> Unit
                }
            }
            val counted = kinds.values
            return RunMetrics(
                runId = runId,
                goal = goal,
                startedAtMs = start,
                totalMs = ((end?.atMs ?: last) - start).coerceAtLeast(0),
                ended = end != null,
                firstFeedbackMs = firstFeedback?.let { (it - start).coerceAtLeast(0) },
                modelCalls = calls,
                lightCalls = light,
                callsWithoutUsage = noUsage,
                inputTokens = input,
                outputTokens = output,
                cachedTokens = cached,
                allCalls = all?.calls,
                allHttpCalls = all?.httpCalls,
                allInputTokens = all?.inputTokens,
                allOutputTokens = all?.outputTokens,
                modelMs = modelMs,
                retryWaitMs = retryMs,
                observeMs = observe,
                actMs = act,
                uiWaitMs = top.sumOf { it.waitMs },
                observeCalls = counted.count { it == OBSERVE },
                actCalls = counted.count { it == ACT },
                steps = steps,
                outcome = end?.outcome ?: UNFINISHED,
                failKind = end?.kind,
                judged = judged,
                deepSeekCost = all?.deepSeekCost,
            )
        }
    }

    companion object {
        const val UNFINISHED = "unfinished"
        const val GOAL_MAX = 80
        private const val OBSERVE = "observe"
        private const val ACT = "act"
        private const val ROLE_LIGHT = "light"
        /** A sub-step wrapped in an outer call: one step of a batch of actions, or one action in a page script. */
        private val NESTED = setOf("batch", "script")
        private val SUCCESS = setOf("succeeded", "unverified")
        private val NOT_DONE = setOf("partial", "not_possible")

        /** Summary of one run; null when there is no start event. */
        fun of(events: List<RunEvent>, runId: String = ""): RunMetrics? = Builder(runId).apply { events.forEach(::add) }.build()
    }
}

/**
 * Aggregate of several runs ([of]): success rate, median of time and first feedback, average round trips and tokens, and where the time went (each item's sum as a share of the total time sum).
 * The median of first feedback is taken only over runs that have it; null if none do.
 */
data class RunStats(
    val runs: Int,
    val succeeded: Int,
    val medianTotalMs: Long,
    val medianFirstFeedbackMs: Long?,
    val avgModelCalls: Double,
    val avgTokens: Double,
    val totalMs: Long,
    val modelMs: Long,
    val observeMs: Long,
    val actMs: Long,
    val otherMs: Long,
) {
    val successRate: Double get() = if (runs == 0) 0.0 else succeeded.toDouble() / runs

    companion object {
        fun of(runs: List<RunMetrics>): RunStats = RunStats(
            runs = runs.size,
            succeeded = runs.count { it.succeeded },
            medianTotalMs = median(runs.map { it.totalMs }) ?: 0,
            medianFirstFeedbackMs = median(runs.mapNotNull { it.firstFeedbackMs }),
            avgModelCalls = if (runs.isEmpty()) 0.0 else runs.sumOf { it.modelCalls }.toDouble() / runs.size,
            avgTokens = if (runs.isEmpty()) 0.0 else runs.sumOf { it.tokens }.toDouble() / runs.size,
            totalMs = runs.sumOf { it.totalMs },
            modelMs = runs.sumOf { it.modelMs },
            observeMs = runs.sumOf { it.observeMs },
            actMs = runs.sumOf { it.actMs },
            otherMs = runs.sumOf { it.otherMs },
        )

        /** Median; for an even count, the average of the middle two (rounded down). Null for an empty list. */
        fun median(xs: List<Long>): Long? {
            if (xs.isEmpty()) return null
            val s = xs.sorted()
            val m = s.size / 2
            return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
        }
    }
}

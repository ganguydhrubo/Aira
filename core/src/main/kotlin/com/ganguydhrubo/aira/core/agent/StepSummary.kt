package com.ganguydhrubo.aira.core.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The structured summary of folded steps: goal / confirmed facts / progress / next step. Each fold updates the previous one ([next]).
 * The content is taken deterministically from the task's original words, tool results and what the model itself said, with no extra model call: the summary is recomputed at every compaction,
 * and calling a model costs another round trip, and the same history may also give a different summary, which makes the request prefix unstable.
 * Each section has a cap (each kind of fact [MAX_FACT_VALUES] values, progress [MAX_PROGRESS] lines, earlier outcomes [MAX_EARLIER_KINDS] kinds, each item cut to [CLIP] characters),
 * so the summary does not grow without bound however many steps there are.
 */
data class StepSummary(
    val goal: String,
    /** Fact kind -> values (de-duplicated, newer last). */
    val facts: Map<String, List<String>> = emptyMap(),
    val progress: List<String> = emptyList(),
    /** Earlier steps merged into counts: outcome -> number of steps. */
    val earlier: Map<String, Int> = emptyMap(),
    /** The plan the model last stated within the folded segment. */
    val intent: String? = null,
) {
    /** Fold in one round: [line] is this step's progress line (ending with "-> outcome"), [results] are this round's successful tool results, and [said] is what the model said this round. */
    fun next(line: String, results: List<JsonObject>, said: String?): StepSummary {
        val f = facts.toMutableMap()
        for (r in results) for ((key, kind) in FACT_KEYS) {
            val v = (r[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            f[kind] = ((f[kind].orEmpty() - clip(v)) + clip(v)).takeLast(MAX_FACT_VALUES)
        }
        var p = progress + line
        var e = earlier
        while (p.size > MAX_PROGRESS) {
            val kind = p.first().substringAfterLast("→ ").trim()
            // New outcomes beyond the kind cap are all merged into OTHER, and OTHER itself also takes a slot: leave room for it first, or there would be a 6th kind
            val outcome = when {
                kind in e -> kind
                e.size + 1 < MAX_EARLIER_KINDS -> kind
                OTHER in e && e.size < MAX_EARLIER_KINDS -> kind
                else -> OTHER
            }
            e = e + (outcome to (e[outcome] ?: 0) + 1)
            p = p.drop(1)
        }
        return StepSummary(goal, f, p, e, said?.let(::clip)?.takeIf { it.isNotEmpty() } ?: intent)
    }

    fun render(header: String): String = buildString {
        appendLine(header)
        appendLine("Only the latest user message is the current task, and the tools are still available; earlier user messages are for reference only.")
        appendLine("Goal: $goal")
        appendLine("Confirmed facts:")
        if (facts.isEmpty()) appendLine("- (none yet)")
        FACT_KEYS.values.forEach { kind -> facts[kind]?.let { appendLine("- $kind: ${it.joinToString(", ")}") } }
        appendLine("Progress:")
        if (earlier.isNotEmpty()) appendLine("- ${earlier.values.sum()} earlier steps: " + earlier.entries.joinToString(", ") { "${it.key} ${it.value}" })
        progress.forEach { appendLine("- $it") }
        append("Next: continue from the most recent steps kept below")
        intent?.let { append(" (last stated plan before folding: $it)") }
    }

    private companion object {
        /** Short fields in a result that can be recorded as facts -> fact kind. */
        val FACT_KEYS = linkedMapOf("currentApp" to "apps visited", "url" to "pages opened", "path" to "files read or written")
        const val MAX_FACT_VALUES = 4
        const val MAX_PROGRESS = 15
        const val MAX_EARLIER_KINDS = 5
        const val OTHER = "other"
        const val CLIP = 100

        fun clip(s: String): String {
            val one = s.replace('\n', ' ').trim()
            return if (one.length <= CLIP) one else one.take(CLIP) + "…"
        }
    }
}

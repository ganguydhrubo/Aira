package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.safety.guard.GuardVerdict
import com.ganguydhrubo.aira.core.safety.guard.Severity
import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.tool.Verb
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Stuck-reminder accounting: how many times the guard reported "stuck" reminders; how many times each piece of text was successfully typed in each place (App or site). */
internal data class StuckState(val warnings: Int = 0, val typed: Map<String, Int> = emptyMap())

/**
 * The facts one action (a single step, or one sub-step in a batch) hands to the stuck reminder: the guard's verdict (action + target repeated, screen unchanged after acting, repeated reading when the page has not changed),
 * the plaintext of this successful input ([StuckAdvice.typedText], null if not an input or a password field), and where it was at the time.
 */
internal data class StuckInput(val verdicts: List<GuardVerdict>, val typed: String?, val place: String?, val progressed: Boolean = false)

/**
 * The advice given to the model when stuck (put into the advice field of the tool result): from the second stuck reminder on, advise giving up honestly once everything has been tried;
 * when the same text is typed again in the same place (searching the same few things repeatedly with changed words, which the guard's window cannot see), say how many times it has been typed already.
 * A single step and a sub-step in a batch go through the same logic. Pure function.
 */
internal object StuckAdvice {
    private val STUCK_CODES = setOf("no_progress", "no_new_state", "read_loop")

    /** Returns the accounting afterwards and the advice to give (null if none). */
    fun next(s: StuckState, input: StuckInput): Pair<StuckState, String?> {
        val warnings = (if (input.progressed) 0 else s.warnings) + input.verdicts.count { it.severity == Severity.Warn && it.code in STUCK_CODES }
        var typed = if (input.progressed) emptyMap() else s.typed
        // Counted by "current place + text": searching the same word in another App does not count as a repeat
        val again = input.typed?.let { t ->
            val key = "${input.place}\u0000$t"
            val n = (typed[key] ?: 0) + 1
            typed = typed + (key to n)
            if (n >= 2 && input.verdicts.any { it.code in STUCK_CODES })
                Feedback.format("repeated_input_advice", "text" to t, "times" to n, "answer_or_failure" to ANSWER_OR_FAILURE) else null
        }
        val advice = if (warnings >= 2 && input.verdicts.any { it.code in STUCK_CODES })
            Feedback.format("give_up_advice", "answer_or_failure" to ANSWER_OR_FAILURE) else again
        return StuckState(warnings, typed) to advice
    }

    /**
     * The text of this successful input (leading and trailing whitespace removed, empty does not count); null when it is not an input, did not succeed, or the port did not explicitly say "not a password field":
     * the hint carries the original text, and the tool result goes into the run record.
     */
    fun typedText(verb: Verb?, args: JsonObject, content: JsonObject?): String? {
        if (verb != Verb.TypeText || content?.get("ok") != JsonPrimitive(true) || content["secret"] != JsonPrimitive(false)) return null
        return (args["text"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }
}

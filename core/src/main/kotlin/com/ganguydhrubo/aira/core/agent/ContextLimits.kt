package com.ganguydhrubo.aira.core.agent

/**
 * The lines on one model's context window. All counted by the **whole request** (system prompt + tool definitions + messages, on the same basis as the input tokens the provider reports),
 * the fixed overhead is not deducted here, and is counted in by the measuring side ([UsageMeter]), only once. The trigger point is worked out in only one place, [of].
 *
 * - [usable]: the window minus the reserve for output (at most [MAX_OUTPUT_RESERVE], and for a small window a quarter of the window).
 * - [margin]: the room between the trigger point and [usable] (at most [MARGIN_TOKENS], and for a small window a quarter of [usable]); it is also the hysteresis after compaction,
 *   after compaction it must grow by at least this much before compacting again, so it does not compact every step.
 * - [trigger]: when the current request exceeds it, compact once. Not below the window's [MIN_TRIGGER_SHARE], not above [usable].
 * - [target]: one compaction compresses the whole request to below it ([AFTER_COMPACTION] of [usable], and at least one [margin] lower than the trigger point).
 */
class ContextLimits private constructor(
    val window: Int, val usable: Int, val trigger: Int, val margin: Int, val target: Int,
    val minTrigger: Int,
) {
    companion object {
        /** The upper limit of tokens reserved for model output. */
        const val MAX_OUTPUT_RESERVE = 20_000
        /** The upper limit of room left between the trigger point and the usable window. */
        const val MARGIN_TOKENS = 13_000
        /** One compaction compresses to below this share of the usable window. */
        const val AFTER_COMPACTION = 0.5
        /** The lower limit of the trigger point (as a share of the window): even with another trigger point given, it never goes so low that it compacts right at the start. */
        const val MIN_TRIGGER_SHARE = 0.5

        /**
         * [window]: the model's context length. [triggerOverride]: a trigger point given per model (tokens of the whole request); limited between the lower limit and [usable].
         */
        fun of(window: Int, triggerOverride: Int? = null): ContextLimits {
            val w = window.coerceAtLeast(0)
            val usable = w - minOf(MAX_OUTPUT_RESERVE, w / 4)
            val margin = minOf(MARGIN_TOKENS, usable / 4)
            val floor = minOf((w * MIN_TRIGGER_SHARE).toInt(), usable)
            val trigger = (triggerOverride ?: (usable - margin)).coerceIn(floor, usable)
            val target = minOf((usable * AFTER_COMPACTION).toInt(), trigger - margin).coerceAtLeast(0)
            return ContextLimits(w, usable, trigger, margin, target, floor)
        }
    }
}

package com.ganguydhrubo.aira.core.agent

/**
 * Compaction accounting for one model: whether this task has switched to hard compression (the model reported too long), how many steps were folded the last time it was sent, and at what intensity.
 * One per model, and the light model's compaction does not drag down the main model.
 */
internal data class CompactionState(val aggressive: Boolean = false, val lastFolded: Int = 0, val lastAggressive: Boolean = false)

/** When to compact: when to record a compaction event, and whether to compress harder before resending when the context is too long. Pure functions. */
internal object CompactionPolicy {
    /** This send folded [folded] steps. Returns the accounting after it, and whether to record a compaction event (only when the folded steps or the intensity changed). */
    fun sent(s: CompactionState, folded: Int): Pair<CompactionState, Boolean> {
        val report = folded > 0 && (folded != s.lastFolded || s.aggressive != s.lastAggressive)
        return s.copy(lastFolded = folded, lastAggressive = s.aggressive) to report
    }

    /**
     * The model reported the context too long. Resend only once per overflow: when [retried] is true (this call was already resent for being too long) do not send again;
     * otherwise [shrinks] compresses hard once more from the full history, and resends only if it comes out smaller than what was just sent (also counts if the history grew again after the last hard compression). It is always hard compression afterwards.
     */
    fun overflow(s: CompactionState, retried: Boolean, shrinks: () -> Boolean): Pair<CompactionState, Boolean> =
        s.copy(aggressive = true) to (!retried && shrinks())
}

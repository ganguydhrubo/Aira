package com.ganguydhrubo.aira.core.run.record

/**
 * Tokens used by all turns of one conversation together, computed from each turn's run summary ([RunMetrics]), on the same basis as the top line of "View process"
 * ([RunMetrics.tokens]: input plus output reported by the main loop on each reply).
 *
 * [missing] counts turns that are not fully counted: summary not written yet, too old and cleaned up (only the latest [RunMetricsStore.DEFAULT_KEEP] are kept),
 * or some replies had no usage reported by the provider; the UI then says "at least" and does not estimate.
 */
data class ConversationTokens(val tokens: Long, val turns: Int, val missing: Int) {
    val partial: Boolean get() = missing > 0

    companion object {
        /** Tokens of one turn; null when there is no summary or none was reported (all 0), so the UI does not write "0 tokens". */
        fun turn(m: RunMetrics?, includeSideCalls: Boolean = false): Long? {
            m ?: return null
            val input = m.allInputTokens
            val output = m.allOutputTokens
            val tokens = if (includeSideCalls && input != null && output != null) input + output else m.tokens
            return tokens.takeIf { it > 0 }
        }

        /** [runIds] are the finished turns of this conversation (each counted once); null when there are none, so the UI shows nothing. */
        fun of(runIds: List<String>, metrics: Map<String, RunMetrics>): ConversationTokens? {
            val ids = runIds.distinct()
            var sum = 0L
            var missing = 0
            for (id in ids) {
                val m = metrics[id]
                if (m == null) { missing++; continue }
                sum += m.tokens
                if (m.callsWithoutUsage > 0) missing++
            }
            if (sum <= 0) return null
            return ConversationTokens(sum, ids.size, missing)
        }
    }
}

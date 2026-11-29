package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.net.ProxyFailure
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.ModelErrors
import kotlin.random.Random

/**
 * Whether a model call that meets a transient fault should be tried again, and how long to wait. Transient faults: rate limit (429), server error (5xx), cannot connect / connection dropped / timeout,
 * a streamed reply whose connection broke before it finished (the reply is then not yet in history and no tool was executed, so resending is safe).
 * Other errors (key, quota, model name, content refused, other 4xx, unparseable) are the same on retry, so they are not retried; a too-long context is handled by compaction.
 * A rate limit that carries Retry-After is waited out as told (with a cap); others use exponential backoff plus jitter, and each call is retried at most [maxRetries] times.
 * The total time spent waiting for retries in one task has a cap [taskWaitBudgetMs] (default 5 minutes, only a safety net): once used up, a further error is handed out directly with no more waiting.
 * Pure function: jitter is given by [jitter] (0..1), and replaced with a fixed value in tests.
 */
class RetryPolicy(
    val maxRetries: Int = 3,
    private val baseMs: Long = 1_000,
    private val maxBackoffMs: Long = 8_000,
    private val retryAfterCapMs: Long = 30_000,
    /** The cap on the sum of all retry waits in one task. */
    val taskWaitBudgetMs: Long = 5 * 60_000,
    private val jitter: () -> Double = { Random.nextDouble() },
) {
    init {
        require(maxRetries >= 0 && baseMs > 0 && maxBackoffMs >= baseMs && retryAfterCapMs >= MIN_RETRY_AFTER_MS && taskWaitBudgetMs >= 0)
    }

    /**
     * This call has already been retried [retriesSoFar] times and met [e] again, and this task has already waited [waitedInTaskMs] for retries: returns the milliseconds to wait before trying again;
     * null when it should not be tried again (not a transient fault, the count is reached, or waiting this time would exceed the task's wait cap).
     * [maxRetries] can be lowered temporarily within this one call (when a group has a next member, the same member is tried only once).
     */
    fun delayFor(e: Throwable, retriesSoFar: Int, waitedInTaskMs: Long = 0, maxRetries: Int = this.maxRetries): Long? {
        if (retriesSoFar >= maxRetries || !transient(e)) return null
        val wait = (e as? ModelError.RateLimited)?.retryAfterMs?.coerceIn(MIN_RETRY_AFTER_MS, retryAfterCapMs) ?: run {
            val ceiling = minOf(maxBackoffMs, baseMs shl minOf(retriesSoFar, 20))
            // Half fixed, half random: several tasks that errored at the same time will not hit again at the same moment
            ceiling / 2 + (ceiling / 2 * jitter().coerceIn(0.0, 1.0)).toLong()
        }
        return wait.takeIf { waitedInTaskMs + it <= taskWaitBudgetMs }
    }

    companion object {
        private const val MIN_RETRY_AFTER_MS = 1_000L

        /** No retry: hand out the error (when the light model errors, this step goes straight to asking the main model). */
        val NONE = RetryPolicy(maxRetries = 0)

        /** A transient fault, where sending the same request again after a while may work. */
        fun transient(e: Throwable): Boolean = ModelErrors.transient(e)

        /** The name of this fault in the run record. */
        fun label(e: Throwable): String = when (e) {
            is ModelError.RateLimited -> "rate_limited"
            is ModelError.Network -> "network"
            is ModelError.StreamCut -> "stream_cut"
            is ModelError.Server -> "server_${e.status}"
            is ModelError.Proxy -> if (e.failure == ProxyFailure.Unreachable) "proxy_unreachable" else "proxy_auth"
            else -> e::class.simpleName.orEmpty()
        }
    }
}

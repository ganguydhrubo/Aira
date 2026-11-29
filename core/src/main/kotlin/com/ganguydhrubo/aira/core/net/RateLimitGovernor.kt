package com.ganguydhrubo.aira.core.net

import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-wide shared "rate-limit degradation": zero overhead normally; only on hitting HTTP 429 do later requests wait out a cooldown window, and a success restores full speed.
 * It upgrades "per-request backoff, give up after a few tries" to "all tasks and sub-agents wait for the rate-limit window together".
 *
 * Each key stores an absolute deadline on the monotonic clock. When a task is cancelled the deadline still expires naturally, so a later task does not inherit an already-expired cooldown.
 * Several tasks each wait for the same deadline, approximating a shared cooldown, so concurrent tasks do not collectively hammer the provider.
 *
 * [providerKey] is first approximated by the model name: different models of the same provider each have their own cooldown (conservative). To isolate precisely by provider,
 * the provider identity would have to be passed all the way in, which the first version does not do.
 */
internal object RateLimitGovernor {
    private class State {
        @Volatile var cooldownUntilMs = 0L
        @Volatile var consecutive429 = 0
    }

    private val states = ConcurrentHashMap<String, State>()
    private val systemMonotonicMs: () -> Long = { System.nanoTime() / 1_000_000L }
    @Volatile private var nowMs: () -> Long = systemMonotonicMs

    /** Called before sending a request: waits only until the current absolute deadline, and resets it after it expires; returns at once when not cooling down (zero overhead). */
    suspend fun awaitClear(providerKey: String) {
        val s = states[providerKey] ?: return
        while (true) {
            val until = s.cooldownUntilMs
            val wait = until - nowMs()
            if (wait <= 0) {
                s.cooldownUntilMs = 0
                return
            }
            delay(wait)
            // A normal delay waits until the deadline. Reset only when no concurrent extension of the cooldown happened, so a later deadline just written by another coroutine is not overwritten.
            if (s.cooldownUntilMs == until) {
                s.cooldownUntilMs = 0
                return
            }
        }
    }

    /** Hit 429: record an absolute cooldown deadline and return this time's wait (ms). With Retry-After it follows that (capped at [RETRY_AFTER_CAP], and the backoff chain resets to zero); without it, exponential backoff by consecutive 429s. */
    fun reportRateLimited(providerKey: String, retryAfterMs: Long?): Long {
        val s = states.computeIfAbsent(providerKey) { State() }
        val wait = if (retryAfterMs != null) {
            s.consecutive429 = 0
            retryAfterMs.coerceIn(MIN_RETRY_AFTER_MS, RETRY_AFTER_CAP)
        } else {
            val n = s.consecutive429 + 1
            s.consecutive429 = n
            backoff(n)
        }
        s.cooldownUntilMs = nowMs() + wait
        return wait
    }

    /** Success (2xx): clear the cooldown, reset consecutive 429s to zero, and return to full speed. */
    fun reportSuccess(providerKey: String) {
        states[providerKey]?.let {
            it.cooldownUntilMs = 0
            it.consecutive429 = 0
        }
    }

    /** For tests: clear all cooldown state, and a monotonic clock can be injected. */
    internal fun reset(clock: () -> Long = systemMonotonicMs) {
        states.clear()
        nowMs = clock
    }

    /** Backoff when there is no Retry-After: 1s -> 2s -> 4s -> 8s -> 16s -> 32s, and beyond that cut off by [MAX_BACKOFF_MS]. */
    private fun backoff(n: Int): Long {
        var ms = BASE_BACKOFF_MS
        repeat(minOf(n - 1, 6)) { ms *= 2 }
        return minOf(ms, MAX_BACKOFF_MS)
    }

    private const val MIN_RETRY_AFTER_MS = 1_000L
    private const val RETRY_AFTER_CAP = 30_000L
    private const val BASE_BACKOFF_MS = 1_000L
    private const val MAX_BACKOFF_MS = 60_000L
}

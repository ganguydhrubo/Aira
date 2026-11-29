package com.ganguydhrubo.aira.core.model.usage

import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.Usage
import com.ganguydhrubo.aira.core.run.record.RunEvent
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * The total of metered model calls and actual HTTP requests within one run. The run puts it into its own coroutine context, and each time a call of a model wrapped by [metered] ends it adds one entry,
 * so side calls outside the main loop (intent, checking, image reading, compression...) and every failed retry all count under this run;
 * compatible resends inside an adapter increase the number of actual requests but not the number of logical calls. Calls not in this context (outcome judgement after handing out the answer, memory extraction) do not count,
 * and the token usage page records them all the same. It is added in memory only, and is thread-safe.
 */
class RunUsageTally(val tokenBudget: Long? = null, val deepSeekCost: DeepSeekRunCost? = null) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RunUsageTally>

    init { require(tokenBudget == null || tokenBudget > 0) }

    private val logicalCalls = AtomicInteger()
    private val calls = AtomicInteger()
    private val unreported = AtomicInteger()
    private val httpUnreported = AtomicInteger()
    private val input = AtomicLong()
    private val output = AtomicLong()
    private val cached = AtomicLong()

    /** Records one logical call and its [httpAttempts] actual requests; only the [usage] of a final successful reply can record tokens. */
    fun add(usage: Usage?, httpAttempts: Int) {
        logicalCalls.incrementAndGet()
        if (usage == null) unreported.incrementAndGet()
        val attempts = httpAttempts.coerceAtLeast(0)
        calls.addAndGet(attempts)
        httpUnreported.addAndGet((attempts - if (usage == null) 0 else 1).coerceAtLeast(0))
        if (usage == null) return
        input.addAndGet(usage.inputTokens.toLong())
        output.addAndGet(usage.outputTokens.toLong())
        cached.addAndGet(usage.cachedInputTokens.toLong())
    }

    /** Reported input plus output; cache hits are already included in the input and must not be added again. */
    fun totalTokens(): Long = input.get() + output.get()

    /** Called before the next actual request; once the budget is reached, wrap-up, retries or side calls must not keep consuming. */
    fun checkBudget() {
        val limit = tokenBudget ?: return
        val used = totalTokens()
        if (used >= limit) throw ModelError.TaskBudgetExceeded(limit, used)
    }

    /** The total at this moment, as one [RunEvent.ModelCalls] in the run record. */
    fun event(atMs: Long, cost: DeepSeekCost? = null) = RunEvent.ModelCalls(
        atMs, logicalCalls.get(), unreported.get(), input.get(), output.get(), cached.get(), calls.get(), httpUnreported.get(), deepSeekCost = cost,
    )
}

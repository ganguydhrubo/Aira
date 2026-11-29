package com.ganguydhrubo.aira.core.model.usage

import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * The number of inference requests actually handed to the HTTP client within one logical model call.
 * The adapter's internal compatible retries and the outer retries all pass the same counting point; it exists only in the coroutine context of the current call and does not accumulate across calls.
 */
internal class ModelHttpAttempts(
    /** Called before the second and later requests of the same logical call are sent (parameter: how many this call has already sent); if it throws, nothing is sent. */
    private val beforeRetry: ((started: Int) -> Unit)? = null,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ModelHttpAttempts>

    private val count = AtomicInteger()
    val started: Int get() = count.get()

    fun start() {
        count.get().let { if (it > 0) beforeRetry?.invoke(it) }
        count.incrementAndGet()
    }
}

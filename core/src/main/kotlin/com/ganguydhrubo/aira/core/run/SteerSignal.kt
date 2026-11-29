package com.ganguydhrubo.aira.core.run

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Signal that "a user interjection has not yet been handed to the model" in this run ([RunInbox] provides it), held in the run's coroutine context.
 * Calls that lose nothing when cancelled (pure waiting, pauses and gaps before actions, asking only the vision model) are wrapped with [waitOrSteer] and end early when an interjection arrives,
 * so the model reads the new words at once; an action already started is not affected.
 */
class SteerSignal internal constructor(internal val pending: StateFlow<Boolean>) : AbstractCoroutineContextElement(SteerSignal) {
    companion object Key : CoroutineContext.Key<SteerSignal>
}

/** Error code a cancelled call gives the model: nothing was done this time (the wait was cut short, the pause before an action did not finish), read the user's new words first. */
const val SKIPPED_FOR_NEW_MESSAGE = "skipped_for_new_message"

/**
 * Run a [block] that loses nothing when cancelled: if a user interjection is already waiting or arrives while it runs, cancel it and return null; otherwise return its result.
 * Not inside a run (no [SteerSignal]) it runs to completion as usual.
 */
suspend fun <T : Any> waitOrSteer(block: suspend () -> T): T? {
    val pending = coroutineContext[SteerSignal]?.pending ?: return block()
    if (pending.value) return null
    return coroutineScope {
        val work = async { block() }
        val steer = async { pending.first { it } }
        select<T?> {
            work.onAwait { steer.cancel(); it }
            steer.onAwait { work.cancel(); null }
        }
    }
}

package com.ganguydhrubo.aira.core.run

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * A group of system resources that live and die together (virtual screen, web view, etc.): created with [acquire], registered as soon as created, and released in reverse order of registration on [close].
 * "Create, hand back to the caller, then record in a field" has a suspension in between; if the task is cancelled right then, nobody remembers to release what was created; registering within the same step as creation removes that gap.
 * Usable from any thread; each resource is released once, and [close] may be called repeatedly.
 */
class ResourceScope {
    private class Entry(val context: CoroutineContext, val release: () -> Unit)

    private val lock = Any()
    private val entries = ArrayList<Entry>()
    private var closed = false

    /**
     * Call [create] in [context], register right after it is created, and likewise call [release] in [context] at the end.
     * Even if the task is cancelled after creation (cancellation is thrown on handing back), the resource already belongs to the scope. If the scope is already closed, what was created is released at once and [IllegalStateException] is thrown.
     */
    suspend fun <T> acquire(context: CoroutineContext, release: (T) -> Unit, create: suspend () -> T): T =
        withContext(context) {
            val made = create()
            val owned = synchronized(lock) { if (!closed) entries += Entry(context) { release(made) }; !closed }
            if (!owned) {
                release(made)
                throw IllegalStateException("resource scope already closed")
            }
            made
        }

    /** Release all in reverse order of registration; one that fails to release does not affect the others, and the first error is thrown after all are released. Not interrupted by cancellation. */
    suspend fun close() {
        val todo = synchronized(lock) {
            closed = true
            entries.asReversed().toList().also { entries.clear() }
        }
        var failure: Throwable? = null
        for (e in todo) {
            try {
                withContext(e.context + NonCancellable) { e.release() }
            } catch (t: Throwable) {
                failure?.addSuppressed(t) ?: run { failure = t }
            }
        }
        failure?.let { throw it }
    }
}

package com.ganguydhrubo.aira.core.workspace

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * The owner of the `files/sandbox/` tree: anyone who wants to write into the tree first gets a permit here. One per process, given by the App and handed through constructor parameters to the places that write.
 *
 * - [exclusive]: changes the structure of the tree or deletes a whole area (install/unpack/swap the root file system, reset, clear or delete a workspace; in the App through `SandboxDirs.exclusiveWrite`). When it is held nobody else is writing.
 * - [shared]: adds things to an existing tree (skill sync, running commands, web downloads, attachment import). Many can be held at once,
 *   but it excludes [exclusive]: when a reset is half-way through deleting, nobody creates a directory inside again (the final rmdir would then fail with ENOTEMPTY).
 *
 * When someone is waiting for [exclusive], a newly arriving [shared] also queues behind it, so a reset is not starved by a steady stream of commands.
 * When one is already held (of either kind) in the same coroutine chain, taking it again goes straight through, so nested calls do not lock themselves.
 *
 * - [lease]: a shared for long-running processes (stdio MCP servers in the sandbox), held as long as they live, but revocable:
 *   as soon as [exclusive] gets in at the entry it revokes all leases (telling the holders to stop their processes, and the permits are released on the spot), so it is not blocked for tens of minutes by one long-running process;
 *   a lease that was forgotten to be closed cannot block a reset either. After swapping the root file system or clearing a workspace the processes cannot keep running anyway, and stopping them is cleaner than letting them run on in a deleted directory.
 */
class SandboxTree {
    /** It must be obtained before starting: [shared] is held only briefly, [exclusive] is held throughout, so when a writer is queued new readers wait too. */
    private val entry = Mutex()
    /** Locked while a [shared] is in use. */
    private val noShared = Mutex()
    private val count = Mutex()
    private var holders = 0

    /** Which trees' permits this coroutine chain holds right now. */
    private class Held(val trees: Set<SandboxTree>) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Held>
    }

    private suspend fun heldTrees() = currentCoroutineContext()[Held]?.trees.orEmpty()

    suspend fun <T> exclusive(block: suspend () -> T): T {
        val held = heldTrees()
        if (this in held) return block()
        return entry.withLock {
            revokeLeases()
            noShared.withLock { withContext(Held(held + this)) { block() } }
        }
    }

    /** Registered leases (including those still queued); [exclusive] revokes them one by one when it holds the [entry]. */
    private val leases = LinkedHashSet<Lease>()

    /**
     * A shared permit held for a long time, released on [Lease.close]. When [exclusive] needs it, it first calls [onRevoke] (on an IO thread, may block waiting for the process to exit)
     * and then releases the permit; afterwards the holder closes as usual without error. One revoked while queued is taken again after that [exclusive]; a lease handed back was not revoked at the time it was obtained.
     * What the holder starts after getting the lease must check [Lease.revoked] itself once: a revoke may fall exactly between getting and starting.
     */
    suspend fun lease(onRevoke: () -> Unit): Lease {
        check(this !in heldTrees()) { "lease() must not be called while holding the tree" }
        while (true) {
            val lease = Lease(onRevoke)
            // Register first and then queue: a lease queued at the entry can also be revoked, so there is no gap where a permit was obtained but not registered and blocks a reset
            synchronized(leases) { leases += lease }
            val acquired = CompletableDeferred<Boolean>()
            val holder = CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                try {
                    shared {
                        acquired.complete(lease.markHeld())
                        lease.released.await()
                    }
                } finally {
                    synchronized(leases) { leases -= lease }
                    acquired.complete(false)
                }
            }
            val ok = try {
                acquired.await()
            } catch (e: Throwable) {
                lease.close()
                holder.cancel()
                throw e
            }
            if (ok) return lease
        }
    }

    private suspend fun revokeLeases() {
        val all = synchronized(leases) { leases.toList() }
        if (all.isEmpty()) return
        withContext(Dispatchers.IO + NonCancellable) { for (l in all) l.revoke() }
    }

    /** See [lease]. */
    class Lease internal constructor(private val onRevoke: () -> Unit) : java.io.Closeable {
        internal val released = CompletableDeferred<Unit>()
        private var held = false

        /** It was revoked by [exclusive]; after the revoke the permit has been released and the holder should no longer write into the tree. */
        @Volatile var revoked = false
            private set

        /** Called when the permit is obtained: returns false for one that was revoked before this. */
        internal fun markHeld(): Boolean = synchronized(this) { if (revoked) { released.complete(Unit); false } else { held = true; true } }

        internal fun revoke() {
            val wasHeld = synchronized(this) {
                if (revoked || released.isCompleted) return
                revoked = true
                held
            }
            // One still queued needs nothing stopped: it will queue behind this one and take it again
            if (wasHeld) runCatching { onRevoke() }
            released.complete(Unit)
        }

        override fun close() { released.complete(Unit) }
    }

    suspend fun <T> shared(block: suspend () -> T): T {
        val held = heldTrees()
        if (this in held) return block()
        entry.withLock { count.withLock { if (holders++ == 0) noShared.lock() } }
        try {
            return withContext(Held(held + this)) { block() }
        } finally {
            withContext(NonCancellable) { count.withLock { if (--holders == 0) noShared.unlock() } }
        }
    }
}

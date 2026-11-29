package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.run.ChannelPeer
import com.ganguydhrubo.aira.core.run.MemoryRunStore
import com.ganguydhrubo.aira.core.run.RunId
import com.ganguydhrubo.aira.core.run.RunPhase
import com.ganguydhrubo.aira.core.run.RunStore
import com.ganguydhrubo.aira.core.run.StoredRun
import com.ganguydhrubo.aira.core.screen.uistate.AppWait

sealed interface StartResult<out R> {
    data class Started<R>(val run: R) : StartResult<R>
    /** Over the parallel limit, queued at position [position]. */
    data class Queued<R>(val run: R, val position: Int) : StartResult<R>
    /** A channel message already registered is not executed again, including messages the server redelivers after a process restart. */
    data object DuplicateChannelMessage : StartResult<Nothing>
    /** This queued item has already registered a run; whether the run was later interrupted, cancelled or ended, it must never be executed again. */
    data object DuplicateFollowUp : StartResult<Nothing>
    /** This conversation already has a task (running or queued): by the M1 rule it is not accepted, and the conversation queues it itself. */
    data object AlreadyRunningInConversation : StartResult<Nothing>
}

/**
 * Running tasks indexed by conversation, the parallel limit and the cross-task global lock. When the limit is 1 (switch off) it is M1's one at a time.
 * [create] builds the task object at registration; R is [TaskRun] in the product and a plain object in tests.
 */
class TaskCenter<R : Any>(
    private val limit: () -> ParallelLimit,
    private val conversationOf: (R) -> String,
    /** The unique ID of the task (notification buttons carry it); two tasks in the same conversation, one after another, have different IDs. */
    private val keyOf: (R) -> String,
    val store: RunStore = MemoryRunStore(),
    val resources: ResourceScheduler = ResourceScheduler(),
    /** Persistent queue of the next task in the same conversation; tests swap in an in-memory implementation. */
    val followUps: FollowUpQueue = FollowUpQueue(),
    /** Key used to serialise by workspace; by default isolated per conversation, and when a workspace resolver is passed in, conversations of the same project queue and run one after another. */
    private val workspaceOf: (R) -> String = conversationOf,
    private val resolveWorkspace: (String) -> String = { it },
    private val create: (conversationId: String, goal: String) -> R,
) {
    private val running = mutableListOf<R>()
    private val queued = mutableListOf<R>()
    /** Callers in migration keep getting resources from here, and the real ownership belongs to [resources]. */
    val clipLock get() = resources.clipboard
    val takeoverQueue get() = resources.takeoverQueue

    @Synchronized
    fun tryStart(conversationId: String, goal: String, queueInConversation: Boolean = false,
        channelPeer: ChannelPeer? = null, channelMessageId: String? = null,
        followUp: QueuedFollowUp? = null): StartResult<R> {
        if (channelMessageId != null && store.all().any {
            it.channelMessageId == channelMessageId && it.channelPeer == channelPeer
        }) return StartResult.DuplicateChannelMessage
        if (followUp != null && store.all().any { it.followUpId == followUp.id }) {
            followUps.remove(followUp.id)
            return StartResult.DuplicateFollowUp
        }
        val workspace = resolveWorkspace(conversationId)
        val sameConversation = byConversation(conversationId) != null
        if (sameConversation && !queueInConversation) {
            // Tapping send collides with the task wrapping up: put it back into the queue inside the same lock, so the caller knows the next one is still queued
            followUp?.let { followUps.add(it) }
            return StartResult.AlreadyRunningInConversation
        }
        val sameWorkspaceActive = runs().any { workspaceOf(it) == workspace }
        val run = create(conversationId, goal)
        val record = StoredRun(RunId(keyOf(run)), conversationId, goal, RunPhase.Preparing,
            channelPeer = channelPeer, channelMessageId = channelMessageId, followUpId = followUp?.id)
        return if (!sameConversation && !sameWorkspaceActive && running.size < limit().max) {
            store.save(record)
            running += run
            StartResult.Started(run)
        } else {
            // The capacity queue also keeps the persistent queued item, and removes it only at the real markRunning; a process death leaves no gap that cannot be recovered.
            store.save(record.copy(phase = RunPhase.Queued))
            queued += run
            StartResult.Queued(run, queued.size)
        }
    }

    @Synchronized fun runs(): List<R> = running + queued
    @Synchronized fun running(): List<R> = running.toList()
    @Synchronized fun queued(): List<R> = queued.toList()
    @Synchronized fun isQueued(run: R): Boolean = queued.any { it === run }
    @Synchronized fun byConversation(id: String): R? = runs().firstOrNull { conversationOf(it) == id }
    @Synchronized fun byKey(key: String): R? = runs().firstOrNull { keyOf(it) == key }

    /**
     * Task [owner] wants to open [pkg] on its own screen: if nobody holds it, it holds it itself, or the holding task no longer uses it ([stillUsed] is false,
     * for example the app closed itself), take it and return true; otherwise another task is using it, and return false. The check and the take are under the same lock, so when two tasks open the same app at the same time only one succeeds.
     */
    @Synchronized
    fun reserve(pkg: String, owner: String, stillUsed: () -> Boolean): Boolean {
        return resources.reserveApp(pkg, owner, { byKey(it) != null }, stillUsed)
    }

    /** Whether task [owner] can take [pkg] right now (only checks, does not take; same rules as [reserve]). */
    @Synchronized
    fun appFree(pkg: String, owner: String, stillUsed: () -> Boolean): Boolean =
        resources.appFree(pkg, owner, { byKey(it) != null }, stillUsed)

    /**
     * Task [owner] waits for other tasks to release [pkg], for at most [timeoutMs] (see [ResourceScheduler.awaitApp]: tasks waiting on each other do not wait).
     * It waits suspended and does not take the lock here; whether a task is running is judged by the task list at the moment the wait starts.
     */
    suspend fun awaitApp(pkg: String, owner: String, timeoutMs: Long, free: suspend () -> Boolean): AppWait {
        val active = synchronized(this) { runs().map(keyOf).toSet() }
        return resources.awaitApp(pkg, owner, timeoutMs, { it in active }, free)
    }

    /** If still queued, remove it from the line and return true (the caller records it as cancelled); if it has already started running, return false, and the task cancels itself. */
    @Synchronized
    fun cancelIfQueued(run: R): Boolean {
        if (queued.none { it === run }) return false
        val record = store.get(RunId(keyOf(run)))
        record?.let { store.save(it.copy(phase = RunPhase.Ended)) }
        record?.followUpId?.let(followUps::remove)
        return queued.removeAll { it === run }
    }

    /** A task ends (or is cancelled while queued); returns the tasks released from the queue as a result, which should start running. */
    @Synchronized
    fun onEnded(run: R): List<R> {
        if (queued.removeAll { it === run }) return emptyList()
        running.removeAll { it === run }
        resources.releaseOwner(keyOf(run))
        val started = mutableListOf<R>()
        while (queued.isNotEmpty() && running.size < limit().max) {
            val index = queued.indexOfFirst { candidate ->
                val conv = conversationOf(candidate)
                val ws = workspaceOf(candidate)
                running.none { conversationOf(it) == conv || workspaceOf(it) == ws } &&
                    queued.takeWhile { it !== candidate }.none {
                        conversationOf(it) == conv || workspaceOf(it) == ws
                    }
            }
            if (index < 0) break
            val next = queued.removeAt(index)
            running += next
            store.get(RunId(keyOf(next)))?.let { store.save(it.copy(phase = RunPhase.Preparing)) }
            started += next
        }
        return started
    }

    @Synchronized fun markRunning(run: R) {
        val record = store.get(RunId(keyOf(run)))
        record?.let { store.save(it.copy(phase = RunPhase.Running, roundInProgress = true)) }
        // The persistent lifecycle of the queued item ends only at this step; a crash before that is de-duplicated by the run ledger and reported as interrupted.
        record?.followUpId?.let(followUps::remove)
    }

    /** The detailed record has been opened: the ledger stores only its ID, and after a process restart the events can be read to produce the account. */
    @Synchronized fun markRecord(run: R, recordId: String) {
        store.get(RunId(keyOf(run)))?.let { store.save(it.copy(recordId = recordId)) }
    }

    @Synchronized fun markResult(run: R, reply: String?, deliveryId: String? = null, successful: Boolean? = null) {
        store.get(RunId(keyOf(run)))?.let { store.save(it.copy(phase = RunPhase.Aftercare, reply = reply,
            deliveryId = deliveryId, runSucceeded = successful)) }
    }

    @Synchronized fun markDelivered(run: R) {
        store.get(RunId(keyOf(run)))?.let { store.save(it.copy(phase = RunPhase.Ended, roundInProgress = false)) }
    }

    /**
     * The user's verbatim message received at the wrap-up boundary that can no longer be injected into the original Run: return true if this conversation has no task right now (the caller tries to start);
     * if there is one, write the persistent queue first, and return false when the write succeeds, and also return true when the write fails so the caller takes the persistence retry with concurrency protection.
     * The check and the keeping are under the same lock, so they never fall out of step with [onEnded].
     */
    @Synchronized fun deferOrStart(threadId: String, text: String, id: String, source: QueuedSource = QueuedSource.Fallback): Boolean {
        if (byConversation(threadId) == null) return true
        // If the write fails, startFollowUp also gets one more try; tryStart blocks concurrency under the same lock, and never reports an item not yet on disk as queued.
        return !followUps.add(QueuedFollowUp(id, threadId, text, System.currentTimeMillis(), source))
    }

    /** Before starting, first confirm the queued item has been persisted; a claimed item already in the ledger need not be rewritten. */
    @Synchronized fun persistFollowUp(item: QueuedFollowUp): Boolean {
        if (store.all().any { it.followUpId == item.id }) {
            followUps.remove(item.id)
            return true
        }
        return followUps.containsId(item.id) || followUps.add(item)
    }

    /** The next one of this conversation; take only one, and only when the conversation has no task. */
    @Synchronized fun takeReady(conversationId: String? = null): List<QueuedFollowUp> {
        val started = store.all().mapNotNull { it.followUpId }.toSet()
        started.forEach(followUps::remove)
        return followUps.claimNext({ byConversation(it) == null }, conversationId) { it.id in started }
    }

    @Synchronized fun cancelFollowUp(id: String): Boolean = followUps.cancel(id) != null

    @Synchronized fun dropFollowUps(conversationId: String) = followUps.dropConversation(conversationId)

    @Synchronized fun hasFollowUps(conversationId: String): Boolean = followUps.contains(conversationId)
}

/** Old name kept during migration; existing callers and tests can move over to TaskCenter step by step. */
typealias TaskRegistry<R> = TaskCenter<R>

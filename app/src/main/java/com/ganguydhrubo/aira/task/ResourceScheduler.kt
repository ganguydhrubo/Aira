package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.cap.web.TabBudget
import com.ganguydhrubo.aira.core.screen.uistate.AppWait
import com.ganguydhrubo.aira.takeover.TakeoverQueue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.locks.ReentrantLock

/** In-process entry for shared resources. TaskCenter manages the run queue; this manages resources that runs compete for. */
class ResourceScheduler(
    val tabBudget: TabBudget = TabBudget(),
    val takeoverQueue: TakeoverQueue = TakeoverQueue(),
    val clipboard: ReentrantLock = ReentrantLock(true),
) {
    /** App (package name; a copy in another user is written as "package@user") -> the task holding it. */
    private val apps = HashMap<String, String>()
    /** A task that is waiting for another task to release an app -> the app it is waiting for. */
    private val waiting = HashMap<String, String>()
    /** Add one whenever a task releases an app it held: waiting tasks use this to look again at once, without waiting for the next poll. */
    private val released = MutableStateFlow(0L)

    /** Occupying and checking happen under the same lock; when an app has been released or closed by another task, taking it over is allowed. */
    @Synchronized
    fun reserveApp(packageName: String, owner: String, holderActive: (String) -> Boolean, stillUsed: () -> Boolean): Boolean {
        if (!appFree(packageName, owner, holderActive, stillUsed)) return false
        apps[packageName] = owner
        return true
    }

    /** Whether [owner] can take [packageName] right now: nobody holds it, it holds it itself, or the task holding it is gone or no longer uses it ([stillUsed] is false). Only checks, does not take. */
    @Synchronized
    fun appFree(packageName: String, owner: String, holderActive: (String) -> Boolean, stillUsed: () -> Boolean): Boolean {
        val holder = apps[packageName]
        return holder == null || holder == owner || !holderActive(holder) || !stillUsed()
    }

    @Synchronized fun releaseOwner(owner: String) {
        waiting.remove(owner)
        if (apps.values.removeAll { it == owner }) released.value++
    }

    @Synchronized fun appHolder(packageName: String): String? = apps[packageName]

    /**
     * [owner] waits for [packageName] to be released, for at most [timeoutMs]. [free] is the caller's full judgement (besides the registry, it also checks whether another screen has it),
     * checked every [pollMs], and again at once when a task releases an app. It only waits and does not take: once the wait ends the caller goes and takes and opens it itself.
     *
     * No waiting on each other: if the task holding it (following "who is waiting for whose app" all the way down) is finally waiting for an app held by [owner],
     * return [AppWait.WouldDeadlock]; the check and the registration are under the same lock, so when two tasks start waiting at the same time the later one can see the earlier one.
     * [holderActive] says whether the holding task is still there (one that is not there does not count as holding).
     */
    suspend fun awaitApp(
        packageName: String, owner: String, timeoutMs: Long,
        holderActive: (String) -> Boolean, free: suspend () -> Boolean, pollMs: Long = POLL_MS,
    ): AppWait {
        if (!startWaiting(owner, packageName, holderActive)) return AppWait.WouldDeadlock
        try {
            return withTimeoutOrNull(timeoutMs) {
                while (!free()) {
                    val seen = released.value
                    withTimeoutOrNull(pollMs) { released.first { it != seen } }
                }
                AppWait.Free
            } ?: AppWait.TimedOut
        } finally {
            stopWaiting(owner)
        }
    }

    @Synchronized private fun startWaiting(owner: String, packageName: String, holderActive: (String) -> Boolean): Boolean {
        if (wouldDeadlock(owner, packageName, holderActive)) return false
        waiting[owner] = packageName
        return true
    }

    @Synchronized private fun stopWaiting(owner: String) {
        waiting.remove(owner)
    }

    /** Starting from the holder of [packageName], follow "who is it waiting for" downward; coming back around to [owner] means they wait on each other. */
    private fun wouldDeadlock(owner: String, packageName: String, holderActive: (String) -> Boolean): Boolean {
        fun holderOf(pkg: String) = apps[pkg]?.takeIf(holderActive)
        var holder = holderOf(packageName)?.takeIf { it != owner } ?: return false
        val seen = HashSet<String>()
        while (seen.add(holder)) {
            val next = holderOf(waiting[holder] ?: return false) ?: return false
            if (next == owner) return true
            holder = next
        }
        return false
    }

    private companion object {
        /** An app on another screen closing itself does not notify here: look again after this long. */
        const val POLL_MS = 1_000L
    }
}

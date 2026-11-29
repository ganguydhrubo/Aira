package com.ganguydhrubo.aira.cap.web

/**
 * The limit shared by the web tabs of all tasks in the process (at most [max] globally): each task has a tab pool, and each pool joins as a [Member].
 * "Recently used" uses the same clock here, so across tasks it can still be told which was unused longest. The members' methods are all called on the main thread.
 */
class TabBudget(val max: Int = DEFAULT_MAX) {
    interface Member {
        fun tabCount(): Int
        /** The longest-unused tab that can be closed (id, the moment it was last used); locked ones (in handover) and [except] do not count. Null if none. */
        fun oldestSpare(except: String?): Pair<String, Long>?
        /** Closes it because of the global limit (sends a "limit" event). */
        fun evictForBudget(tabId: String)
    }

    private val members = mutableListOf<Member>()
    private var clock = 0L

    @Synchronized fun tick(): Long = ++clock

    @Synchronized fun join(m: Member) {
        if (members.none { it === m }) members += m
    }

    @Synchronized fun leave(m: Member) {
        members.removeAll { it === m }
    }

    fun total(): Int = snapshot().sumOf { it.tabCount() }

    fun full(): Boolean = total() >= max

    /** Closes the longest-unused closable tab across all tasks; returns false if there is none to close. */
    fun evictOldest(except: String?): Boolean {
        val victim = snapshot().mapNotNull { m -> m.oldestSpare(except)?.let { m to it } }.minByOrNull { it.second.second } ?: return false
        victim.first.evictForBudget(victim.second.first)
        return true
    }

    @Synchronized private fun snapshot() = members.toList()

    companion object {
        const val DEFAULT_MAX = 8
    }
}

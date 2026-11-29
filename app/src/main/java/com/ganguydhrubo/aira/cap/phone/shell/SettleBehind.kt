package com.ganguydhrubo.aira.cap.phone.shell

/**
 * Tasks moved behind the main screen at wrap-up, waiting until they have really retreated to somewhere the user cannot see (pure logic, touches no system interfaces, directly unit-tested).
 *
 * After the move the system plays a TO_BACK transition, during which TaskInfo.isVisible is still true, so one read of "visible" cannot be taken as failure;
 * so it looks once every [POLL_MS]: when none is visible any more it settles; ones still visible are arranged to the very back again every [REORDER_EVERY_MS];
 * ones still visible at [TIMEOUT_MS] must not stay in front of the user and are given to the fallback ([Plan.Done.fallback]): moved back to Aira's display and closed with it, and closed directly if they cannot be moved back
 * (the same path as ones that made sound again after the move), recorded as not kept. Ones no longer on the main screen (taken by another task, or already closed) are left alone and do not count as kept.
 */
object SettleBehind {
    const val TIMEOUT_MS = 2_000L
    const val REORDER_EVERY_MS = 750L
    const val POLL_MS = 100L

    /** What a moved task looks like now: [onMain] is still on the main screen; [visible] is visible on the main screen (when isVisible cannot be read the caller gives "is it the top of the main screen"). */
    data class Seen(val id: Int, val onMain: Boolean, val visible: Boolean)

    sealed interface Plan {
        /** Still in transition: [reorder] are those to arrange to the very back again this round (possibly empty), [gone] are no longer followed; look again after [POLL_MS]. */
        data class Wait(val reorder: Set<Int>, val gone: Set<Int>) : Plan

        /** Settled: [kept] stay behind the main screen; [fallback] still visible at the timeout, take the fallback; [gone] no longer on the main screen. */
        data class Done(val kept: Set<Int>, val fallback: Set<Int>, val gone: Set<Int>) : Plan
    }

    /**
     * What to do this round. [moved] are the tasks still followed, [seen] is how they look now (ones not listed count as no longer on the main screen),
     * [elapsedMs] is how long since waiting began, and [sinceReorderMs] is how long since the last re-arrangement (null if never arranged).
     */
    fun plan(moved: Set<Int>, seen: List<Seen>, elapsedMs: Long, sinceReorderMs: Long?): Plan {
        val byId = seen.associateBy { it.id }
        val gone = moved.filterTo(LinkedHashSet()) { byId[it]?.onMain != true }
        val front = moved.filterTo(LinkedHashSet()) { byId[it]?.let { s -> s.onMain && s.visible } == true }
        val behind = moved - gone - front
        if (front.isEmpty()) return Plan.Done(behind, emptySet(), gone)
        if (elapsedMs >= TIMEOUT_MS) return Plan.Done(behind, front, gone)
        val due = sinceReorderMs == null || sinceReorderMs >= REORDER_EVERY_MS
        return Plan.Wait(if (due) front else emptySet(), gone)
    }

    /**
     * Decide once more after waiting, back inside the lock (the lock is not held while waiting, and in the meantime a task may be taken by another task). [moved] is all of those moved over,
     * [fallback] are those still visible at the timeout, [seen] is how the main screen looks now: ones not on the main screen no longer count as kept; the fallback is limited to those that timed out and are still visible now;
     * ones that had already retreated to the back and are visible now again were opened by the user themselves, and are kept as they are.
     */
    fun closeOut(moved: Set<Int>, fallback: Set<Int>, seen: List<Seen>): Plan.Done {
        val byId = seen.associateBy { it.id }
        val gone = moved.filterTo(LinkedHashSet()) { byId[it]?.onMain != true }
        val front = (fallback intersect moved).filterTo(LinkedHashSet()) { byId[it]?.let { s -> s.onMain && s.visible } == true }
        return Plan.Done(moved - gone - front, front, gone)
    }
}

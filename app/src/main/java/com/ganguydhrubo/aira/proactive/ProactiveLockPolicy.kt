package com.ganguydhrubo.aira.proactive

/**
 * What the listener should do on screen lock / unlock: pure logic; [ProactiveRuntime] only does the action returned.
 *
 * One "locked" stretch runs from the first time locked is seen until unlock is seen; the lock time is recorded once only, at the start of this stretch.
 * When the service skips a notification because of the lock it also counts as seeing locked, and moves the lock time earlier to before that notification:
 * when the broadcast arrives late, notifications posted after the lock but before the lock time was recorded can still be caught up after unlock.
 * If the process started while locked: reuse the stored lock time (earlier, so at most more catch-up, and duplicates are blocked by deduplication).
 *
 * Catch-up is "owed": it is owed when a locked stretch starts and at [start]. Returning [Action.CatchUp] only lets the caller go read the shade;
 * it is paid only when the caller says so ([caughtUp]) after reading succeeded -- reading the shade may fail (listener just disconnected, system threw), and that attempt is as if not done:
 * if giving the action counted as paid, the next lock would move the lock time later, and the batch still in the shade would fall before it and could never be caught up.
 * While owed, try again whenever there is a chance ([retry]).
 * While owed, a new locked stretch does not move the lock time later (locked again after unlock but before the listener connected, that catch-up is not done, and moving later would miss notifications posted in between);
 * skipped notifications can still move it earlier.
 */
class ProactiveLockPolicy(lockedAtMs: Long) {
    sealed interface Action {
        /** Store the lock time (the catch-up is computed from it). */
        data class PersistLockedAt(val atMs: Long) : Action
        /** Ask the system to unbind the listener (meaningful only while connected). */
        data object Unbind : Action
        /** Ask the system to bind the listener again. */
        data object Rebind : Action
        /** Read the shade once and catch up what was posted during the lock. */
        data object CatchUp : Action
    }

    var lockedAtMs: Long = lockedAtMs
        private set
    var inLockedSpell: Boolean = false
        private set
    /** A catch-up is not done yet: [lockedAtMs] is the start of the earliest locked stretch not yet caught up. */
    var catchUpOwed: Boolean = true
        private set

    /** Start watching the lock state (feature turned on, or the process started with the feature on). */
    fun start(locked: Boolean, connected: Boolean): List<Action> {
        // Those after the stored lock time have not been caught up yet
        catchUpOwed = true
        if (locked) {
            inLockedSpell = true
            return if (connected) listOf(Action.Unbind) else emptyList()
        }
        inLockedSpell = false
        return listOf(if (connected) catchUp() else Action.Rebind)
    }

    fun locked(nowMs: Long, connected: Boolean): List<Action> {
        val out = mutableListOf<Action>()
        if (!inLockedSpell) {
            inLockedSpell = true
            // The last catch-up is still owed: keep the lock time at the start of that stretch
            if (!catchUpOwed) {
                catchUpOwed = true
                lockedAtMs = nowMs
                out += Action.PersistLockedAt(nowMs)
            }
        }
        if (connected) out += Action.Unbind
        return out
    }

    fun unlocked(connected: Boolean): List<Action> {
        if (!inLockedSpell) return emptyList()
        inLockedSpell = false
        // Unbind did not succeed (still connected) so there will be no more "connected", catch up directly
        return listOf(if (connected) catchUp() else Action.Rebind)
    }

    /** The service read locked and skipped a notification posted at [postedAtMs]. */
    fun ignoredWhileLocked(postedAtMs: Long, connected: Boolean): List<Action> {
        val before = postedAtMs - 1
        val out = mutableListOf<Action>()
        if (!inLockedSpell) {
            inLockedSpell = true
            // While owed to catch up, only move earlier
            if (!catchUpOwed || before < lockedAtMs) {
                lockedAtMs = before
                out += Action.PersistLockedAt(before)
            }
            catchUpOwed = true
        } else if (before < lockedAtMs) {
            lockedAtMs = before
            out += Action.PersistLockedAt(before)
        }
        if (connected) out += Action.Unbind
        return out
    }

    /** The system connected the listener: if locked ask it to unbind, if not locked catch up. */
    fun connected(locked: Boolean, nowMs: Long): List<Action> =
        if (locked) locked(nowMs, connected = true) else listOf(catchUp())

    /** Let the caller go catch up; while not yet paid, wait for it to say the read succeeded ([caughtUp]). */
    private fun catchUp(): Action = Action.CatchUp

    /** The caller read the shade successfully (an empty result also counts): what was owed is paid. */
    fun caughtUp() {
        catchUpOwed = false
    }

    /** Still owing a catch-up, not locked now, listener connected: try again. Do nothing otherwise (when locked wait for unlock, when not connected wait for connection; the catch-up happens then). */
    fun retry(locked: Boolean, connected: Boolean): List<Action> =
        if (catchUpOwed && !locked && !inLockedSpell && connected) listOf(catchUp()) else emptyList()
}

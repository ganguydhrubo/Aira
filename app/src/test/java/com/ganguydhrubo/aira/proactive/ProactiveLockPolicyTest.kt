package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.proactive.ProactiveLockPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProactiveLockPolicyTest {
    // The next three: do what the returned actions say, and treat a catch-up as the notification shade having been read (at runtime it reports caughtUp once read). The case where it cannot be read has its own test
    private fun ProactiveLockPolicy.startOk(locked: Boolean, connected: Boolean) = start(locked, connected).also { if (Action.CatchUp in it) caughtUp() }
    private fun ProactiveLockPolicy.unlockedOk(connected: Boolean) = unlocked(connected).also { if (Action.CatchUp in it) caughtUp() }
    private fun ProactiveLockPolicy.connectedOk(locked: Boolean, nowMs: Long) = connected(locked, nowMs).also { if (Action.CatchUp in it) caughtUp() }

    @Test fun startUnlockedRebinds() = assertEquals(listOf(Action.Rebind), ProactiveLockPolicy(0).start(locked = false, connected = false))

    @Test fun startLockedKeepsTheStoredLockTime() {
        val p = ProactiveLockPolicy(100)
        assertEquals(emptyList<Action>(), p.startOk(locked = true, connected = false))
        assertEquals(100L, p.lockedAtMs)
        // Seeing locked again within the same locked period does not change the lock time
        assertEquals(emptyList<Action>(), p.locked(500, connected = false))
        assertEquals(100L, p.lockedAtMs)
        assertEquals(listOf(Action.Rebind), p.unlockedOk(connected = false))
    }

    @Test fun lockPersistsOnceAndUnbinds() {
        val p = ProactiveLockPolicy(0)
        p.startOk(locked = false, connected = true)
        assertEquals(listOf(Action.PersistLockedAt(1_000), Action.Unbind), p.locked(1_000, connected = true))
        assertEquals(listOf(Action.Unbind), p.locked(2_000, connected = true))
        assertEquals(emptyList<Action>(), p.locked(3_000, connected = false))
        assertEquals(1_000L, p.lockedAtMs)
    }

    @Test fun unlockRebindsOrCatchesUpWhenStillConnected() {
        val p = ProactiveLockPolicy(0)
        p.startOk(locked = false, connected = true)
        p.locked(1_000, connected = true)
        assertEquals(listOf(Action.Rebind), p.unlockedOk(connected = false))
        assertEquals(emptyList<Action>(), p.unlockedOk(connected = false)) // already unlocked, no repeat
        p.locked(2_000, connected = true)
        // Unbind did not succeed and it stayed connected: there will be no further "connected", so catch up directly
        assertEquals(listOf(Action.CatchUp), p.unlockedOk(connected = true))
    }

    @Test fun connectedWhileUnlockedCatchesUpAndWhileLockedUnbinds() {
        val p = ProactiveLockPolicy(0)
        p.startOk(locked = false, connected = false)
        assertEquals(listOf(Action.CatchUp), p.connectedOk(locked = false, nowMs = 10))
        assertEquals(listOf(Action.PersistLockedAt(20), Action.Unbind), p.connectedOk(locked = true, nowMs = 20))
    }

    @Test fun postIgnoredBeforeTheLockBroadcastMovesTheLockTimeBack() {
        val p = ProactiveLockPolicy(0)
        p.startOk(locked = false, connected = true)
        // The service read locked first and skipped the notice posted at 900; the broadcast only arrives at 1000
        assertEquals(listOf(Action.PersistLockedAt(899), Action.Unbind), p.ignoredWhileLocked(900, connected = true))
        assertEquals(emptyList<Action>(), p.locked(1_000, connected = false))
        assertEquals(899L, p.lockedAtMs)
        // An earlier one moves it further back; a later one leaves it as is
        assertEquals(listOf(Action.PersistLockedAt(799)), p.ignoredWhileLocked(800, connected = false))
        assertEquals(emptyList<Action>(), p.ignoredWhileLocked(950, connected = false))
        assertEquals(799L, p.lockedAtMs)
    }

    // ---- Owed catch-up: the lock time stays at the start of the earliest locked period not yet caught up ----

    // Lock (unbind), notice N posted, unlock (request rebind), locked again before connecting, connect while locked (only unbind), unlock, connect: the catch-up must cover N
    @Test fun relockBeforeTheListenerConnectsKeepsTheEarlierLockTime() {
        val p = ProactiveLockPolicy(0)
        assertEquals(listOf(Action.CatchUp), p.startOk(locked = false, connected = true))
        assertEquals(listOf(Action.PersistLockedAt(1_000), Action.Unbind), p.locked(1_000, connected = true))
        val postedN = 2_000L
        assertEquals(listOf(Action.Rebind), p.unlockedOk(connected = false))
        // Locked again before connecting: do not move it later, and do not save it
        assertEquals(emptyList<Action>(), p.locked(3_000, connected = false))
        assertEquals(listOf(Action.Unbind), p.connectedOk(locked = true, nowMs = 3_500))
        assertEquals(1_000L, p.lockedAtMs)
        assertEquals(listOf(Action.Rebind), p.unlockedOk(connected = false))
        assertEquals(listOf(Action.CatchUp), p.connectedOk(locked = false, nowMs = 4_000))
        assertTrue("Catch-up counts from before N", p.lockedAtMs < postedN)
        // Caught up: the next lock records a new lock time as usual
        assertEquals(listOf(Action.PersistLockedAt(5_000), Action.Unbind), p.locked(5_000, connected = true))
        assertEquals(5_000L, p.lockedAtMs)
    }

    // The process started unlocked and the screen locked before the first connect: keep the stored lock time until a real catch-up has happened
    @Test fun lockBeforeTheFirstConnectAfterStartKeepsTheStoredLockTime() {
        val p = ProactiveLockPolicy(100)
        assertEquals(listOf(Action.Rebind), p.startOk(locked = false, connected = false))
        assertEquals(emptyList<Action>(), p.locked(500, connected = false))
        assertEquals(100L, p.lockedAtMs)
        assertEquals(listOf(Action.Rebind), p.unlockedOk(connected = false))
        assertEquals(listOf(Action.CatchUp), p.connectedOk(locked = false, nowMs = 600))
        assertEquals(100L, p.lockedAtMs)
        assertEquals(listOf(Action.PersistLockedAt(900)), p.locked(900, connected = false))
    }

    @Test fun severalFlapsBeforeAConnectKeepTheFirstLockTime() {
        val p = ProactiveLockPolicy(0)
        p.startOk(locked = false, connected = true)
        p.locked(1_000, connected = true)
        for (t in listOf(2_000L, 3_000L, 4_000L)) {
            assertEquals(listOf(Action.Rebind), p.unlockedOk(connected = false))
            assertEquals(emptyList<Action>(), p.locked(t, connected = false))
        }
        assertEquals(listOf(Action.Unbind), p.connectedOk(locked = true, nowMs = 4_500))
        p.unlockedOk(connected = false)
        assertEquals(listOf(Action.CatchUp), p.connectedOk(locked = false, nowMs = 5_000))
        assertEquals(1_000L, p.lockedAtMs)
    }

    // An ordinary lock then unlock: after each catch-up, the next lock stores a new time
    @Test fun eachLockAfterACatchUpPersistsItsOwnTime() {
        val p = ProactiveLockPolicy(0)
        p.startOk(locked = false, connected = true)
        for (t in listOf(1_000L, 2_000L, 3_000L)) {
            assertEquals(listOf(Action.PersistLockedAt(t), Action.Unbind), p.locked(t, connected = true))
            assertEquals(listOf(Action.Rebind), p.unlockedOk(connected = false))
            assertEquals(listOf(Action.CatchUp), p.connectedOk(locked = false, nowMs = t + 100))
            assertEquals(t, p.lockedAtMs)
        }
        // If unbind did not succeed and it stayed connected, unlocking catches up, which also counts as caught up
        p.locked(4_000, connected = true)
        assertEquals(listOf(Action.CatchUp), p.unlockedOk(connected = true))
        assertEquals(listOf(Action.PersistLockedAt(5_000)), p.locked(5_000, connected = false))
    }

    // While a catch-up is owed, a skipped notice can only move the lock time earlier
    @Test fun ignoredWhileOwedOnlyMovesTheTimeEarlier() {
        val p = ProactiveLockPolicy(1_000)
        p.startOk(locked = false, connected = false)
        assertEquals(emptyList<Action>(), p.ignoredWhileLocked(1_500, connected = false))
        assertEquals(1_000L, p.lockedAtMs)
        assertEquals(listOf(Action.PersistLockedAt(799)), p.ignoredWhileLocked(800, connected = false))
        assertEquals(799L, p.lockedAtMs)
        p.unlockedOk(connected = false)
        assertEquals(listOf(Action.Unbind), p.ignoredWhileLocked(900, connected = true))
        assertEquals(799L, p.lockedAtMs)
    }

    // The notification shade cannot be read during catch-up (listener just disconnected, system threw): this counts as no catch-up and it is still owed.
    // The next lock must not move the lock time later - the batch still in the shade was posted before it, and moving it later would make it impossible to catch up
    @Test fun aCatchUpThatCouldNotReadTheShadeIsStillOwed() {
        val p = ProactiveLockPolicy(100_000)
        p.start(locked = true, connected = false)
        assertEquals(listOf(Action.Rebind), p.unlocked(connected = false))
        // Connected, a catch-up is given - but reading the shade failed, so nobody says caughtUp
        assertEquals(listOf(Action.CatchUp), p.connected(locked = false, nowMs = 160_000))
        assertTrue(p.catchUpOwed)
        // Locked again: the lock time stays at the start of the original period and no new one is saved
        assertEquals(listOf(Action.Unbind), p.locked(nowMs = 200_000, connected = true))
        assertEquals(100_000L, p.lockedAtMs)
        // Unlock and connect again: this time it was read, and the one posted at 150 seconds is within the "after lock" range
        p.unlocked(connected = false)
        assertEquals(listOf(Action.CatchUp), p.connected(locked = false, nowMs = 260_000))
        val earlier = com.ganguydhrubo.aira.core.proactive.NoticeRecord("k", "com.chat", 150_000, "t", "x")
        assertEquals(listOf(earlier), com.ganguydhrubo.aira.core.proactive.CatchUp.select(listOf(earlier), enabledAtMs = 0, lastLockedAtMs = p.lockedAtMs - 5_000))
        p.caughtUp()
        assertEquals(false, p.catchUpOwed)
        // Only after it is caught up does the next lock record its own time
        assertEquals(listOf(Action.PersistLockedAt(300_000), Action.Unbind), p.locked(nowMs = 300_000, connected = true))
    }

    // While still owed, try again when there is a chance: only when unlocked and the listener is connected; wait for unlock while locked, wait for connect while not connected, and do not try once caught up
    @Test fun anOwedCatchUpIsRetriedWhenPossible() {
        val p = ProactiveLockPolicy(0)
        p.start(locked = false, connected = true)
        assertTrue(p.catchUpOwed)
        assertEquals(listOf(Action.CatchUp), p.retry(locked = false, connected = true))
        assertEquals(emptyList<Action>(), p.retry(locked = true, connected = true))
        assertEquals(emptyList<Action>(), p.retry(locked = false, connected = false))
        p.caughtUp()
        assertEquals(emptyList<Action>(), p.retry(locked = false, connected = true))
        // Do not try during the locked period
        p.locked(1_000, connected = true)
        assertEquals(emptyList<Action>(), p.retry(locked = false, connected = true))
    }
}

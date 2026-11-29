package com.ganguydhrubo.aira.task

import org.junit.Assert.assertEquals
import org.junit.Test

class SteerJoinTest {
    private val notes = listOf(
        SteerNote("m1", "Change it to check tomorrow", SteerState.Received),
        SteerNote("m2", "Also check the day after tomorrow", SteerState.Received),
    )

    // Two interjections in one batch are handed to the model together: the interrupted text hangs only on the first one, not the second
    @Test fun interruptedReplyGoesToTheFirstSteerOfTheBatch() {
        val join = SteerJoin()
        join.interrupted("Sunny today")
        val after = join.joined(join.joined(notes, "m1"), "m2")
        assertEquals(listOf(SteerState.Joined, SteerState.Joined), after.map { it.state })
        assertEquals(listOf("Sunny today", null), after.map { it.interrupted })
    }

    // When nothing was interrupted, only the destination changes
    @Test fun steerWithoutInterruptionOnlyChangesState() {
        val after = SteerJoin().joined(notes, "m2")
        assertEquals(listOf(SteerState.Received, SteerState.Joined), after.map { it.state })
        assertEquals(listOf(null, null), after.map { it.interrupted })
    }

    // Cleared after use: the next batch of interjections does not carry the previous text again
    @Test fun interruptedReplyIsUsedOnce() {
        val join = SteerJoin()
        join.interrupted("Sunny today")
        val first = join.joined(notes, "m1")
        val second = join.joined(first + SteerNote("m3", "Never mind", SteerState.Received), "m3")
        assertEquals(listOf("Sunny today", null, null), second.map { it.interrupted })
    }

    // A reply already finished before the interjection also hangs on the first one of this batch, recorded separately from the interrupted one
    @Test fun finishedReplyGoesToTheFirstSteerAndIsUsedOnce() {
        val join = SteerJoin()
        join.finished("Photosynthesis is the process of...")
        val after = join.joined(join.joined(notes, "m1"), "m2")
        assertEquals(listOf("Photosynthesis is the process of...", null), after.map { it.finished })
        assertEquals(listOf(null, null), after.map { it.interrupted })
    }

    @Test fun remoteStatusExcludesLocalMessagesAndDistinguishesReceiptConsumptionAndDiscard() {
        val local = SteerNote("local", "phone-only text", SteerState.Joined)
        val remote = SteerNote("remote", "only today", SteerState.Received, remote = true)
        assertEquals(listOf(com.ganguydhrubo.aira.core.remote.RemoteSteer("remote", "received")), remoteSteers(listOf(local, remote)))
        val joined = SteerJoin().joined(listOf(local, remote), "remote")
        assertEquals(listOf(com.ganguydhrubo.aira.core.remote.RemoteSteer("remote", "joined")), remoteSteers(joined))
        assertEquals(listOf(com.ganguydhrubo.aira.core.remote.RemoteSteer("remote", "not_applied")),
            remoteSteers(listOf(remote.copy(state = SteerState.Cancelled))))
        assertEquals(listOf(com.ganguydhrubo.aira.core.remote.RemoteSteer("remote", "not_applied")),
            remoteSteers(listOf(local, remote), finished = true))
        assertEquals(listOf(com.ganguydhrubo.aira.core.remote.RemoteSteer("remote", "joined")),
            remoteSteers(joined, finished = true))
    }

    // A remote interjection could not be withdrawn in the first place; if it is in the withdrawn state it is only reported as not used, with no extra external state, and a withdrawal made on the phone is not reported to the computer
    @Test fun withdrawnMapsToNotAppliedAndLocalWithdrawalsStayHidden() {
        val remote = SteerNote("remote", "only today", SteerState.Withdrawn, remote = true)
        val local = SteerNote("local", "phone-only text", SteerState.Withdrawn)
        assertEquals(listOf(com.ganguydhrubo.aira.core.remote.RemoteSteer("remote", "not_applied")), remoteSteers(listOf(local, remote)))
        assertEquals(listOf(com.ganguydhrubo.aira.core.remote.RemoteSteer("remote", "not_applied")),
            remoteSteers(listOf(local, remote), finished = true))
    }
}

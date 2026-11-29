package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.run.RunPhase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowUpDrainTest {
    private data class Run(val conversationId: String, val goal: String) {
        val key = "$conversationId/$goal"
    }

    private var limit = ParallelLimit(1, null)
    private val queue = FollowUpQueue()
    private val registry = TaskCenter({ limit }, { it.conversationId }, { it.key }, followUps = queue) { c, g -> Run(c, g) }

    private fun item(id: String, conversation: String = "a", text: String = id) =
        QueuedFollowUp(id, conversation, text, 0L)

    @Test fun queuedFollowUpWaitsForItsOwnConversation() {
        val a = (registry.tryStart("a", "current") as StartResult.Started).run
        registry.tryStart("b", "another conversation")
        assertFalse(registry.deferOrStart("a", "next one", "id-a"))
        assertEquals(emptyList<QueuedFollowUp>(), registry.takeReady("a"))
        registry.onEnded(a)
        assertEquals(listOf("next one"), registry.takeReady("a").map { it.text })
    }

    @Test fun takeReadyTakesOnePerConversation() {
        val a = (registry.tryStart("a", "current") as StartResult.Started).run
        registry.deferOrStart("a", "one", "id-1")
        registry.deferOrStart("a", "two", "id-2")
        registry.onEnded(a)
        val first = registry.takeReady("a").single()
        assertEquals("one", first.text)
        // The service immediately registers the first one as a new task: the second keeps waiting
        val next = (registry.tryStart("a", first.text) as StartResult.Started).run
        assertEquals(emptyList<QueuedFollowUp>(), registry.takeReady("a"))
        registry.onEnded(next)
        assertEquals(listOf("two"), registry.takeReady("a").map { it.text })
    }

    @Test fun tryStartPutsTheFollowUpBackWhenTheConversationIsBusy() {
        val a = (registry.tryStart("a", "current") as StartResult.Started).run
        val item = item("id-a", "a", "next one")
        val result = registry.tryStart("a", "next one", followUp = item)
        assertSame(StartResult.AlreadyRunningInConversation, result)
        assertTrue(registry.followUps.contains("a"))
        // This conversation is still running, so it cannot be taken out
        assertEquals(emptyList<QueuedFollowUp>(), registry.takeReady("a"))
        registry.onEnded(a)
        assertEquals(listOf("id-a"), registry.takeReady("a").map { it.id })
    }

    @Test fun startingAFollowUpRemovesItOnlyWhenExecutionStarts() {
        val item = item("id-b", "b", "next one")
        registry.followUps.add(item)
        val started = registry.tryStart("b", "next one", followUp = item) as StartResult.Started
        assertTrue(registry.followUps.contains("b"))
        assertEquals("id-b", registry.store.all().single().followUpId)
        registry.markRunning(started.run)
        assertFalse(registry.followUps.contains("b"))
        assertEquals(emptyList<QueuedFollowUp>(), registry.takeReady("b"))
    }

    @Test fun recoveryDoesNotRunAnAlreadyRegisteredFollowUpTwice() {
        val item = item("id-r", "r", "no duplicates")
        registry.followUps.add(item)
        registry.tryStart("r", "no duplicates", followUp = item)

        // The process vanishes after registration but before real execution: the ledger and the persistent queue are still there, recovery only cleans up the queued item and does not claim it again.
        val recovered = TaskCenter({ limit }, { it.conversationId }, { it.key }, store = registry.store,
            followUps = registry.followUps) { c, g -> Run(c, g) }
        assertEquals(emptyList<QueuedFollowUp>(), recovered.takeReady("r"))
        assertFalse(recovered.followUps.contains("r"))
    }

    @Test fun capacityQueueKeepsDurableItemUntilRunOrCancellation() {
        limit = ParallelLimit(1, null)
        registry.tryStart("a", "occupy the parallel slot")
        val item = item("id-capacity", "b", "waiting for a parallel slot")
        registry.followUps.add(item)
        val queued = (registry.tryStart("b", item.text, followUp = item) as StartResult.Queued).run
        assertTrue(registry.followUps.contains("b"))
        assertEquals(RunPhase.Queued, registry.store.all().single { it.followUpId == item.id }.phase)
        assertTrue(registry.cancelIfQueued(queued))
        assertFalse(registry.followUps.contains("b"))
        assertEquals(emptyList<QueuedFollowUp>(), registry.takeReady("b"))
    }

    @Test fun failedDeferredSaveIsNotReportedAsQueued() {
        val failing = FollowUpQueue(object : FollowUpQueueStore {
            override fun load(): List<QueuedFollowUp> = emptyList()
            override fun save(items: List<QueuedFollowUp>) = error("disk full")
        })
        val center = TaskCenter({ limit }, { it.conversationId }, { it.key }, followUps = failing) { c, g -> Run(c, g) }
        center.tryStart("a", "now")
        // true makes the service take the protected retry path of persistFollowUp/startFollowUp, instead of claiming it is already queued.
        assertTrue(center.deferOrStart("a", "next one", "id-failed"))
        assertFalse(center.followUps.contains("a"))
        assertEquals(emptyList<QueuedFollowUp>(), center.takeReady("a"))
    }

    @Test fun capacityCancelDoesNotDropTheNextFollowUp() {
        limit = ParallelLimit(1, null)
        val a = (registry.tryStart("a", "one") as StartResult.Started).run
        val b = (registry.tryStart("b", "two") as StartResult.Queued).run
        registry.deferOrStart("b", "next one", "id-b")
        assertTrue(registry.cancelIfQueued(b))
        // After a task in the capacity queue is cancelled, the next item of its conversation should be able to be taken out
        assertEquals(listOf("id-b"), registry.takeReady("b").map { it.id })
        registry.onEnded(a)
    }
}

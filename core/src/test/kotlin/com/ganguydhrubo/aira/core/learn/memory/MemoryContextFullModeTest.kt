package com.ganguydhrubo.aira.core.learn.memory

import com.ganguydhrubo.aira.core.agent.TokenEstimate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Full memory injection (the product default: if it fits, nothing is dropped; only when it does not fit does it fall back to search).
 */
class MemoryContextFullModeTest {
    @Test fun fullGivesEveryActiveItem() {
        // No wording in common with the goal; search used to drop these
        val items = (1..12).map { mem("unrelated fact number ${it}: the user goes hiking at weekends") }
        val block = MemoryContext.build(items, goal = "order me some takeaway", lastUserTurn = null, mode = MemoryContext.Mode.Full)
        assertEquals(items.map { it.id }.toSet(), block.usedIds.toSet())
        assertEquals(12, block.usedIds.size)
    }

    @Test fun autoGivesEveryItemWhenItFits() {
        val items = (1..30).map { mem("fact number ${it}") }
        val block = MemoryContext.build(items, goal = "whatever", lastUserTurn = null, mode = MemoryContext.Mode.Auto)
        assertEquals(30, block.usedIds.size)
    }

    @Test fun autoFallsBackToRelevantWhenTooBig() {
        val filler = "x".repeat(240)
        // Only the first 8 are about takeaway: falling back to search should pick them, rather than giving none because every entry carries the same word
        val items = (1..120).map { mem("entry number ${it} $filler", keywords = if (it <= 8) listOf("takeaway") else emptyList()) }
        val block = MemoryContext.build(items, goal = "order takeaway", lastUserTurn = null, mode = MemoryContext.Mode.Auto)
        assertTrue(block.usedIds.size in 1..MemoryContext.MAX_RELEVANT)
        val message = block.message
        assertNotNull(message)
        assertTrue(TokenEstimate.of(message!!) <= MemoryContext.MAX_TOKENS)
    }

    @Test fun fullDropsOldestFactsBeforePinned() {
        val filler = "x".repeat(240)
        val pinned = mem("pinned home address is in Brooklyn $filler", pinned = true)
        val facts = (1..80).map { mem("entry number ${it} $filler") }
        val block = MemoryContext.build(facts + pinned, goal = "whatever", lastUserTurn = null, mode = MemoryContext.Mode.Full)
        assertTrue(pinned.id in block.usedIds)
        assertTrue(TokenEstimate.of(block.message!!) <= MemoryContext.FULL_MAX_TOKENS)
        assertTrue(block.usedIds.size < facts.size)
    }

    @Test fun pendingNeverInjected() {
        val pending = mem("a procedure not yet approved", kind = MemoryKind.procedure, status = MemoryStatus.pending)
        assertNull(MemoryContext.build(listOf(pending), "whatever", null, mode = MemoryContext.Mode.Full).message)
    }

    // In auto mode, procedures are all given too when they fit: cutting to the latest few by update time might drop the one needed this time
    @Test fun autoGivesEveryProcedureWhenItFits() {
        val procs = (1..6).map { mem("procedure $it", kind = MemoryKind.procedure) }
        val block = MemoryContext.build(procs, "whatever", null, mode = MemoryContext.Mode.Auto)
        assertEquals(procs.map { it.id }.toSet(), block.usedIds.toSet())
    }

    @Test fun fullKeepsProceduresCapped() {
        val procs = (1..6).map { mem("procedure $it", kind = MemoryKind.procedure) }
        val block = MemoryContext.build(procs, "whatever", null, mode = MemoryContext.Mode.Full)
        assertEquals(MemoryContext.MAX_PROCEDURES, block.usedIds.size)
    }
}

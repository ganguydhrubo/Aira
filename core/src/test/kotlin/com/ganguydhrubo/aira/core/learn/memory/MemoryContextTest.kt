package com.ganguydhrubo.aira.core.learn.memory

import com.ganguydhrubo.aira.core.agent.TokenEstimate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryContextTest {
    private fun numberedLines(message: String) = message.lines().filter { Regex("^\\d+\\. ").containsMatchIn(it) }

    @Test fun pinnedAlwaysIncluded() {
        val pinned = (1..6).map { mem("pinned thing number $it", pinned = true) }
        val block = MemoryContext.build(distractors(10) + pinned, goal = "what is the weather tomorrow", lastUserTurn = null)
        assertEquals(MemoryContext.MAX_PINNED, block.usedIds.size)
        assertTrue(block.usedIds.all { id -> pinned.any { it.id == id } })
    }

    // The heading handed to the task says "what the user told you": the entries Aira inferred itself are marked one by one as not said by the user
    @Test fun inferredMemoriesAreMarkedAsNotTheUsersWords() {
        val said = mem("The user does not want cilantro in takeaway")
        val own = mem("The user is often active around Maple Street").let { it.copy(source = it.source.copy(type = MemoryContext.INFERRED)) }
        val lines = numberedLines(MemoryContext.build(listOf(said, own), goal = "order takeaway", lastUserTurn = null, mode = MemoryContext.Mode.Full).message!!)
        assertTrue(lines.single { "Maple Street" in it }.endsWith("the user did not say this)"))
        assertTrue(lines.single { "cilantro" in it }.endsWith("The user does not want cilantro in takeaway"))
    }

    @Test fun pinnedPendingNotIncluded() {
        val p = mem("pinned but unapproved procedure", kind = MemoryKind.procedure, status = MemoryStatus.pending, pinned = true)
        assertNull(MemoryContext.build(listOf(p), goal = "whatever", lastUserTurn = null).message)
    }

    @Test fun relevantCappedAt8() {
        val relevant = (1..12).map { mem("takeaway habit number $it", keywords = listOf("takeaway")) }
        val block = MemoryContext.build(distractors(30) + relevant, goal = "order takeaway", lastUserTurn = null)
        assertEquals(MemoryContext.MAX_RELEVANT, block.usedIds.size)
        assertTrue(block.usedIds.all { id -> relevant.any { it.id == id } })
    }

    @Test fun proceduresOnlyApprovedAndCappedAt3() {
        val approved = (1..5).map { mem("compare shop number $it before ordering takeaway", kind = MemoryKind.procedure) }
        val pending = mem("use a coupon before ordering takeaway", kind = MemoryKind.procedure, status = MemoryStatus.pending)
        val fact = mem("takeaway goes to the office reception", keywords = listOf("takeaway"))
        val block = MemoryContext.build(distractors(20) + approved + pending + fact, goal = "ordering takeaway", lastUserTurn = null)
        val msg = block.message!!
        assertFalse(msg.contains("coupon"))
        assertEquals(MemoryContext.MAX_PROCEDURES, block.usedIds.count { id -> approved.any { it.id == id } })
        assertTrue(fact.id in block.usedIds)
        val procSection = msg.substringAfter("Ways of doing things the user approved (when they conflict with what the user says now, follow what they say now):")
        assertEquals(3, numberedLines(procSection).size)
        assertTrue(numberedLines(procSection).all { it.contains("compare") })
        assertFalse(msg.substringBefore("Ways of doing things the user approved").contains("compare"))
    }

    @Test fun pinnedProceduresCountTowardCap() {
        val pinnedProcs = (1..2).map { mem("pinned procedure $it", kind = MemoryKind.procedure, pinned = true) }
        val approved = (1..3).map { mem("compare shop number $it before ordering takeaway", kind = MemoryKind.procedure) }
        val block = MemoryContext.build(distractors(20) + pinnedProcs + approved, goal = "ordering takeaway", lastUserTurn = null)
        assertTrue(pinnedProcs.all { it.id in block.usedIds })
        assertEquals(1, block.usedIds.count { id -> approved.any { it.id == id } })
    }

    @Test fun budgetRespected() {
        val filler = "x".repeat(540)
        val relevant = (1..8).map { mem("takeaway $it $filler", keywords = listOf("takeaway")) }
        val pinned = (1..4).map { mem("pinned $it $filler", pinned = true) }
        val block = MemoryContext.build(distractors(20) + relevant + pinned, goal = "order takeaway", lastUserTurn = null)
        val msg = block.message!!
        assertTrue(TokenEstimate.of(msg) <= MemoryContext.MAX_TOKENS)
        // Pinned ones go last: all four pinned are there, only the relevant ones that fit remain
        assertTrue(pinned.all { it.id in block.usedIds })
        assertTrue(block.usedIds.size in 5..6)
    }

    @Test fun budgetDropsLowestScoreFirst() {
        val filler = "x".repeat(555)
        val strong = (1..3).map { mem("takeaway no cilantro $it $filler") }
        val weak = (1..5).map { mem("takeaway $it $filler", keywords = listOf("takeaway")) }
        val block = MemoryContext.build(distractors(20) + weak + strong, goal = "takeaway no cilantro", lastUserTurn = null)
        assertTrue(TokenEstimate.of(block.message!!) <= MemoryContext.MAX_TOKENS)
        assertTrue(strong.all { it.id in block.usedIds })
        assertTrue(block.usedIds.size < 8)
    }

    @Test fun singleMemoryOneSharedTermUsed() {
        val only = mem("The user likes coffee at weekends", keywords = listOf("coffee"))
        assertEquals(listOf(only.id), MemoryContext.build(listOf(only), goal = "buy a coffee", lastUserTurn = null).usedIds)
    }

    @Test fun belowMinScoreDropped() {
        // Every entry carries the same keyword: it counts as relevant, but the word has no discriminating power and the score is below the threshold
        val same = (1..60).map { mem("takeaway order number $it", keywords = listOf("takeaway")) }
        assertTrue(MemoryIndex(same).search("takeaway", 1).single().second < MemoryContext.MIN_SCORE)
        val block = MemoryContext.build(same, goal = "takeaway", lastUserTurn = null)
        assertNull(block.message)
        assertTrue(block.usedIds.isEmpty())
    }

    @Test fun lastUserTurnJoinsQuery() {
        val target = mem("The user's mom is saved as Mom in the chat app", keywords = listOf("mom", "chat"))
        val block = MemoryContext.build(distractors(10) + target, goal = "send it over", lastUserTurn = "send the photos to my mom")
        assertEquals(listOf(target.id), block.usedIds)
    }

    @Test fun headerSaysCurrentRequestWins() {
        val block = MemoryContext.build(distractors(10) + mem("No cilantro in takeaway"), goal = "order takeaway, extra cilantro this time", lastUserTurn = null)
        assertTrue(block.message!!.startsWith("Memories about the user (things the user told you; may be out of date; when they conflict with what the user says now, follow what they say now):"))
    }

    @Test fun proceduresOnlyBlockAlsoSaysCurrentRequestWins() {
        val block = MemoryContext.build(
            distractors(10) + mem("Compare prices before ordering takeaway", kind = MemoryKind.procedure), goal = "compare takeaway prices", lastUserTurn = null,
        )
        assertTrue(block.message!!.startsWith("Ways of doing things the user approved (when they conflict with what the user says now, follow what they say now):"))
    }

    @Test fun emptyGivesNull() {
        assertEquals(MemoryBlock(null, emptyList()), MemoryContext.build(emptyList(), goal = "order takeaway", lastUserTurn = null))
        assertNull(MemoryContext.build(distractors(10), goal = "order takeaway", lastUserTurn = null).message)
    }

    @Test fun usedIdsMatchListed() {
        val items = distractors(20) + listOf(
            mem("No cilantro in takeaway", keywords = listOf("takeaway")), mem("Takeaway goes to the office reception", keywords = listOf("takeaway")),
            mem("Pinned home address is in Brooklyn", pinned = true),
            mem("Compare prices before ordering takeaway", kind = MemoryKind.procedure),
        )
        val block = MemoryContext.build(items, goal = "ordering takeaway", lastUserTurn = null)
        val msg = block.message!!
        val listed = numberedLines(msg).map { it.substringAfter(". ") }
        val byId = items.associateBy { it.id }
        assertEquals(listed, block.usedIds.map { byId.getValue(it).content })
        assertEquals(4, block.usedIds.size)
    }
}

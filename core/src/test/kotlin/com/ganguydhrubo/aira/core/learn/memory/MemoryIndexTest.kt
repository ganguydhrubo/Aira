package com.ganguydhrubo.aira.core.learn.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryIndexTest {
    @Test fun tokenizeWordsLowercaseAndDigits() {
        assertEquals(listOf("use", "lyft", "100"), Tokenize.terms("Use Lyft, 100"))
        assertEquals(listOf("no", "cilantro"), Tokenize.terms("No cilantro", withUnigrams = true))
    }

    @Test fun singleSharedTermHitsWithOneItemAndWith499Distractors() {
        val target = mem("No cilantro in takeaway orders", keywords = listOf("takeaway"))
        assertEquals(target, MemoryIndex(listOf(target)).search("order takeaway", 8).single().first)
        val big = MemoryIndex(distractors(499) + target).search("order takeaway", 8)
        assertEquals(target, big.single().first)
        assertTrue(big.single().second >= MemoryContext.MIN_SCORE)
    }

    @Test fun singleRareTermWithoutKeywordNoHit() {
        // Only this one entry has "later", but it is not a keyword: not relevant
        val index = MemoryIndex(distractors(20) + mem("the user always pays with paypal later", keywords = listOf("paypal", "payment")))
        assertTrue(index.search("later maybe", 8).isEmpty())
        assertTrue(MemoryIndex(listOf(mem("no cilantro in takeaway orders"))).search("order takeaway", 8).isEmpty())
    }

    @Test fun stopTermOnlyNoHit() {
        val index = MemoryIndex(distractors(499) + mem("the user dislikes cilantro"))
        assertTrue(index.search("please help the user", 8).isEmpty())
    }

    @Test fun commonSingleTermNotRelevant() {
        val many = (1..60).map { mem("takeaway order number ${it} arrived") }
        assertTrue(MemoryIndex(many).search("takeaway", 8).isEmpty())
    }

    @Test fun singleWordKeywordMatches() {
        val target = mem("order bland food", keywords = listOf("spicy"))
        assertEquals(target, MemoryIndex(distractors(10) + target).search("nothing spicy please", 8).single().first)
    }

    @Test fun englishWordMatches() {
        val target = mem("no cilantro", keywords = listOf("cilantro"))
        val hits = MemoryIndex(distractors(10) + target).search("takeaway cilantro", limit = 3)
        assertEquals(target, hits.first().first)
        assertEquals(1, hits.size)
    }

    @Test fun keywordsBridgeSynonyms() {
        val target = mem("ordering food not spicy", keywords = listOf("takeaway", "taste"))
        val hits = MemoryIndex(distractors(10) + target).search("order takeaway", limit = 3)
        assertEquals(target, hits.single().first)
    }

    @Test fun pendingExcludedByDefault() {
        val pending = mem("compare prices before takeaway", kind = MemoryKind.procedure, status = MemoryStatus.pending, keywords = listOf("takeaway"))
        val index = MemoryIndex(distractors(5) + pending)
        assertTrue(index.search("takeaway", limit = 8).isEmpty())
        assertEquals(pending, index.search("takeaway", limit = 8, includePending = true).single().first)
    }

    @Test fun englishCaseInsensitive() {
        val target = mem("Use Lyft for rides", keywords = listOf("lyft"))
        val hits = MemoryIndex(distractors(5) + target).search("lyft", limit = 8)
        assertEquals(target, hits.single().first)
    }

    @Test fun rankedByScoreAndLimited() {
        val strong = mem("takeaway no cilantro no onions")
        val weak = mem("takeaway usually noodles")
        val hits = MemoryIndex(distractors(10) + weak + strong).search("takeaway no cilantro", limit = 1)
        assertEquals(listOf(strong), hits.map { it.first })
    }
}

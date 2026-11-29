package com.ganguydhrubo.aira.personal

import com.ganguydhrubo.aira.core.learn.memory.MemoryContext
import com.ganguydhrubo.aira.core.learn.memory.MemoryItem
import com.ganguydhrubo.aira.core.learn.memory.MemoryKind
import com.ganguydhrubo.aira.core.learn.memory.MemorySource
import com.ganguydhrubo.aira.core.learn.memory.MemoryStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalMemoryTextTest {
    private fun item(i: Int, content: String, type: String = "user_said", status: MemoryStatus = MemoryStatus.active, pinned: Boolean = false) = MemoryItem(
        id = "m$i", kind = MemoryKind.fact, content = content, keywords = emptyList(),
        source = MemorySource(type, atMs = 0L), status = status, pinned = pinned, createdAt = 0L, updatedAt = i.toLong(),
    )

    // Pinned first, newer first; unapproved ones are left out; for the item Aira inferred itself, the mark is at the front
    @Test fun ordersItemsAndMarksInferredOnesUpFront() {
        val text = personalMemoryText(listOf(
            item(1, "User likes drinking tea"),
            item(2, "User is often around the city centre", type = MemoryContext.INFERRED),
            item(3, "Pinned matter", pinned = true),
            item(4, "Practice not yet approved", status = MemoryStatus.pending),
        ))
        assertEquals(listOf("Pinned matter", PERSONAL_INFERRED_MARK + "User is often around the city centre", "User likes drinking tea"), text.lines())
    }

    // Packing up to the limit counts whole items: each item is either carried whole (an inferred one together with its mark) or not at all, never left as half an item that has lost "not stated by the user"
    @Test fun neverCutsAnItemOrItsMarkAtTheLimit() {
        val body = "x".repeat(200)
        // After 32 items of 200 characters each, an inferred one comes next: the old way cut the whole text at 6500 characters, leaving this one with only its first 68 characters and the mark cut off at the back
        val items = (1..32).map { item(100 - it, body) } + item(1, "z".repeat(200), type = MemoryContext.INFERRED) + (1..7).map { item(-it, body) }
        val text = personalMemoryText(items)
        assertTrue(text.length <= 6500)
        val lines = text.lines()
        assertTrue(lines.all { it == body || it == PERSONAL_INFERRED_MARK + "z".repeat(200) })
        assertFalse("An inferred item that does not fit is left out whole", lines.any { it.startsWith("z") })
        // With the limit relaxed a little the whole item is carried, mark in front
        assertTrue(personalMemoryText(items, max = 7000).lines().any { it == PERSONAL_INFERRED_MARK + "z".repeat(200) })
    }
}

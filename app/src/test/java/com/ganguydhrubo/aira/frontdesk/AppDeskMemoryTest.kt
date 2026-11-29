package com.ganguydhrubo.aira.frontdesk

import com.ganguydhrubo.aira.core.learn.memory.MemoryItem
import com.ganguydhrubo.aira.core.learn.memory.MemoryKind
import com.ganguydhrubo.aira.core.learn.memory.MemorySource
import com.ganguydhrubo.aira.core.learn.memory.MemoryStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch

class AppDeskMemoryTest {
    private fun item(id: String, content: String, keywords: List<String> = emptyList()) =
        MemoryItem(id, MemoryKind.preference, content, keywords, MemorySource("manual", atMs = 1), MemoryStatus.active, createdAt = 1, updatedAt = 1)

    @Test fun recallsMatchingItems() = runBlocking {
        val memory = AppDeskMemory({ true }, { listOf(item("a", "Likes a window seat", listOf("seat")), item("b", "Lives in Shanghai")) })
        assertEquals("- Likes a window seat", memory.recall("Book a ticket with a window seat"))
    }

    @Test fun switchedOffOrNothingFoundIsNull() = runBlocking {
        assertNull(AppDeskMemory({ false }, { listOf(item("a", "Likes a window seat", listOf("seat"))) }).recall("seat"))
        assertNull(AppDeskMemory({ true }, { listOf(item("a", "Lives in Shanghai")) }).recall("weather"))
    }

    @Test fun totalLengthIsCapped() = runBlocking {
        val items = (1..5).map { item("i$it", "Seat preference number ${it}" + "x".repeat(600), listOf("seat")) }
        val text = AppDeskMemory({ true }, { items }).recall("seat")!!
        assertTrue(text.length <= DESK_MEMORY_MAX_CHARS)
        assertTrue(text.isNotEmpty())
    }

    // When reading memory hangs only this part is missing, and it must not hold up the front desk.
    @Test fun hungLookupTimesOut() = runBlocking {
        val never = CountDownLatch(1)
        val memory = AppDeskMemory({ true }, { never.await(); emptyList() }, timeoutMs = 200)
        assertNull(memory.recall("seat"))
    }
}

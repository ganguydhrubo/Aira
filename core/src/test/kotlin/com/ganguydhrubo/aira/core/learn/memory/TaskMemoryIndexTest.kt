package com.ganguydhrubo.aira.core.learn.memory

import org.junit.Assert.assertEquals
import org.junit.Test

class TaskMemoryIndexTest {
    private fun task(
        id: String, goal: String = "goal$id", conclusion: String = "conclusion$id",
        apps: List<String> = emptyList(), sites: List<String> = emptyList(), createdAt: Long = 0L,
        labels: List<String> = emptyList(),
    ) = TaskMemory(id, goal, conclusion, apps, sites, createdAt, labels.map { TaskMemoryStep(0L, it, "raw text $it") })

    @Test fun keywordMatchesGoalConclusionAndStepLabels() {
        val items = listOf(
            task("a", goal = "Buy medicine for mom"),
            task("b", conclusion = "Bought the medicine for mom"),
            task("c", labels = listOf("Open the medicine app")),
            task("d", goal = "Book a hotel"),
        )
        val idx = TaskMemoryIndex(items)
        assertEquals(listOf("a", "b", "c"), idx.search("medicine", null, null, 10).map { it.id })
        assertEquals(listOf("d"), idx.search("hotel", null, null, 10).map { it.id })
    }

    @Test fun appFilterMatchesPackage() {
        val items = listOf(task("a", apps = listOf("com.shopapp")), task("b", apps = listOf("com.telegram")))
        assertEquals(listOf("a"), TaskMemoryIndex(items).search("", "com.shopapp", null, 10).map { it.id })
        assertEquals(emptyList<String>(), TaskMemoryIndex(items).search("", "com.none", null, 10).map { it.id })
    }

    @Test fun sinceKeepsOnlyNewerAndSortedNewestFirst() {
        val items = listOf(
            task("old", createdAt = 1_000L),
            task("mid", createdAt = 2_000L),
            task("new", createdAt = 3_000L),
        )
        val idx = TaskMemoryIndex(items)
        assertEquals(listOf("new", "mid"), idx.search("", null, 2_000L, 10).map { it.id })
        assertEquals(listOf("new", "mid", "old"), idx.search("", null, null, 10).map { it.id })
        assertEquals(listOf("new"), idx.search("", null, null, 1).map { it.id })
    }

    @Test fun hitKeepsCompactFields() {
        val m = task("a", goal = "goal", apps = listOf("com.x"), createdAt = 9L, labels = listOf("one", "two"))
        val h = TaskMemoryIndex.hit(m)
        assertEquals("a", h.id)
        assertEquals(listOf("com.x"), h.apps)
        assertEquals(2, h.steps)
        assertEquals(9L, h.createdAt)
    }
}

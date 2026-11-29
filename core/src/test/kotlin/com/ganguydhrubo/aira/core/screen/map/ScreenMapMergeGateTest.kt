package com.ganguydhrubo.aira.core.screen.map

import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.learn.replay.Anchors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenMapMergeGateTest {
    private fun at(beforePkg: String?, before: List<String>, afterPkg: String?, after: List<String>) = RunEvent.ActionTarget(
        atMs = 0, step = 1, tool = "tap", argsJson = "{}", target = null,
        before = Anchors(beforePkg, before), after = Anchors(afterPkg, after), effective = true,
    )

    private fun graph(app: String) = ScreenGraph(app, mapOf(
        "x" to ScreenNode(id = "x", app = app, anchors = mapOf("Text" to 1)),
    ))

    @Test fun wrongMergeDetectsSameStructureWithDifferentLabels() {
        val a = ScreenNode(id = "A", app = "x", anchors = mapOf("Home" to 1, "Settings" to 1))
        val b = ScreenNode(id = "B", app = "x", anchors = mapOf("Home" to 1, "Settings" to 1))
        val pairs = ScreenMapMergeGate.wrongMerge(listOf(a, b), mapOf("A" to "Alpha", "B" to "Beta"))
        assertTrue(pairs.isNotEmpty())
        // B was recognised as A
        assertEquals("A", pairs.first().second)
    }

    @Test fun wrongMergeEmptyWhenLabelsMissing() {
        val a = ScreenNode(id = "A", app = "x", anchors = mapOf("Home" to 1, "Settings" to 1))
        val b = ScreenNode(id = "B", app = "x", anchors = mapOf("Home" to 1, "Settings" to 1))
        assertTrue(ScreenMapMergeGate.wrongMerge(listOf(a, b), emptyMap()).isEmpty())
    }

    @Test fun wrongMergeEmptyWhenScreensResolveToThemselves() {
        val a = ScreenNode(id = "A", app = "x", anchors = mapOf("Home" to 1))
        val b = ScreenNode(id = "B", app = "x", anchors = mapOf("Settings" to 1))
        assertTrue(ScreenMapMergeGate.wrongMerge(listOf(a, b), mapOf("A" to "Alpha", "B" to "Beta")).isEmpty())
    }

    @Test fun wrongOwnerDetectsSameScreenUnderTwoApps() {
        val events = listOf(
            at("com.a", listOf("Home"), "com.a", listOf("Settings")),
            at("com.b", listOf("Home"), "com.b", listOf("Details")),
        )
        val graphs = mapOf("com.a" to graph("com.a"), "com.b" to graph("com.b"))
        assertEquals(listOf("Home"), ScreenMapMergeGate.wrongOwner(events, graphs))
    }

    @Test fun wrongOwnerEmptyWhenScreensWellOwned() {
        val events = listOf(
            at("com.a", listOf("Home"), "com.a", listOf("Settings")),
            at("com.b", listOf("Me"), "com.b", listOf("Details")),
        )
        val graphs = mapOf("com.a" to graph("com.a"), "com.b" to graph("com.b"))
        assertTrue(ScreenMapMergeGate.wrongOwner(events, graphs).isEmpty())
    }

    @Test fun wrongOwnerAllowsNullPackageAndNoGraph() {
        // Attribution to system/unknown (null package name) is allowed; a package name without a graph is not judged either
        val events = listOf(
            at(null, listOf("Home"), "com.a", listOf("Settings")),
            at("com.noGraph", listOf("Home"), "com.noGraph", listOf("Settings")),
        )
        val graphs = mapOf("com.a" to graph("com.a"))
        assertTrue(ScreenMapMergeGate.wrongOwner(events, graphs).isEmpty())
    }
}

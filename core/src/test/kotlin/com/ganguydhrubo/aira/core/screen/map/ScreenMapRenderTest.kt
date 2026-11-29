package com.ganguydhrubo.aira.core.screen.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenMapRenderTest {
    private fun graph(): ScreenGraph {
        val a = ScreenNode(id = "A", app = "x", anchors = mapOf("Home" to 1, "Settings" to 1),
            transitions = mapOf("a-b" to Transition("tap", "Settings", TransitionEffect.NAVIGATED, "B", 1)))
        val b = ScreenNode(id = "B", app = "x", anchors = mapOf("About phone" to 1))
        return ScreenGraph("x", mapOf("A" to a, "B" to b))
    }

    @Test fun renderPositionShowsCurrentScreen() {
        assertEquals("You are now on the 'Home, Settings' screen", ScreenMapRender.renderPosition(graph(), "A"))
    }

    @Test fun renderPositionUnknownIsEmpty() {
        assertEquals("", ScreenMapRender.renderPosition(graph(), null))
        assertEquals("", ScreenMapRender.renderPosition(graph(), "Missing screen"))
    }

    @Test fun renderMapListsScreensAndOutgoingEdges() {
        val s = ScreenMapRender.renderMap(graph(), "A")
        assertTrue(s.contains("Screens (2)"))
        assertTrue(s.contains("Home, Settings"))
        assertTrue(s.contains("About phone"))
        assertTrue(s.contains("Now on the 'Home, Settings' screen"))
        assertTrue(s.contains("tap 'Settings' -> About phone"))
    }

    @Test fun renderMapTruncatesToMaxChars() {
        assertTrue(ScreenMapRender.renderMap(graph(), "A", maxChars = 20).length <= 20)
    }

    @Test fun renderMapTruncatesScreenListToMaxScreens() {
        val nodes = (1..15).associate { i ->
            val id = "s$i"
            id to ScreenNode(id = id, app = "x", anchors = mapOf("Page${i.toString().padStart(2, '0')}" to 1))
        }
        val g = ScreenGraph("x", nodes)
        val s = ScreenMapRender.renderMap(g, "s1", maxScreens = 12)
        assertTrue(s.contains("Screens (15)")) // the total is still reported as 15
        assertFalse(s.contains("Page15")) // but the list is cut at 12, so the 15th is not there
    }

    @Test fun renderMapEmptyGraphIsEmpty() {
        assertEquals("", ScreenMapRender.renderMap(ScreenGraph("x", emptyMap()), null))
    }

    @Test fun renderMapForRecognizesCurrentScreen() {
        val s = ScreenMapRender.renderMapFor(graph(), setOf("Home", "Settings"))
        assertTrue(s!!.contains("Now on the 'Home, Settings' screen"))
        assertTrue(s.contains("tap 'Settings' -> About phone"))
    }

    @Test fun renderMapForUnrecognizedGivesListOnly() {
        val s = ScreenMapRender.renderMapFor(graph(), setOf("Other text"))
        assertTrue(s!!.contains("Screens (2)"))
        assertFalse(s.contains("Now on"))
    }

    @Test fun renderMapForNullGraphIsNull() {
        assertEquals(null, ScreenMapRender.renderMapFor(null, setOf("Home")))
        assertEquals(null, ScreenMapRender.renderMapFor(ScreenGraph("x", emptyMap()), setOf("Home")))
    }

    @Test fun renderMapForUnreadScreenIsNull() {
        assertEquals(null, ScreenMapRender.renderMapFor(graph(), null))
    }
}

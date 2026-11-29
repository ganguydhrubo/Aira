package com.ganguydhrubo.aira.core.screen.map

import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.learn.replay.Anchors
import com.ganguydhrubo.aira.core.learn.replay.Selector
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenMapBuilderTest {
    private fun nav(step: Int, tool: String, target: Selector?, before: Anchors, after: Anchors, effective: Boolean = true) =
        RunEvent.ActionTarget(atMs = step.toLong(), step = step, tool = tool, argsJson = "{}", target = target,
            before = before, after = after, effective = effective)

    @Test fun buildNavigatesBetweenTwoScreensDeterministically() {
        val app = "com.example.app"
        val a = Anchors(app, listOf("Home", "Settings"))
        val b = Anchors(app, listOf("About phone"))
        val events = listOf(
            nav(1, "phone_tap", Selector("button", "Settings", null, listOf(1, 2, 3, 4), 0), a, b),
            nav(2, "phone_back", null, b, a),
        )
        val builder = ScreenMapBuilder()
        val g1 = builder.apply("run1", events)
        val g2 = builder.apply("run1", events)

        // One graph, two screens
        assertEquals(setOf(app), g1.keys)
        val graph = g1.getValue(app)
        assertEquals(2, graph.nodes.size)

        val screenA = graph.nodes.values.first { it.anchors.containsKey("Home") }
        val screenB = graph.nodes.values.first { it.anchors.containsKey("About phone") }

        // Screen ids are deterministic: different structure gives a different id
        assertTrue(screenA.id != screenB.id)
        assertEquals(2, screenA.visits)
        assertEquals(2, screenB.visits)
        assertEquals("confirmed", screenA.status)
        assertEquals("confirmed", screenB.status)

        // Transition edges: A taps 'Settings' -> B (NAVIGATED); B Back -> A
        val aTrans = screenA.transitions.values.single()
        assertEquals("phone_tap", aTrans.action)
        assertEquals("Settings", aTrans.target)
        assertEquals(TransitionEffect.NAVIGATED, aTrans.effect)
        assertEquals(screenB.id, aTrans.to)
        assertEquals(1, aTrans.count)

        val bTrans = screenB.transitions.values.single()
        assertEquals("phone_back", bTrans.action)
        assertEquals(null, bTrans.target)
        assertEquals(TransitionEffect.NAVIGATED, bTrans.effect)
        assertEquals(screenA.id, bTrans.to)

        // Determinism: the same batch of events run twice serialises byte-identically
        val enc = Json { prettyPrint = false }
        val s1 = enc.encodeToString(g1.mapValues { it.value.nodes })
        val s2 = enc.encodeToString(g2.mapValues { it.value.nodes })
        assertEquals(s1, s2)
    }

    @Test fun classifiesLeftAppAndStateChangeEffects() {
        val app = "com.example.app"
        val other = "com.other.app"
        val home = Anchors(app, listOf("Home"))
        val detail = Anchors(app, listOf("Details"))
        val foreign = Anchors(other, listOf("OtherApp"))

        val events = listOf(
            nav(1, "phone_tap", Selector("button", "Details", null, listOf(0, 0, 1, 1), 0), home, detail, effective = true),
            nav(2, "phone_tap", Selector("button", "Share", null, listOf(0, 0, 1, 1), 0), detail, foreign, effective = true),
        )
        val graphs = ScreenMapBuilder().apply("run2", events)
        val graph = graphs.getValue(app)
        val homeNode = graph.nodes.values.first { it.anchors.containsKey("Home") }
        val detailNode = graph.nodes.values.first { it.anchors.containsKey("Details") }

        // Navigation that changes screen
        assertEquals(TransitionEffect.NAVIGATED, homeNode.transitions.values.single().effect)
        assertEquals(detailNode.id, homeNode.transitions.values.single().to)
        // Jump to another app -> LEFT_APP, with to empty
        assertEquals(TransitionEffect.LEFT_APP, detailNode.transitions.values.single().effect)
        assertEquals(null, detailNode.transitions.values.single().to)
        // The other app gets a graph of its own
        assertNotNull(graphs[other])
    }

    @Test fun stateChangeSameScreenAddsStateChangedEdge() {
        val app = "com.example.app"
        val home = Anchors(app, listOf("Home", "Switch"))
        val events = listOf(
            nav(1, "phone_tap", Selector("switch", "Switch", null, listOf(0, 0, 1, 1), 0), home, home, effective = true),
        )
        val graphs = ScreenMapBuilder().apply("run3", events)
        val node = graphs.getValue(app).nodes.values.single()
        assertEquals(1, node.transitions.size)
        val t = node.transitions.values.single()
        assertEquals(TransitionEffect.STATE_CHANGED, t.effect)
        assertEquals(node.id, t.to)
    }
}

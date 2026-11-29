package com.ganguydhrubo.aira.core.screen.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** An in-memory screen graph store that records writes, and can be configured so that save throws. */
private class MemStore(private val graphs: MutableMap<String, ScreenGraph> = mutableMapOf()) : ScreenMapStore {
    var failSave = false
    override fun load(app: String) = graphs[app]
    override fun save(app: String, graph: ScreenGraph) {
        if (failSave) throw RuntimeException("write failed")
        graphs[app] = graph
    }
    override fun apps() = graphs.keys.toList()
}

class ScreenMapGrowerTest {
    private fun node(id: String, app: String, anchors: Map<String, Int>) =
        ScreenNode(id = id, app = app, anchors = anchors)

    @Test fun growMergesFragmentIntoStoredGraph() {
        val store = MemStore(mutableMapOf(
            "p.a" to ScreenGraph("p.a", mapOf("home" to node("home", "p.a", mapOf("Home" to 2)))),
        ))
        val fragment = ScreenGraph("p.a", mapOf(
            "home" to node("home", "p.a", mapOf("Home" to 1, "Me" to 1)),
            "editor" to node("editor", "p.a", mapOf("New note" to 1)),
        ))
        ScreenMapGrower.grow(store, mapOf("p.a" to fragment))
        val g = store.load("p.a")!!
        assertEquals(setOf("home", "editor"), g.nodes.keys)
        assertEquals(mapOf("Home" to 3, "Me" to 1), g.nodes["home"]!!.anchors)
    }

    @Test fun growCreatesGraphWhenNoneStored() {
        val store = MemStore()
        ScreenMapGrower.grow(store, mapOf("p.a" to ScreenGraph("p.a", mapOf("home" to node("home", "p.a", mapOf("Home" to 1))))))
        assertNotNull(store.load("p.a"))
    }

    @Test fun growSkipsEmptyFragment() {
        val store = MemStore()
        ScreenMapGrower.grow(store, mapOf("p.a" to ScreenGraph("p.a", emptyMap())))
        assertNull(store.load("p.a"))
    }

    @Test fun growLeavesOtherAppsUntouched() {
        val store = MemStore(mutableMapOf("p.other" to ScreenGraph("p.other", mapOf("x" to node("x", "p.other", mapOf("Text" to 1))))))
        ScreenMapGrower.grow(store, mapOf("p.a" to ScreenGraph("p.a", mapOf("home" to node("home", "p.a", mapOf("Home" to 1))))))
        assertEquals(1, store.load("p.other")!!.nodes.size)
    }
}

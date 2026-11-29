package com.ganguydhrubo.aira.core.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Q1 prototype verification: can the stable key (contentKey = role|name) "recognise the same item and skip those done" across snapshots.
 *
 * The element structure follows real screen-read results (ref/role/name/center/bounds); here only ref/role/name are read -- center/bounds
 * belong to the locating of a real tap and take no part in the de-duplication key. The "reshuffled ref" between snapshots simulates real behaviour (refs are reassigned on every screen read).
 */
class EachCursorTest {

    private val cursor = EachCursor()

    private fun el(ref: String, role: String, name: String): JsonObject = buildJsonObject {
        put("ref", JsonPrimitive(ref))
        put("role", JsonPrimitive(role))
        put("name", JsonPrimitive(name))
    }

    /** The same list read twice: all refs are reshuffled, but contentKey is consistent across snapshots. */
    @Test
    fun refsChangeAcrossSnapshotsButContentKeysStayStable() {
        val first = cursor.match(
            listOf(el("@e1", "ViewGroup", "Java Engineer"), el("@e2", "ViewGroup", "Product Manager"), el("@e3", "ViewGroup", "Operations")),
            role = "ViewGroup", text = null,
        )
        val second = cursor.match(
            listOf(el("@e9", "ViewGroup", "Java Engineer"), el("@e4", "ViewGroup", "Product Manager"), el("@e7", "ViewGroup", "Operations")),
            role = "ViewGroup", text = null,
        )
        // The ref changed (which is exactly why ref cannot be used as the key)
        assertEquals(listOf("@e1", "@e2", "@e3"), first.map { it.ref })
        assertEquals(listOf("@e9", "@e4", "@e7"), second.map { it.ref })
        // But the stable key is consistent across snapshots
        assertEquals(first.map { it.contentKey }, second.map { it.contentKey })
        assertEquals(listOf("ViewGroup|Java Engineer", "ViewGroup|Product Manager", "ViewGroup|Operations"), first.map { it.contentKey })
    }

    /** Items with the same name are told apart by ordinal within the same snapshot, with no repeats and no misses. */
    @Test
    fun identicalNamesGetOrdinalWithinSnapshot() {
        val items = cursor.match(
            listOf(el("@e1", "ViewGroup", "Operations"), el("@e2", "ViewGroup", "Operations"), el("@e3", "ViewGroup", "Product Manager")),
            role = "ViewGroup", text = null,
        )
        // The contentKey is the same (the content cannot be told apart), and ordinal is the only way to tell them apart within one screen
        assertEquals(listOf("ViewGroup|Operations", "ViewGroup|Operations", "ViewGroup|Product Manager"), items.map { it.contentKey })
        assertEquals(listOf(0, 1, 0), items.map { it.ordinal })
    }

    /** Filter items by text: only match those with the keyword in the name, and ignore the rest. */
    @Test
    fun matchFiltersByText() {
        val items = cursor.match(
            listOf(el("@e1", "Button", "Say hi"), el("@e2", "ViewGroup", "Java Engineer · Say hi"), el("@e3", "Button", "Say hi")),
            role = "Button", text = "Say hi",
        )
        assertEquals(listOf("@e1", "@e3"), items.map { it.ref })
        assertEquals(listOf(0, 1), items.map { it.ordinal })
    }

    /** The tap must land on the tappable ancestor: actionRef takes priority over the node's own ref (when a non-tappable text node is hit, the ref is the non-tappable one). */
    @Test
    fun actionRefPreferredOverOwnRef() {
        val items = cursor.match(
            listOf(buildJsonObject {
                put("ref", JsonPrimitive("@t1"))
                put("actionRef", JsonPrimitive("@e1"))
                put("role", JsonPrimitive("TextView"))
                put("name", JsonPrimitive("Say hi"))
            }),
            role = null, text = null,
        )
        assertEquals(listOf("@e1"), items.map { it.ref })
    }
}

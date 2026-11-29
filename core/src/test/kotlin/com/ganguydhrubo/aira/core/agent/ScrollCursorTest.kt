package com.ganguydhrubo.aira.core.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Q2 prototype verification: when scrolling to find more (reveal), contentKey is still stable and it can stop at the bottom; ordinal depends on position and cannot be used as a cross-screen key.
 *
 * Simulates a scrollable list: `views` are the elements read screen by screen during scrolling (each scroll moves the window down and reveals new items).
 */
class ScrollCursorTest {

    private fun el(ref: String, role: String, name: String): JsonObject = buildJsonObject {
        put("ref", JsonPrimitive(ref))
        put("role", JsonPrimitive(role))
        put("name", JsonPrimitive(name))
    }

    private fun view(vararg names: String): List<JsonObject> =
        names.mapIndexed { i, n -> el("@e${i + 1}", "ViewGroup", n) }

    /** Drive one pass: the cursor decides to do or scroll, and returns the processing order, the final done set and the last step. */
    private fun simulate(views: List<List<JsonObject>>, role: String?, text: String?): Triple<List<String>, Set<String>, ScrollCursor.Step> {
        val cursor = ScrollCursor(role, text)
        val order = mutableListOf<String>()
        var idx = 0
        var justScrolled = false
        var final: ScrollCursor.Step = ScrollCursor.Step.Scroll
        repeat(1000) {
            if (idx >= views.size) return Triple(order, cursor.done.toSet(), ScrollCursor.Step.Scroll)
            when (val s = cursor.advance(views[idx], justScrolled)) {
                is ScrollCursor.Step.DoNext -> {
                    order += s.item.contentKey
                    cursor.finish(s.item)
                    justScrolled = false
                }
                ScrollCursor.Step.Scroll -> { idx++; justScrolled = true }
                ScrollCursor.Step.End -> { final = s; return Triple(order, cursor.done.toSet(), final) }
            }
        }
        return Triple(order, cursor.done.toSet(), final)
    }

    /** A list of 5 items with unique content: do each one, scroll to the bottom, and stop precisely. */
    @Test
    fun revealsAndStopsAtEnd() {
        val views = listOf(view("A", "B", "C"), view("B", "C", "D"), view("C", "D", "E"), view("D", "E"))
        val (order, done, final) = simulate(views, "ViewGroup", null)

        // Each exactly once, in visible order A->E; A/B/C that scrolled off the screen are not redone
        assertEquals(listOf("ViewGroup|A", "ViewGroup|B", "ViewGroup|C", "ViewGroup|D", "ViewGroup|E"), order)
        assertEquals(5, done.size)
        assertTrue(final is ScrollCursor.Step.End)
    }

    /** Items with the same name (the same contentKey) converge to "do once" -- the element information is not enough to tell two same-named items apart across scrolls, which is a known boundary. */
    @Test
    fun identicalContentCollapsesToOnce() {
        val cursor = ScrollCursor("ViewGroup", null)
        val two = listOf(el("@e1", "ViewGroup", "Operations"), el("@e2", "ViewGroup", "Operations"))

        val s1 = cursor.advance(two, false)
        assertTrue(s1 is ScrollCursor.Step.DoNext)
        cursor.finish((s1 as ScrollCursor.Step.DoNext).item)

        // The second same-named item's contentKey is already done, so it is skipped as "done"; the real fix is finer item matching (making contentKey unique)
        val s2 = cursor.advance(two, false)
        assertTrue(s2 is ScrollCursor.Step.Scroll)
        assertEquals(setOf("ViewGroup|Operations"), cursor.done)
    }

    /** ordinal depends on position: after one same-named item scrolls off, the remaining one's ordinal goes from 1 to 0, so it cannot be used as a cross-screen key. */
    @Test
    fun ordinalIsNotStableAcrossScroll() {
        val cursor = EachCursor()
        val first = cursor.match(listOf(el("@e1", "ViewGroup", "Operations"), el("@e2", "ViewGroup", "Operations"), el("@e3", "ViewGroup", "C")), "ViewGroup", null)
        assertEquals(listOf(0, 1, 0), first.map { it.ordinal })

        // After scrolling: the first "Operations" scrolls off the screen, and the remaining "Operations" has ordinal 0 (the position changed, and the key changes with it)
        val after = cursor.match(listOf(el("@e9", "ViewGroup", "Operations"), el("@e4", "ViewGroup", "C")), "ViewGroup", null)
        assertEquals(listOf(0, 0), after.map { it.ordinal })
        // But contentKey did not change -- it is the cross-screen identity
        assertEquals(listOf("ViewGroup|Operations", "ViewGroup|C"), after.map { it.contentKey })
    }
}

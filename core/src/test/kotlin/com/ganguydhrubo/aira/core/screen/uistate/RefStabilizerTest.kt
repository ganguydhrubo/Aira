package com.ganguydhrubo.aira.core.screen.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RefStabilizerTest {
    private var port = 0

    /** The port renumbers from @e1 on every read and the snapshotId is random, just like the real port. */
    private fun shot(vararg els: Triple<String, Int, Int>, pkg: String = "com.x", width: Int = 1000, height: Int = 2000, list: Boolean = false,
                     rid: (String) -> String? = { null }): ScreenSnapshot {
        port++
        val items = els.mapIndexed { i, (name, x, y) ->
            UiElement("@e${i + 1}", "button", name, x, y, listOf(0, 0, 10, 10), rid(name), true, false, false)
        }
        // list: below the top is a scrollable list, and elements at the top (y < 100 px) are not in the list
        val pane = UiElement("@e${items.size + 1}", "list", "", width / 2, height / 2, listOf(0, 100, 999, 999), null, false, false, true)
        return ScreenSnapshot("port$port", pkg, if (list) items + pane else items, width, height)
    }

    private fun el(name: String, x: Int = 500, y: Int = 500) = Triple(name, x, y)
    private fun ModelSnapshot.ref(name: String) = elements.single { it.name == name }.ref
    private fun ModelSnapshot.refs(name: String) = elements.filter { it.name == name }.map { it.ref }

    @Test fun snapshotIdsCarryThePrefix() {
        val st = RefStabilizer("w")
        val a = st.next(shot(el("Search", 500, 100)))
        assertEquals("w1", a.snapshotId)
        assertTrue(st.resolve(a.ref("Search"), "w1") is Resolved.Current)
        // A same-numbered ref with another prefix does not belong to this screen
        assertEquals(Resolved.Stale(StaleCause.SnapshotUnknown), st.resolve(a.ref("Search"), "p1"))
    }

    @Test fun unchangedElementKeepsRef() {
        val st = RefStabilizer()
        val a = st.next(shot(el("Search", 500, 100), el("Back", 50, 100)))
        val b = st.next(shot(el("Back", 50, 100), el("New", 300, 300), el("Search", 500, 100)))
        assertEquals("s1", a.snapshotId); assertEquals("s2", b.snapshotId)
        assertEquals(a.ref("Search"), b.ref("Search"))
        assertEquals(a.ref("Back"), b.ref("Back"))
        // Model ref maps to the port ref of this screen
        assertEquals("@e3", b.toPort[b.ref("Search")])
        assertEquals("@e1", b.toPort[b.ref("Back")])
        assertEquals("@e3", b.ref("New"))
    }

    @Test fun movedWithin15PercentKeepsRef() {
        val st = RefStabilizer()
        val a = st.next(shot(el("OK", 500, 500)))
        val b = st.next(shot(el("OK", 500, 640))) // 140 <= 15% of screen width 1000
        assertEquals(a.ref("OK"), b.ref("OK"))
    }

    @Test fun movedFartherGetsNewRef() {
        val st = RefStabilizer()
        val a = st.next(shot(el("OK", 500, 500)))
        val b = st.next(shot(el("OK", 500, 700)))
        assertNotEquals(a.ref("OK"), b.ref("OK"))
    }

    @Test fun keyIncludesResourceId() {
        val st = RefStabilizer()
        val a = st.next(shot(el("OK"), rid = { "a:id/ok" }))
        val b = st.next(shot(el("OK"), rid = { "a:id/other" }))
        assertNotEquals(a.ref("OK"), b.ref("OK"))
    }

    @Test fun duplicateKeysNeverKeepRefs() {
        val st = RefStabilizer()
        val a = st.next(shot(el("Follow", 800, 300), el("Follow", 800, 600), el("Title", 500, 50)))
        // After scrolling one row, the same position is already the "Follow" of another row
        val b = st.next(shot(el("Follow", 800, 300), el("Follow", 800, 600), el("Title", 500, 50)))
        val old = a.refs("Follow").toSet()
        assertTrue(b.refs("Follow").none { it in old })
        assertEquals(2, b.refs("Follow").toSet().size)
        assertEquals(a.ref("Title"), b.ref("Title"))
        // Unique on one side and repeated on the other: also not kept
        val c = st.next(shot(el("Follow", 800, 300)))
        assertTrue(c.ref("Follow") !in b.refs("Follow"))
        val d = st.next(shot(el("Follow", 800, 300), el("Follow", 800, 600)))
        assertTrue(d.refs("Follow").none { it == c.ref("Follow") })
    }

    @Test fun unnamedElementsWithoutResourceIdNeverKeepRefs() {
        val st = RefStabilizer()
        val a = st.next(shot(el("", 500, 500)))
        val b = st.next(shot(el("", 500, 500)))
        assertNotEquals(a.elements.single().ref, b.elements.single().ref)
    }

    @Test fun retiredRefNeverReused() {
        val st = RefStabilizer()
        val a = st.next(shot(el("One", 100, 100), el("Two", 200, 200), el("Three", 300, 300)))
        assertEquals("@e3", a.ref("Three"))
        val b = st.next(shot(el("One", 100, 100), el("Two", 200, 200)))
        val c = st.next(shot(el("One", 100, 100), el("Two", 200, 200), el("Four", 300, 300), el("Three", 300, 300)))
        assertTrue(b.elements.none { it.ref == "@e3" })
        assertNotEquals("@e3", c.ref("Four"))
        assertNotEquals("@e3", c.ref("Three")) // after retirement it is a new ref when it reappears
        val all = c.elements.map { it.ref }
        assertEquals(all.size, all.toSet().size)
    }

    @Test fun currentSnapshotResolvesWithoutRelocation() {
        val st = RefStabilizer()
        val a = st.next(shot(el("One", 100, 100), el("Two", 200, 200)))
        val r = st.resolve(a.ref("Two"), "s1") as Resolved.Current
        assertEquals("@e2", r.portRef); assertEquals(a.port.snapshotId, r.portSnapshotId); assertFalse(r.relocated)
    }

    @Test fun olderSnapshotRefStillCurrentIsRelocated() {
        val st = RefStabilizer()
        val a = st.next(shot(el("One", 100, 100), el("Two", 200, 200)))
        val b = st.next(shot(el("One", 100, 100), el("Two", 200, 260), el("Zero", 50, 900)))
        val r = st.resolve(a.ref("Two"), "s1") as Resolved.Current
        assertEquals("@e2", r.portRef)
        assertEquals(b.port.snapshotId, r.portSnapshotId)
        assertTrue(r.relocated)
    }

    @Test fun retiredRefIsStale() {
        val st = RefStabilizer()
        val a = st.next(shot(el("One", 100, 100), el("Two", 200, 200)))
        st.next(shot(el("Two", 200, 200)))
        assertEquals(Resolved.Stale(StaleCause.RefRetired), st.resolve(a.ref("One"), "s1"))
        assertEquals(Resolved.Stale(StaleCause.RefRetired), st.resolve(a.ref("One"), "s2"))
    }

    @Test fun refNotInGivenSnapshotOrUnknownSnapshotIsStale() {
        val st = RefStabilizer()
        st.next(shot(el("One", 100, 100)))
        val b = st.next(shot(el("One", 100, 100), el("Two", 200, 200)))
        // @e2 only exists from the second screen: pairing it with the first screen's snapshotId does not hold
        assertEquals(Resolved.Stale(StaleCause.RefNotInSnapshot), st.resolve(b.ref("Two"), "s1"))
        assertEquals(Resolved.Stale(StaleCause.SnapshotUnknown), st.resolve(b.ref("One"), "s9"))
        assertEquals(Resolved.Stale(StaleCause.SnapshotUnknown), st.resolve(b.ref("One"), "port2"))
        assertEquals(Resolved.Stale(StaleCause.RefRetired), st.resolve("@e99", "s2"))
    }

    @Test fun evictedSnapshotTakesPriorityOverRefState() {
        val st = RefStabilizer()
        val a = st.next(shot(el("One", 100, 100), el("Two", 200, 200), el("Old", 300, 300)))
        val retired = a.ref("Old")
        st.next(shot(el("One", 100, 100), el("Two", 200, 200)))
        repeat(18) { st.next(shot(el("One", 100, 100), el("Two", 200, 200))) }
        // s1 is the oldest screen still kept: ref states can still be told apart, and a normal old ref can still be translated.
        assertTrue(st.resolve(a.ref("Two"), "s1") is Resolved.Current)
        assertEquals(Resolved.Stale(StaleCause.RefRetired), st.resolve(retired, "s1"))
        assertEquals(Resolved.Stale(StaleCause.RefRetired), st.resolve("@e99", "s1"))
        st.next(shot(el("One", 100, 100), el("Two", 200, 200)))
        // After s1 is trimmed, it is impossible to know which refs there were then: snapshot_unknown takes precedence over unknown/retired refs.
        assertEquals(Resolved.Stale(StaleCause.SnapshotUnknown), st.resolve(retired, "s1"))
        assertEquals(Resolved.Stale(StaleCause.SnapshotUnknown), st.resolve("@e99", "s1"))
    }

    @Test fun singleSameNameNewRowGetsNewRef() {
        // There is only one "Follow" in the list; after scrolling the "Follow" of another row moves nearby: the user name in front changed, so it is not the same one
        val st = RefStabilizer()
        val a = st.next(shot(el("Alice", 300, 500), el("Follow", 800, 500)))
        val b = st.next(shot(el("Bob", 300, 520), el("Follow", 800, 520)))
        assertNotEquals(a.ref("Follow"), b.ref("Follow"))
    }

    @Test fun listItemKeptOnlyInPlaceOnUnscrolledPage() {
        val st = RefStabilizer()
        val a = st.next(shot(el("Title", 500, 50), el("Search", 900, 50), el("Follow", 800, 500), list = true))
        val b = st.next(shot(el("Title", 500, 50), el("Search", 900, 50), el("Follow", 800, 500), list = true))
        assertEquals(a.ref("Follow"), b.ref("Follow"))
        // Same context, moved less than 15%, but in a list: it may have scrolled to another row already, so not kept
        val c = st.next(shot(el("Title", 500, 50), el("Search", 900, 50), el("Follow", 800, 600), list = true))
        assertNotEquals(b.ref("Follow"), c.ref("Follow"))
        assertEquals(b.ref("Title"), c.ref("Title"))
    }

    @Test fun sameButtonNewDialogGetsNewRef() {
        val st = RefStabilizer()
        val a = st.next(shot(el("Delete this record?", 500, 900), el("OK", 500, 1100)))
        val b = st.next(shot(el("Log out?", 500, 900), el("OK", 500, 1100)))
        assertNotEquals(a.ref("OK"), b.ref("OK"))
    }

    @Test fun chatSwitchSendGetsNewRef() {
        val st = RefStabilizer()
        val a = st.next(shot(el("Alice", 500, 60), el("Hello", 300, 800), el("Send", 900, 1900)))
        val b = st.next(shot(el("Bob", 500, 60), el("See you", 300, 800), el("Send", 900, 1900)))
        assertNotEquals(a.ref("Send"), b.ref("Send"))
    }

    @Test fun foregroundAppChangeGivesAllNewRefs() {
        val st = RefStabilizer()
        val a = st.next(shot(el("Search", 500, 100), el("Back", 50, 100)))
        val b = st.next(shot(el("Search", 500, 100), el("Back", 50, 100), pkg = "com.y"))
        assertTrue(b.elements.none { e -> a.elements.any { it.ref == e.ref } })
    }

    @Test fun shiftLimitUsesShortSide() {
        // Landscape: width 2000, height 1000, the limit is 150 and not 300
        val st = RefStabilizer()
        val a = st.next(shot(el("OK", 500, 300), width = 2000, height = 1000))
        val b = st.next(shot(el("OK", 500, 500), width = 2000, height = 1000))
        assertNotEquals(a.ref("OK"), b.ref("OK"))
    }

    @Test fun cumulativeShiftFromOldSnapshotIsStale() {
        // Each screen moves 100 (all within 150, the ref is kept), but counting from the first screen it has moved 300
        val st = RefStabilizer()
        val a = st.next(shot(el("OK", 500, 500)))
        st.next(shot(el("OK", 500, 600)))
        st.next(shot(el("OK", 500, 700)))
        val d = st.next(shot(el("OK", 500, 800)))
        assertEquals(a.ref("OK"), d.ref("OK"))
        assertEquals(Resolved.Stale(StaleCause.ElementMoved), st.resolve(a.ref("OK"), "s1"))
        assertTrue(st.resolve(a.ref("OK"), "s3") is Resolved.Current)
    }
}

package com.ganguydhrubo.aira.core.screen.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ScreenNodeTest {
    @Test fun screenIdIsDeterministicAndStable() {
        val a = ScreenId.of("com.example.app", "About phone|Settings")
        val b = ScreenId.of("com.example.app", "About phone|Settings")
        assertEquals(a, b) // the same input twice gives the same
        assertEquals(16, a.length) // 16 hex
        assertNotEquals(ScreenId.of("com.example.app", "About phone|Settings"), ScreenId.of("com.other.app", "About phone|Settings")) // different app
        assertNotEquals(ScreenId.of("com.example.app", "About phone|Settings"), ScreenId.of("com.example.app", "About phone|Settings|More")) // different signature
        assertEquals(a, ScreenId.of("com.example.app", "About phone|Settings")) // stable, does not change with time
    }

    @Test fun codecRoundTrips() {
        val n = ScreenNode(
            id = ScreenId.of("com.example.app", "About phone|Settings"),
            app = "com.example.app",
            name = "",
            anchors = mapOf("About phone" to 3, "Settings" to 1),
            levels = emptyMap(),
            transitions = mapOf("k" to Transition("click", "Settings", TransitionEffect.NAVIGATED, "abc123", 2, 0)),
            visits = 5,
            status = "confirmed",
        )
        assertEquals(n, ScreenNodeCodec.decode(ScreenNodeCodec.encode(n)))
    }

    @Test fun transitionKeyUsesTupleNotCounters() {
        val a = Transition("click", "Settings", TransitionEffect.NAVIGATED, "target", count = 1, offTrack = 0)
        val b = Transition("click", "Settings", TransitionEffect.NAVIGATED, "target", count = 9, offTrack = 3)
        assertEquals(a.key(), b.key()) // the same (action, target, effect, destination screen) is one edge, with count/off-track counted separately
        val c = Transition("click", "Back", TransitionEffect.NAVIGATED, "target", count = 1)
        assertNotEquals(a.key(), c.key()) // a different target gives a different edge
    }
}

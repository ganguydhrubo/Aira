package com.ganguydhrubo.aira.core.learn.replay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RouteSlotsTest {
    private fun route(template: String, slots: Int) = Route("r", template, slots, emptyList(), emptyMap(), emptyList(), lastUsedMs = 0)

    @Test fun bindsExactOriginalTextAndOutOfOrderSlotNumbers() {
        assertEquals(listOf("hello world", "Sam Smith"),
            RouteSlots.extract(route("send {2} a message saying {1}", 2), "send Sam Smith a message saying hello world"))
        assertEquals(emptyList<String>(), RouteSlots.extract(route("open settings", 0), "open  settings"))
    }

    @Test fun preservesLeadingAndTrailingWhitespaceInsideOriginalParameterSpans() {
        val content = "    indented\n"
        assertEquals(listOf(content), RouteSlots.extract(route("write the following into notes: {1}", 1),
            "write the following into notes: $content"))
        assertEquals(listOf("\n  hello world\n", "Sam"), RouteSlots.extract(route("send {2} the text \"{1}\"", 2),
            "send Sam the text \"\n  hello world\n\""))
        assertEquals(listOf("  hello  "), RouteSlots.extract(route("write{1}then save", 1), "write  hello  then save"))
    }

    @Test fun changedWhitespaceInFixedSegmentsFallsBackInsteadOfGuessingBoundaries() {
        assertNull(RouteSlots.extract(route("in Notes write{1}", 1), "inNotes writesomething"))
        assertNull(RouteSlots.extract(route("write{1}then  save", 1), "writecontentthen save"))
        assertNull(RouteSlots.extract(route("write{1} {2}", 2), "writecontent other"))
    }

    @Test fun ambiguousBoundariesAndRepeatedValuesAreNotGuessed() {
        assertNull(RouteSlots.extract(route("send {1} a message saying {2}", 2), "send Sam a message saying Joe a message saying hello"))
        assertNull(RouteSlots.extract(route("send {1} a message saying {2}", 2), "send good a message saying good"))
        assertNull(RouteSlots.extract(route("write{1}{2}", 2), "writeabc"))
        assertNull(RouteSlots.extract(route("write{1}then{1}", 1), "writeAthenA"))
    }

    @Test fun rejectsMissingBoundariesExtraInstructionsAndExcessiveSearch() {
        assertNull(RouteSlots.extract(route("open settings", 0), "open settings and turn off bluetooth"))
        assertNull(RouteSlots.extract(route("write{1}then save", 1), "writestuffthen save and delete"))
        assertNull(RouteSlots.extract(route("write{1}", 1), "write"))
        assertNull(RouteSlots.extract(route("write{1}", 1), "write" + "a".repeat(8_001)))
        assertNull(RouteSlots.extract(route("write{1}then{2}save", 2), "writestuff" + "then".repeat(200)))
    }
}

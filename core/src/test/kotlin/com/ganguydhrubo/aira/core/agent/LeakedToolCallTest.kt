package com.ganguydhrubo.aira.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LeakedToolCallTest {
    // As with the real tool list, tool names that are also common words, such as wait and find, are placed first
    private val tools = listOf("wait", "find", "ask_user", "web_read_page", "phone_observe")

    /** A call in XML form that the server did not parse, which came back as body text as it was. */
    @Test fun xmlStyleCallIsFound() {
        val text = "<tool_call>\n<function=ask_user>\n<parameter=question>\nLet me confirm first: do you want to open an account, or learn about the call auction?\n</parameter>\n</function>\n</tool_call>"
        assertEquals("ask_user", LeakedToolCall.find(text, tools))
    }

    @Test fun jsonStyleCallIsFound() {
        val text = "<tool_call>\n{\"name\": \"web_read_page\", \"arguments\": {}}\n</tool_call>"
        assertEquals("web_read_page", LeakedToolCall.find(text, tools))
    }

    @Test fun otherMarkersAreFound() {
        assertEquals("phone_observe", LeakedToolCall.find("[TOOL_CALLS][{\"name\": \"phone_observe\", \"arguments\": {}}]", tools))
        assertEquals("phone_observe", LeakedToolCall.find("<\uFF5Ctool\u2581calls\u2581begin\uFF5C><\uFF5Ctool\u2581call\u2581begin\uFF5C>function<\uFF5Ctool\u2581sep\uFF5C>phone_observe", tools))
    }

    /** What the user asked about is exactly these formats: the answer mentions a marker but none of this time's tools, which is a normal answer. */
    @Test fun markupWithoutAKnownToolIsNotALeak() {
        assertNull(LeakedToolCall.find("Some models wrap tool calls in `<tool_call>`, containing `<function=name>`.", tools))
    }

    /** A tool name mentioned in the answer (for example saying what was done), with no call marker, does not count either. */
    @Test fun toolNameWithoutMarkupIsNotALeak() {
        assertNull(LeakedToolCall.find("I looked at the screen with phone_observe, and the Android version is 14.", tools))
    }

    /** A common word that shares a name with a tool (wait, find) in the words before the marker does not count: what is reported is the tool actually called after the marker. */
    @Test fun toolNameIsTakenAfterTheMarker() {
        val text = "Wait, let me find the page first.\n<tool_call>\n<function=web_read_page>\n</function>\n</tool_call>"
        assertEquals("web_read_page", LeakedToolCall.find(text, tools))
    }

    /** A tool name that is only part of another word does not count as mentioning that tool. */
    @Test fun toolNameMustBeAWholeWord() {
        assertNull(LeakedToolCall.find("<tool_call>{\"name\": \"ask_user_later\"}</tool_call>", tools))
        assertNull(LeakedToolCall.find("<tool_call>{\"name\": \"my_ask_user\"}</tool_call>", tools))
    }
}

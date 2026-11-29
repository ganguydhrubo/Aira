package com.ganguydhrubo.aira.voicecall

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCallConversationTest {
    private val parents = mapOf("task-1" to "main")

    @Test fun `the chat page has an ordinary session open, the call continues it`() {
        assertEquals("main", VoiceCallConversation.pick("main", parents::get) { error("should not open a new one") })
    }

    @Test fun `the chat page sits in a task session dispatched by the front desk, the call returns to its front-desk session, and earlier calls remain`() {
        assertEquals("main", VoiceCallConversation.pick("task-1", parents::get) { error("should not open a new one") })
    }

    @Test fun `the chat page is a blank new conversation, it takes the next one and the chat page stays on it, so it is the same next time it opens`() {
        var showing: String? = null
        val claim = { "fresh".also { showing = it } }
        val first = VoiceCallConversation.pick(showing, parents::get, claim)
        assertEquals("fresh", first)
        assertTrue(showing == "fresh")
        assertEquals(first, VoiceCallConversation.pick(showing, parents::get) { error("should not open a new one the second time") })
    }
}

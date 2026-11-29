package com.ganguydhrubo.aira.calls.briefing

import com.ganguydhrubo.aira.calls.CallTaskBrief
import com.ganguydhrubo.aira.calls.VolcRealtimeEvent
import org.junit.Assert.*
import org.junit.Test

class VoiceBriefingConversationTest {
    private fun final(text: String) = VolcRealtimeEvent.UserTranscript(text, true)

    @Test fun `only exact standalone owner finalized authorization is accepted`() {
        listOf("I'm done, go ahead and call", "I'm done go ahead and call.", " I'm done,go ahead and call! ", "I'm done,  go ahead and call").forEach {
            assertTrue(it, VoiceBriefingAuthorization.matches(final(it)))
        }
        listOf("Don't I'm done, go ahead and call", "Wait, I'm done, go ahead and call", "I'm not done, go ahead and call", "He said I'm done, go ahead and call",
            "‘I'm done, go ahead and call’", "“I'm done, go ahead and call”", "I'm done, go ahead and call?", "I'm done, go ahead and call, right",
            "I'm done, go ahead and call, but not yet", "For example I'm done, go ahead and call", "I'm done, go ahead and call\nnot now", "go call",
        ).forEach { assertFalse(it, VoiceBriefingAuthorization.matches(final(it))) }
        assertFalse(VoiceBriefingAuthorization.matches(final("I'm done, go ahead and call").copy(isFinal = false)))
        assertFalse(VoiceBriefingAuthorization.matches(final("I'm done, go ahead and call").copy(isCompleteFinal = false)))
        assertFalse(VoiceBriefingAuthorization.matches(final("I'm done, go ahead and call").copy(isCurrentTurn = false)))
    }

    @Test fun `complete owner instructions including corrections are preserved verbatim once`() {
        val conversation = VoiceBriefingConversation(null)
        assertNull(conversation.accept(final("ask what time it opens tomorrow, do not book")))
        assertNull(conversation.accept(final("change to the day after tomorrow, budget not above two hundred")))
        val brief = conversation.accept(final("I'm done, go ahead and call"))!!
        assertEquals("ask what time it opens tomorrow, do not book\nchange to the day after tomorrow, budget not above two hundred", brief.context)
        assertEquals(brief, brief.validatedSnapshot())
        assertNull(conversation.accept(final("I'm done, go ahead and call")))
    }

    @Test fun `late final fails rather than reordering an owner correction`() {
        val conversation = VoiceBriefingConversation(null)
        try {
            conversation.accept(final("I'm done, go ahead and call").copy(isCurrentTurn = false))
            fail("must reject unknown turn ordering")
        } catch (_: VoiceBriefingFailure) { }
    }

    @Test fun `authorization cannot omit an unfinished earlier owner instruction`() {
        val conversation = VoiceBriefingConversation(CallTaskBrief("ask the price"))
        // Ordinary completed content is retained while a different item is unfinished.
        assertNull(conversation.accept(final("also ask whether tax is included").copy(hasUnresolvedPriorTurn = true)))
        assertEquals("also ask whether tax is included", conversation.ownerTranscript)
        try {
            conversation.accept(final("I'm done, go ahead and call").copy(hasUnresolvedPriorTurn = true))
            fail("must not authorize with an unresolved earlier restriction")
        } catch (failure: VoiceBriefingFailure) {
            assertEquals("The earlier brief was not fully recognised, call not placed; please give the whole brief again", failure.safeMessage)
        }
    }

    @Test fun `duplicate consecutive instruction finals do not duplicate immutable task`() {
        val conversation = VoiceBriefingConversation(null)
        conversation.accept(final("ask the opening hours"))
        conversation.accept(final("ask the opening hours"))
        assertEquals("ask the opening hours", conversation.accept(final("I'm done, go ahead and call"))!!.context)
    }

    @Test fun `canceled conversation never returns snapshot`() {
        val conversation = VoiceBriefingConversation(CallTaskBrief("ask the opening hours"))
        conversation.cancel()
        assertNull(conversation.accept(final("I'm done, go ahead and call")))
    }

    @Test fun `initial brief and spoken constraints all survive handoff`() {
        val conversation = VoiceBriefingConversation(CallTaskBrief("ask the price", listOf("tax included?"), "two people", "no deposit"))
        conversation.accept(final("also ask if an invoice is possible"))
        val context = conversation.accept(final("I'm done, go ahead and call"))!!.context
        listOf("ask the price", "tax included?", "two people", "no deposit", "also ask if an invoice is possible").forEach { assertTrue(context.contains(it)) }
    }

    @Test fun `long instructions fail rather than silently truncate`() {
        val conversation = VoiceBriefingConversation(null)
        try {
            conversation.accept(final("x".repeat(CallTaskBrief.MAX_CONTEXT_CHARS + 1)))
            fail("must reject overflow")
        } catch (_: VoiceBriefingFailure) { }
    }

    @Test fun `incomplete final fails closed even if it is not the authorization phrase`() {
        try {
            VoiceBriefingConversation(null).accept(final("ask the price").copy(isCompleteFinal = false))
            fail("must not save partial instructions as a complete task")
        } catch (_: VoiceBriefingFailure) { }
    }
}

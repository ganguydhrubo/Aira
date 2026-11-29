package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.testing.TOOLS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextRecoveryTest {
    private val task = Message(Role.User, listOf(Part.Text("Look at every screen")), Author.User)
    private val state = ContextBuilder.envelope(ContextKind.RuntimeState, "Runtime", "Current UI: App com.x\nStep count: step 3")

    private fun round(n: Int) = listOf(
        Message(Role.Assistant, listOf(Part.ToolCall("c$n", "phone_tap", """{"target":"Button$n"}""")), Author.Aira),
        Message(Role.Tool, listOf(Part.ToolResult("c$n", """{"ok":true,"pad":"${"x".repeat(400)}"}""", false)), Author.Aira),
    )

    @Test fun restoresDuplicateUserLinesAndPinnedRule() {
        val user = Message(Role.User, listOf(Part.Text("Look once more")), Author.User)
        val rule = Message(Role.User, listOf(Part.Text(ContextBuilder.envelope(ContextKind.Memory, "User", "read-only"))), Author.Aira)
        assertEquals(listOf(user, user, rule), ContextRecovery.ensure(listOf(user, user, rule), listOf(user)))
    }

    // The runtime state is appended to the end of the interjection; after folding removes it, the interjection still counts, and is no longer attached after the latest message
    @Test fun steerWithRuntimeStateStaysInPlaceAfterCompaction() {
        val steer = Message(Role.User, listOf(Part.Text("<user_interjection>\nAlso look at settings"), Part.Text(state)), Author.User)
        val full = listOf(task) + (1..3).flatMap(::round) + steer + (4..20).flatMap(::round)
        for (structured in listOf(false, true)) {
            val compressed = ContextCompressor(TOOLS, structured = structured).compress(full, contextTokens = 1000).messages
            assertTrue(compressed.any { ContextCompressor.HEADER in it.toString() })
            val sent = ContextRecovery.ensure(full, compressed)
            assertEquals(compressed, sent)
            val at = sent.indexOfFirst { m -> m.author == Author.User && "Also look at settings" in m.toString() }
            assertEquals(1, sent.count { m -> m.author == Author.User && "Also look at settings" in m.toString() })
            // Before the latest few steps that were kept, the last one is still the latest tool result
            assertTrue(at < sent.indexOfFirst { it.role == Role.Assistant })
            assertEquals(full.last(), sent.last())
        }
    }

    @Test fun genuinelyMissingMessageGoesBackToItsPosition() {
        val steer = Message(Role.User, listOf(Part.Text("<user_interjection>\nChange the city"), Part.Text(state)), Author.User)
        val summary = Message(Role.User, listOf(Part.Text(ContextBuilder.envelope(ContextKind.Notice, "Earlier steps", ContextCompressor.HEADER))), Author.Aira)
        val full = listOf(task) + round(1) + steer + round(2) + round(3)
        val compressed = listOf(task, summary) + round(2) + round(3)
        val sent = ContextRecovery.ensure(full, compressed)
        assertEquals(listOf(task, summary, ContextBuilder.withoutRuntimeState(steer)) + round(2) + round(3), sent)
    }

    @Test fun neverInsertsBetweenACallAndItsResult() {
        val steer = Message(Role.User, listOf(Part.Text("<user_interjection>\nWait a moment")), Author.User)
        val r2 = round(2)
        // In the full history the interjection sits between a call and its result (this can be recorded when writes are parallel)
        val full = listOf(task) + r2[0] + steer + r2[1] + round(3)
        val sent = ContextRecovery.ensure(full, listOf(task) + r2 + round(3))
        assertEquals(listOf(task) + r2 + steer + round(3), sent)
    }
}

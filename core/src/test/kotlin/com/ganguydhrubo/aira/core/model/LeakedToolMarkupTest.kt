package com.ganguydhrubo.aira.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cleaning and restoring when a model spits tool-call markup into the body.
 * The samples follow leaked output actually seen (double-bar DSML, call name memory_write, a tool that does not exist).
 */
class LeakedToolMarkupTest {
    private val bars = "\uFF5C\uFF5C"
    private val dsml = "<${bars}DSML${bars} calls>" +
        "<${bars}DSML${bars} invoke name=\"memory_write\">" +
        "<${bars}DSML${bars} parameter name=\"content\" string=\"true\">price=krw*0.9160125-2681.25</${bars}DSML${bars} parameter>" +
        "<${bars}DSML${bars} parameter name=\"reason\" string=\"true\">The user asked to save the formula to memory</${bars}DSML${bars} parameter>" +
        "</${bars}DSML${bars} invoke></${bars}DSML${bars} calls>"

    @Test fun recoversDoubledPipeDsmCalls() {
        val scan = LeakedToolMarkup.scan(dsml)
        assertEquals(1, scan.calls.size)
        assertEquals("memory_write", scan.calls[0].name)
        assertEquals("", scan.text)
        val args = Json.parseToJsonElement(scan.calls[0].argsJson).jsonObject
        assertEquals("price=krw*0.9160125-2681.25", args["content"]!!.jsonPrimitive.content)
        assertEquals("The user asked to save the formula to memory", args["reason"]!!.jsonPrimitive.content)
    }

    @Test fun recoversCanonicalSinglePipeAndJsonParameter() {
        val text = "<\uFF5CDSML\uFF5Cinvoke name=\"phone_tap\">" +
            "<\uFF5CDSML\uFF5Cparameter name=\"ref\" string=\"true\">a1</\uFF5CDSML\uFF5Cparameter>" +
            "<\uFF5CDSML\uFF5Cparameter name=\"count\" string=\"false\">3</\uFF5CDSML\uFF5Cparameter>" +
            "</\uFF5CDSML\uFF5Cinvoke>"
        val scan = LeakedToolMarkup.scan(text)
        assertEquals("phone_tap", scan.calls.single().name)
        val args = Json.parseToJsonElement(scan.calls.single().argsJson).jsonObject
        assertEquals("a1", args["ref"]!!.jsonPrimitive.content)
        assertEquals("3", args["count"]!!.jsonPrimitive.content)
    }

    @Test fun stripsWrapperOnlyMarkup() {
        val scan = LeakedToolMarkup.scan("<${bars}DSML${bars} calls>\n<${bars}DSML${bars} function_calls>\nNice weather today")
        assertTrue(scan.calls.isEmpty())
        assertEquals("Nice weather today", scan.text)
    }

    @Test fun keepsTextAroundTheMarkup() {
        val text = "One sentence first\n$dsml\nAnother sentence after"
        val scan = LeakedToolMarkup.scan(text)
        assertEquals(1, scan.calls.size)
        assertTrue(scan.text.contains("One sentence first"))
        assertTrue(scan.text.contains("Another sentence after"))
        assertFalse(scan.text.contains("DSML"))
    }

    @Test fun recoversJsonToolCallBlock() {
        val text = "<tool_call>\n{\"name\":\"phone_tap\",\"arguments\":{\"ref\":\"a1\"}}\n</tool_call>"
        val scan = LeakedToolMarkup.scan(text)
        assertEquals("phone_tap", scan.calls.single().name)
        assertEquals("{\"ref\":\"a1\"}", scan.calls.single().argsJson)
        assertEquals("", scan.text)
    }

    @Test fun plainTextIsUntouched() {
        val text = "2 < 3, nice weather today, and using a <b> tag is fine too"
        val scan = LeakedToolMarkup.scan(text)
        assertEquals(text, scan.text)
        assertTrue(scan.calls.isEmpty())
        assertEquals(text, LeakedToolMarkup.stripMarkup(text))
    }

    /** The body has `<` and also mentions the word DSML, but it is not markup: not a single character is stripped. */
    @Test fun textMentioningDsmlAfterALessThanIsUntouched() {
        val text = "When comparing a<b, let me also mention this DSML notation"
        assertEquals(text, LeakedToolMarkup.stripMarkup(text))
        assertEquals(text, LeakedToolMarkup.scan(text).text)
    }

    /** A half end marker that is not complete is not shown either. */
    @Test fun partialClosingTagIsHiddenInPreview() {
        assertEquals("Let me check", LeakedToolMarkup.stripMarkup("Let me check</${bars}DSM"))
    }

    /** The `<tool_call>` content is not valid JSON (for example XML style): left as it is and handed to AgentLoop's missed-call check, not stripped down to leave only the earlier sentence. */
    @Test fun unparsableToolCallBlockIsKept() {
        val text = "Let me check\n<tool_call>\n<function=phone_observe>\n</function>\n</tool_call>"
        val reply = ModelReply(listOf(Part.Text(text)), StopReason.EndTurn, null)
        assertEquals(reply, LeakedToolMarkup.repair(reply))
    }

    @Test fun repairTurnsLeakedMarkupIntoToolUse() {
        val reply = ModelReply(listOf(Part.Text(dsml)), StopReason.EndTurn, null)
        val fixed = LeakedToolMarkup.repair(reply)
        assertEquals(StopReason.ToolUse, fixed.stopReason)
        assertTrue(fixed.parts.none { it is Part.Text })
        val call = fixed.parts.filterIsInstance<Part.ToolCall>().single()
        assertEquals("memory_write", call.name)
        assertTrue(call.id.isNotEmpty())
    }

    @Test fun repairLeavesNormalReplyAlone() {
        val reply = ModelReply(listOf(Part.Text("Okay, found it")), StopReason.EndTurn, null)
        assertEquals(reply, LeakedToolMarkup.repair(reply))
    }

    @Test fun repairKeepsThinkingAndTextAlongsideRecoveredCall() {
        val reply = ModelReply(
            listOf(Part.Thinking("think about it"), Part.Text("Let me check\n$dsml"), Part.Text("wait a moment")),
            StopReason.EndTurn, null,
        )
        val fixed = LeakedToolMarkup.repair(reply)
        assertEquals(StopReason.ToolUse, fixed.stopReason)
        assertTrue(fixed.parts.contains(Part.Thinking("think about it")))
        val text = fixed.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        assertTrue(text.contains("Let me check"))
        assertTrue(text.contains("wait a moment"))
        assertFalse(text.contains("DSML"))
        assertEquals(1, fixed.parts.filterIsInstance<Part.ToolCall>().size)
    }

    @Test fun streamingPreviewNeverShowsMarkup() {
        // Streaming preview cleans frame by frame on the accumulated text, and even the frame just before the marker lands must not carry out garbage
        val frames = listOf(
            "Let me check\n<${bars}DSML",
            "Let me check\n$dsml",
        )
        for (f in frames) assertFalse(LeakedToolMarkup.stripMarkup(f).contains("DSML"))
    }
}

package com.ganguydhrubo.aira.core.proactive

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyJsonTest {
    private fun value(text: String) = (ReplyJson.ending(text) as ReplyJson.Ending.Value).element

    @Test fun normaliseStripsOneFenceAtEachEnd() {
        assertEquals("[1]", ReplyJson.normalise("  ```json\n[1]\n```  "))
        assertEquals("[1]", ReplyJson.normalise("```JSON\n[1]\n```"))
        assertEquals("[1]", ReplyJson.normalise("```\n[1]\n```"))
        // thinking first, then the code block: the start is not a marker, only the trailing one is removed
        assertEquals("thinking\n```json\n[1]", ReplyJson.normalise("thinking\n```json\n[1]\n```"))
        // a first line that is not a code-block marker (it has other words) is left alone
        assertEquals("```python\nx", ReplyJson.normalise("```python\nx"))
        assertEquals("{\"a\":1}", ReplyJson.normalise("\n{\"a\":1}\n"))
    }

    @Test fun theValueThatEndsTheReply() {
        assertEquals(Json.parseToJsonElement("""{"items":[]}"""), value("""{"a":1} then {"items":[]}"""))
        assertEquals(Json.parseToJsonElement("""[{"id":"n1"}]"""), value("""Look at [n1] first. [{"id":"n1"}]"""))
        // the outermost one, not the last one inside it
        assertEquals(Json.parseToJsonElement("""{"a":{"b":1}}"""), value("""{"a":{"b":1}}"""))
        assertTrue(value("""thinking {about it}... {"items":[{"id":"n1"}]}""") is JsonObject)
        assertTrue(value("""[{"id":"n1"},{"id":"n2"}]""") is JsonArray)
        // brackets inside a string do not count
        assertEquals(Json.parseToJsonElement("""{"r":"a } b {"}"""), value("""x { y {"r":"a } b {"}"""))
    }

    @Test fun replyNotEndingInJson() {
        assertEquals(ReplyJson.Ending.None, ReplyJson.ending("""{"items":[]} Hope this helps."""))
        assertEquals(ReplyJson.Ending.None, ReplyJson.ending(""))
        assertEquals(ReplyJson.Ending.None, ReplyJson.ending("no json :}"))
        // standard JSON, not lenient: an unquoted list is not an array
        assertEquals(ReplyJson.Ending.None, ReplyJson.ending("These are fine: [n1, n2]"))
    }

    // an echoed notice leaves one unclosed object, followed by the real answer: they cannot form one value, the real answer is the one taken
    @Test fun anEchoedOpenObjectCannotSwallowTheAnswer() {
        val raw = """The text says {"items":[{"id":"n1","decision":"surface","reason":"x"}],"x":" and then
            |{"items":[{"id":"n1","decision":"ignore","reason":"promo"}]}""".trimMargin()
        assertEquals(Json.parseToJsonElement("""{"items":[{"id":"n1","decision":"ignore","reason":"promo"}]}"""), value(raw))
    }

    @Test fun tooManyStartsGivesUp() {
        val raw = "{x ".repeat(ReplyJson.MAX_STARTS) + """{"items":[]}"""
        assertEquals(ReplyJson.Ending.GaveUp, ReplyJson.ending(raw))
        val fits = "{x ".repeat(ReplyJson.MAX_STARTS - 1) + """{"items":[]}"""
        assertTrue(ReplyJson.ending(fits) is ReplyJson.Ending.Value)
    }
}

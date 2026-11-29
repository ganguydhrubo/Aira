package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.model.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Quoting an earlier message: how it looks written into the words given to the model, truncation, taking it apart again, old words as they were; a stored turn carries the quote. */
class QuoteMessageTest {
    private val aira = QuoteMessage.Quote(QuoteMessage.From.Aira, "Light rain tomorrow morning\nClearing up in the afternoon")

    @Test fun theModelSeesWhoIsQuotedAndWhat() {
        assertEquals(
            "> [Quoting your earlier reply]\n> Light rain tomorrow morning\n> Clearing up in the afternoon\n\nShould I take an umbrella",
            QuoteMessage.compose(aira, "Should I take an umbrella"),
        )
        assertEquals(
            "> [Quoting my earlier message]\n> Check tomorrow's weather for me\n\nChange to the day after tomorrow",
            QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.You, "Check tomorrow's weather for me"), "Change to the day after tomorrow"),
        )
        // A blank line inside the quoted content is written as a lone ">", and the whole block stays joined
        assertEquals(
            "> [Quoting your earlier reply]\n> First paragraph\n>\n> Second paragraph\n\nContinue",
            QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Aira, "First paragraph\n\nSecond paragraph"), "Continue"),
        )
    }

    @Test fun noQuoteLeavesTheWordsAlone() {
        assertEquals("Check the weather", QuoteMessage.compose(null, "Check the weather"))
        assertEquals("Check the weather", QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Aira, "  "), "Check the weather"))
    }

    @Test fun longQuotesAreClipped() {
        val long = "x".repeat(QuoteMessage.MAX_CHARS + 50)
        val clipped = QuoteMessage.clip(long)
        assertEquals(QuoteMessage.MAX_CHARS + 1, clipped.length)
        assertTrue(clipped.endsWith("…"))
        assertEquals("short", QuoteMessage.clip("  short \n"))
        val sent = QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Aira, long), "This one is too long")
        assertEquals(clipped, QuoteMessage.parse(sent).quote?.text)
    }

    @Test fun parsesBackWhatWasComposed() {
        val p = QuoteMessage.parse(QuoteMessage.compose(aira, "Should I take an umbrella"))
        assertEquals(aira, p.quote)
        assertEquals("Should I take an umbrella", p.words)
        val blank = QuoteMessage.parse(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.You, "a\n\nb"), "c"))
        assertEquals("a\n\nb", blank.quote?.text)
        assertEquals("c", blank.words)
    }

    // Words in old conversations have no quote line: shown as they were; ordinary words starting with ">" are not treated as a quote either
    @Test fun oldMessagesHaveNoQuote() {
        assertNull(QuoteMessage.parse("Check the weather").quote)
        assertEquals("Check the weather", QuoteMessage.parse("Check the weather").words)
        assertNull(QuoteMessage.parse("> This line is my own writing\nAfter").quote)
        assertEquals("> This line is my own writing\nAfter", QuoteMessage.words("> This line is my own writing\nAfter"))
    }

    // A stored turn carries the quote as it was; in the context given to the model it is also visible what was quoted
    @Test fun storedTurnsKeepTheQuote() {
        val goal = QuoteMessage.compose(aira, "Should I take an umbrella")
        val context = (Conversation.context(listOf(Turn(goal, "Take one", "succeeded")))!!.parts.single() as Part.Text).text
        assertTrue(context.contains("[Quoting your earlier reply]"))
        assertTrue(context.contains("Light rain tomorrow morning"))
    }
}

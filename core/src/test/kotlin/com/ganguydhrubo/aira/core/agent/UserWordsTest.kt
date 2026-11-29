package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import com.ganguydhrubo.aira.core.agent.AttachedPage
import com.ganguydhrubo.aira.core.cap.web.FakeWebPort
import com.ganguydhrubo.aira.core.tool.FakeScreen
import org.junit.Assert.assertEquals
import org.junit.Test

/** The user's own words in one sentence: the words typed this time ([UserWords.typed]) and the part accepted by memory and skill quotes ([UserWords.said]), by how the chat page and the browser page assemble them. */
class UserWordsTest {
    private val tools = toolDispatcher(FakeScreen(), web = FakeWebPort())
    private val aira = QuoteMessage.Quote(QuoteMessage.From.Aira, "Your usual delivery address is 8 Happiness Road")
    private val own = QuoteMessage.Quote(QuoteMessage.From.You, "my cat is called Dumpling")
    private val pdf = listOf("/workspace/inbox/a.pdf" to "2 KB")

    private fun words(text: String) = UserWords.typed(text, tools) to UserWords.said(text, tools)

    // Aira's answer was quoted: the quoted part counts for neither; attachment lines do not count either, and when only an attachment is carried and nothing typed both are empty
    @Test fun aQuotedReplyIsNotTheUserWords() {
        assertEquals("Change it like this" to "Change it like this", words(AttachmentLines.compose(QuoteMessage.compose(aira, "Change it like this"), pdf)))
        assertEquals("" to "", words(AttachmentLines.compose(QuoteMessage.compose(aira, ""), pdf)))
    }

    // The user's own earlier words were quoted: the typed words are only this time's, and the memory quote accepts the quoted part together, placed in front
    @Test fun anOwnQuoteIsSaidButNotTyped() {
        assertEquals("Remember this" to "my cat is called Dumpling\nRemember this", words(AttachmentLines.compose(QuoteMessage.compose(own, "Remember this"), pdf)))
        assertEquals("" to "my cat is called Dumpling", words(AttachmentLines.compose(QuoteMessage.compose(own, ""), pdf)))
    }

    // Asking on a browser page: the page note is removed as before
    @Test fun thePageDescriptionIsNotTheUserWords() {
        val page = AttachedPage.Page("https://shop.example.com/address", "Delivery address is 8 Happiness Road - Address management")
        assertEquals("Is the address on this page right" to "Is the address on this page right", words(AttachedPage.compose(page, "Is the address on this page right")))
    }

    // Words with no quote or attachment are as they are; ordinary words starting with ">" and typed words starting with ">" after a quote are not treated as a quote
    @Test fun plainWordsStayAsTheyAre() {
        assertEquals("Check the weather" to "Check the weather", words("Check the weather"))
        assertEquals("> This line is my own writing\nAfter" to "> This line is my own writing\nAfter", words("> This line is my own writing\nAfter"))
        assertEquals("> What does this line mean\nExplain it" to "> What does this line mean\nExplain it", words(QuoteMessage.compose(aira, "> What does this line mean\nExplain it")))
    }

    // The front desk has no tool dispatcher: the same convention, where a quoted answer of Aira, the page note and attachment lines do not count; what was quoted of the user's own words is still accepted
    @Test fun theDeskReadsTheSameWords() {
        assertEquals("Change it like this", UserWords.saidToDesk(AttachmentLines.compose(QuoteMessage.compose(aira, "Change it like this"), pdf)))
        assertEquals("my cat is called Dumpling\nRemember this", UserWords.saidToDesk(QuoteMessage.compose(own, "Remember this")))
        val page = AttachedPage.Page("https://shop.example.com/address", "Delivery address is 8 Happiness Road - Address management")
        assertEquals("Is the address on this page right", UserWords.saidToDesk(AttachedPage.compose(page, "Is the address on this page right")))
        assertEquals("Check the weather", UserWords.saidToDesk("Check the weather"))
    }
}

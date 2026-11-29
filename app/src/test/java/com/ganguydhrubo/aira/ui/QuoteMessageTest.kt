package com.ganguydhrubo.aira.ui

import com.ganguydhrubo.aira.core.agent.QuoteMessage
import com.ganguydhrubo.aira.i18n.PlainTexts
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import com.ganguydhrubo.aira.chat.ui.AttachmentMessage
import com.ganguydhrubo.aira.chat.ui.ChatCopy
import com.ganguydhrubo.aira.chat.ui.ChatViewModel
import com.ganguydhrubo.aira.chat.ui.ScreenCopy

/** Quotes on the chat page: when together with attachments each goes its own way, and the title carries no quote; an answer is copied as plain text. For how it looks written into the message see QuoteMessageTest in core. */
class QuoteMessageTest {
    @get:Rule val texts = PlainTexts()

    private val aira = QuoteMessage.Quote(QuoteMessage.From.Aira, "Light rain tomorrow morning\nSunny in the afternoon")

    // A quote plus attachments: the attachment lines follow the words, and are split apart each to its own side
    @Test fun quotesAndAttachmentsTogether() {
        val goal = ChatViewModel.withAttachments(QuoteMessage.compose(aira, "Change it like this"), listOf("/workspace/inbox/a.pdf" to 2048L))
        val q = QuoteMessage.parse(goal)
        assertEquals(aira, q.quote)
        val a = AttachmentMessage.parse(q.words)
        assertEquals("Change it like this", a.words)
        assertEquals(listOf("a.pdf"), a.files.map { it.name })
        // Only a quote and attachments, no words written
        val only = QuoteMessage.parse(ChatViewModel.withAttachments(QuoteMessage.compose(aira, ""), listOf("/workspace/inbox/a.pdf" to 2048L)))
        assertEquals(aira, only.quote)
        assertEquals("a.pdf", AttachmentMessage.plain(only.words))
    }

    // The title and notifications carry no quote when they refer to this sentence
    @Test fun titlesSkipTheQuote() {
        val goal = QuoteMessage.compose(aira, "Should I take an umbrella then")
        assertEquals("Should I take an umbrella then", ChatCopy.plainTitle(goal))
        assertEquals("Should I take an umbrella then", ScreenCopy.plain(goal))
    }

    @Test fun answersCopyAsPlainText() {
        assertEquals(
            "Shanghai is sunny today, see Weather\n\nKey points\n\n• Morning 12 degrees\n• Afternoon 20 degrees\n\n1. Bring an umbrella\n2. Wear a coat\n\n> Watch the temperature drop\n\nval x = 1\n\nCity\tWeather\nShanghai\tSunny",
            MarkdownModel.toPlainText(
                "Shanghai is **sunny** today, see [Weather](https://example.com)\n\n## Key points\n\n- Morning 12 degrees\n- Afternoon *20* degrees\n\n1. Bring an umbrella\n2. Wear a coat\n\n> Watch the temperature drop\n\n" +
                    "```kotlin\nval x = 1\n```\n\n---\n\n| City | Weather |\n| --- | --- |\n| Shanghai | Sunny |",
            ),
        )
        assertEquals("", MarkdownModel.toPlainText(""))
    }
}

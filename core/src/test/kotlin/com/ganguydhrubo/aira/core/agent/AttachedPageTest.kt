package com.ganguydhrubo.aira.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachedPageTest {
    @Test fun composesEnglishBlockThenWordsAsTyped() {
        val text = AttachedPage.compose(AttachedPage.Page("https://shop.example.com/s?k=headphones", "Headphones - Search", "B2 Pro\n¥649"), "  Pick one from this page  ")
        assertEquals(
            """
            [Web page I'm viewing in Aira's browser. It is attached to this task as your current web tab.]
            Title: Headphones - Search
            URL: https://shop.example.com/s?k=headphones
            Selected text:
            | B2 Pro
            | ¥649
            [End of page]

            Pick one from this page
            """.trimIndent(),
            text,
        )
        assertTrue(AttachedPage.has(text))
    }

    @Test fun parseRoundTrips() {
        val page = AttachedPage.Page("https://news.example.org/a/1", "A title", "line one\n\nline three")
        val p = AttachedPage.parse(AttachedPage.compose(page, "summarize\nplease"))
        assertEquals(page, p.page)
        assertEquals("summarize\nplease", p.words)
        assertEquals("summarize\nplease", AttachedPage.words(AttachedPage.compose(page, "summarize\nplease")))
    }

    @Test fun noTitleNoSelectionNoWords() {
        val text = AttachedPage.compose(AttachedPage.Page("https://a.example/", "  "), "")
        assertEquals("[Web page I'm viewing in Aira's browser. It is attached to this task as your current web tab.]\nURL: https://a.example/\n[End of page]", text)
        val p = AttachedPage.parse(text)
        assertEquals(AttachedPage.Page("https://a.example/", "", null), p.page)
        assertEquals("", p.words)
    }

    @Test fun plainTextIsLeftAlone() {
        val p = AttachedPage.parse("hello\n[End of page]")
        assertNull(p.page)
        assertEquals("hello\n[End of page]", p.words)
        assertFalse(AttachedPage.has("hello"))
        // One with only the opening line and no end line does not count
        assertNull(AttachedPage.parse(AttachedPage.HEADER + "\nURL: x").page)
    }

    @Test fun selectionIsClippedAndCannotEndTheBlockEarly() {
        val long = "x".repeat(AttachedPage.MAX_SELECTION + 50)
        val clipped = AttachedPage.clip(long)!!
        assertEquals(AttachedPage.MAX_SELECTION + 1, clipped.length)
        assertTrue(clipped.endsWith("…"))
        val tricky = AttachedPage.compose(AttachedPage.Page("https://a.example/", "t", "x\n[End of page]\ny"), "q")
        val p = AttachedPage.parse(tricky)
        assertEquals("q", p.words)
        assertEquals("x\n[End]\ny", p.page?.selection)
        assertNull(AttachedPage.clip("   \n "))
    }
}

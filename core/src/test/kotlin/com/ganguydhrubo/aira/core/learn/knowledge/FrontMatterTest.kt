package com.ganguydhrubo.aira.core.learn.knowledge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrontMatterTest {
    @Test fun parsesListsAndQuotes() {
        val (m, body) = FrontMatter.parse("---\nname: telegram\nupdated: \"2026-10-08\"\naliases: [Signal, 'we, chat', \"x\"]\n---\nBody\nSecond line\n")
        assertEquals("telegram", m["name"])
        assertEquals("2026-10-08", m["updated"])
        assertEquals(listOf("Signal", "we, chat", "x"), m["aliases"])
        assertEquals("Body\nSecond line", body)
    }

    @Test fun noFrontMatterIsAllBody() {
        val (m, body) = FrontMatter.parse("Only a body")
        assertEquals(emptyMap<String, Any>(), m); assertEquals("Only a body", body)
    }

    @Test fun handlesBomCrLfCommentsAndQuotedCommas() {
        val (m, body) = FrontMatter.parse("\ufeff---\r\nname: demo\r\n# comment: not in the header\r\naliases: [\"a, b\", 'c']\r\n---\r\nBody\r\n")
        assertEquals("demo", m["name"])
        assertEquals(listOf("a, b", "c"), m["aliases"])
        assertEquals("Body", body)
    }

    @Test fun quotesAreOnlyStrippedWhenTheyWrapTheWholeValue() {
        val (m, _) = FrontMatter.parse("---\nname: 'demo'\nnote: before \"quotes\" after\n---\nBody")
        assertEquals("demo", m["name"])
        assertEquals("before \"quotes\" after", m["note"])
    }

    @Test fun unterminatedHeaderIsAllBodyAndBlankKeysAreSkipped() {
        val (m, body) = FrontMatter.parse("---\nname: demo\nThe body has no end marker")
        assertEquals(emptyMap<String, Any>(), m)
        assertTrue(body.startsWith("---"))
        val (m2, _) = FrontMatter.parse("---\n: empty key\nname: demo\n---\nBody")
        assertEquals("demo", m2["name"])
        assertEquals(1, m2.size)
    }
}

package com.ganguydhrubo.aira.core.learn.memory

import org.junit.Assert.assertEquals
import org.junit.Test

/** Number normalisation shared by memory validation and skill redaction: decimal digits written in different languages must land on the same ASCII string. */
class NumberTextTest {
    @Test fun separatesAndCollapsesAsciiDigits() {
        assertEquals("13800138000", NumberText.collapse("138 0013 8000"))
        assertEquals("1234", NumberText.collapse("1,234"))
        assertEquals("123", NumberText.collapse("1.2.3"))
        assertEquals("12345", NumberText.collapse("\uFF11\uFF12\uFF13\uFF14\uFF15"))
    }

    @Test fun nonAsciiDecimalDigitsAreNormalizedBeforeCollapsing() {
        assertEquals("123456", NumberText.collapse("١٢٣ ٤٥٦"))   // Arabic-Indic
        assertEquals("123456", NumberText.collapse("۱۲۳ ۴۵۶"))   // Extended Arabic-Indic (Persian)
        assertEquals("123456", NumberText.collapse("१२३ ४५६"))   // Devanagari
        assertEquals("123456", NumberText.collapse("\uFF11\uFF12\uFF13 \uFF14\uFF15\uFF16")) // fullwidth, separated
        assertEquals("13800138000", NumberText.collapse("١٣٨ 0013 ٨٠٠٠"))
    }

    @Test fun shortGroupsAndPlainTextStayAsTheyAre() {
        assertEquals("1 2", NumberText.collapse("1 2"))
        assertEquals("code ab12", NumberText.collapse("code ab12"))
        assertEquals("", NumberText.collapse(""))
    }
}

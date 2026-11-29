package com.ganguydhrubo.aira.selfcheck

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The self-check recognising page text: it still recognises text when the screen reader's case and whitespace differ from what is written on the page, and does not mistake other text. */
class SelfCheckTextTest {
    @Test
    fun buttonTextReadBackInCapitalsStillMatches() {
        assertTrue(SelfCheckText.same("TAP ME", "Tap me"))
        assertTrue(SelfCheckText.same("tap me", "Tap me"))
    }

    @Test
    fun extraOrOddWhitespaceStillMatches() {
        assertTrue(SelfCheckText.same("  Tap  me\n", "Tap me"))
        assertTrue(SelfCheckText.same("Aira  self-check\tpage", "Aira self-check page"))
    }

    @Test
    fun differentTextDoesNotMatch() {
        assertFalse(SelfCheckText.same("Tap me now", "Tap me"))
        assertFalse(SelfCheckText.same("Tapme", "Tap me"))
    }

    @Test
    fun nonLatinTextMatchesAsIs() {
        assertTrue(SelfCheckText.same("Tap me", "Tap me"))
        assertTrue(SelfCheckText.same("НАЖМИ МЕНЯ", "Нажми меня"))
    }

    @Test
    fun containsIgnoresCaseAndWhitespace() {
        assertTrue(SelfCheckText.contains("AIRA 123", "Aira 123"))
        assertTrue(SelfCheckText.contains("text  CLICKED 1 here", "Clicked 1"))
        assertFalse(SelfCheckText.contains("Clicked 0", "Clicked 1"))
    }

    @Test
    fun numberedTextIgnoresCaseAndWhitespace() {
        val taps = SelfCheckText.Numbered("Taps: 987654321", "987654321")
        assertTrue(taps.matches("Taps: 0"))
        assertTrue(taps.matches("TAPS:  12"))
        assertFalse(taps.matches("Taps: "))
        assertFalse(taps.matches("Taps: x"))
        assertFalse(taps.matches("Ticks: 3"))
    }

    @Test
    fun numberedTextWithWordsAfterTheNumber() {
        val taps = SelfCheckText.Numbered("Tapped 987654321 times", "987654321")
        assertTrue(taps.matches("Tapped 3 times"))
        assertFalse(taps.matches("Tapped 3"))
    }

    @Test
    fun numberedTextMatchesArabicIndicDigits() {
        // In languages such as Arabic, %d is rendered as Arabic-Indic digits, and the screen reader reports them back too.
        val taps = SelfCheckText.Numbered("النقرات: ٩٨٧٦٥٤٣٢١", "987654321")
        assertTrue(taps.matches("النقرات: ٠"))
        assertTrue(taps.matches("النقرات: ١٢"))
        assertFalse(taps.matches("النبضة: ٠"))
    }

    @Test
    fun digitsToAsciiNormalizesVariants() {
        assertTrue(SelfCheckText.same("Taps: ٠", "Taps: 0"))
        assertTrue(SelfCheckText.same("Taps: ٩٨٧", "Taps: 987"))
        assertFalse(SelfCheckText.same("Taps: ٠", "Taps: 1"))
    }
}

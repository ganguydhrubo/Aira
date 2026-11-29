package com.ganguydhrubo.aira.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** CJK justification only spreads spacing between characters, and [cjkGapRanges] decides "where it can spread". */
class JustifiedTextTest {
    private fun ranges(text: String) = cjkGapRanges(text, 0, text.length)

    @Test
    fun gapsBetweenHanCharacters() {
        // Four characters have 3 adjacent pairs between them
        assertEquals(listOf(0..0, 1..1, 2..2), ranges("\u3042\u3044\u3046\u3048"))
    }

    @Test
    fun noGapsAroundPunctuation() {
        // No spreading on either side of a full-width comma: CJK punctuation already has its own full-width gap, and stretching more would scatter it
        assertEquals(listOf(0..0), ranges("\u3042\u3044\u3001\u3046"))
    }

    @Test
    fun noGapsAroundLatinAndDigits() {
        assertEquals(emptyList<IntRange>(), ranges("App123"))
        // No spreading where a kana character is next to Latin letters either, and never inside an English word
        assertEquals(emptyList<IntRange>(), ranges("\u3042PDF"))
        assertEquals(listOf(1..1), ranges("a\u3042\u3044b"))
    }

    @Test
    fun kanaCounted() {
        assertEquals(listOf(0..0, 1..1, 2..2), ranges("かなカナ"))
    }

    @Test
    fun surrogatePairsStayWhole() {
        // Characters in Extension B are surrogate pairs, and the range must not split them
        val text = "𠀀𠀁" // 𠀀𠀁
        assertEquals(listOf(0..1), ranges(text))
    }

    @Test
    fun clampedToLineWindow() {
        val text = "\u3042\u3044\u3046\u3048\u304A"
        assertEquals(listOf(1..1, 2..2), cjkGapRanges(text, 1, 4))
    }
}

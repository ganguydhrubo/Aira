package com.ganguydhrubo.aira.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class SegmentsTest {
    @Test
    fun kanaSegmentsJoinWithoutSpace() {
        val s = Segments()
        assertEquals("ぁあ", s.partial("ぁあ"))
        s.segmentDone("ぁあぃい")
        assertEquals("ぁあぃいかが", s.partial("かが"))
    }

    @Test
    fun englishSegmentsJoinWithOneSpace() {
        val s = Segments()
        s.segmentDone("book a")
        assertEquals("book a train", s.partial("train"))
        s.segmentDone("train")
        assertEquals("book a train", s.full())
    }

    @Test
    fun fullTrimsAndIncludesPendingPartial() {
        val s = Segments()
        s.segmentDone("  hello ")
        s.partial(" world  ")
        assertEquals("hello world", s.full())
    }

    @Test
    fun blankSegmentsAreIgnored() {
        val s = Segments()
        s.segmentDone("Hello")
        s.segmentDone("")
        assertEquals("Hello", s.full())
    }

    @Test
    fun partialSplitsLastFourCodePointsAsTail() {
        assertEquals(SpeechEvent.Partial("ぁあぃ", "かがきぎ"), Segments.split("ぁあぃかがきぎ"))
        assertEquals(SpeechEvent.Partial("", "hi"), Segments.split("hi"))
        // An emoji takes two UTF-16 units, and it is not split since counting is by code point
        assertEquals(SpeechEvent.Partial("a", "b😀cd"), Segments.split("ab😀cd"))
    }
}

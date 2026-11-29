package com.ganguydhrubo.aira.core.cap.phone

import com.ganguydhrubo.aira.core.screen.uistate.TextField
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Pacing of typing: prefixes grow longer and the last is the whole text; characters are never split; CJK text goes out word by word; long text is chunked with a cap on total duration; if chunked writing does not work it falls back to writing the whole text. */
class TypingPacingTest {
    private val limits = TypingPacing.Limits()

    private fun checkShape(text: String, steps: List<TypingPacing.Step>) {
        assertEquals(text.length, steps.last().end)
        steps.zipWithNext().forEach { (a, b) -> assertTrue("$a $b", a.end < b.end) }
        // A piece boundary never falls in the middle of a character
        val units = TypingPacing.units(text).toSet() + text.length
        steps.forEach { assertTrue("${it.end} in $text", it.end in units) }
        steps.forEach { assertTrue(it.delayMs >= 0) }
    }

    @Test fun instantWritesTheWholeTextAtOnce() {
        assertEquals(listOf(TypingPacing.Step(5, 0)), TypingPacing.Instant.plan("hello"))
        assertFalse(TypingPacing.Instant.paced)
    }

    @Test fun latinTextGoesOutOneCharacterAtATimeWithBoundedDelays() {
        repeat(30) { seed ->
            val text = "hello world"
            val steps = TypingPacing.human(Random(seed)).plan(text)
            checkShape(text, steps)
            assertEquals(text.length, steps.size)
            val most = limits.latinMs.last + limits.pauseMs.last
            steps.forEach { assertTrue("${it.delayMs}", it.delayMs in limits.latinMs.first..most) }
        }
    }

    @Test fun cjkTextGoesOutAWordAtATime() {
        repeat(30) { seed ->
            val text = "きょうはいいてんきですね,こうえんをさんぽしよう"
            val steps = TypingPacing.human(Random(seed)).plan(text)
            checkShape(text, steps)
            // A run of 1-3 CJK characters per piece, punctuation is a piece of its own
            var start = 0
            for (s in steps) {
                val chunk = text.substring(start, s.end)
                if (chunk == ",") assertTrue(s.delayMs >= limits.latinMs.first)
                else {
                    assertTrue(chunk, chunk.length in limits.cjkGroup)
                    assertTrue("${s.delayMs}", s.delayMs >= chunk.length * limits.cjkMs.first)
                }
                start = s.end
            }
        }
    }

    @Test fun charactersAreNeverSplit() {
        // a, smiley (surrogate pair), b, thumbs up with skin tone, c, family (zero-width joined), e with a combining accent, a hiragana character
        val text = "a😀b👍🏽c👨‍👩‍👧éあ"
        assertEquals(listOf(0, 1, 3, 4, 8, 9, 17, 19), TypingPacing.units(text))
        repeat(20) { seed -> checkShape(text, TypingPacing.human(Random(seed)).plan(text)) }
    }

    @Test fun longTextIsChunkedAndCappedInTotal() {
        val latin = "The quick brown fox jumps over the lazy dog. ".repeat(20)
        val cjk = "あしたのごぜんじゅうじにかいしゃのもんでまちあわせ,しりょうをもってきてね.".repeat(20)
        for (text in listOf(latin, cjk)) {
            for (l in listOf(TypingPacing.Limits(), TypingPacing.Limits.CAREFUL)) {
                val steps = TypingPacing.human(Random(7), l).plan(text)
                checkShape(text, steps)
                assertTrue("${steps.size}", steps.size <= l.maxSteps)
                // When shortened proportionally it rounds, at most 1 ms off per piece
                assertTrue("${steps.sumOf { it.delayMs }}", steps.sumOf { it.delayMs } <= l.maxTotalMs + steps.size)
            }
        }
        // Short ones are not shortened
        val short = TypingPacing.human(Random(3)).plan("ok")
        assertTrue(short.sumOf { it.delayMs } >= 2 * limits.latinMs.first)
    }

    @Test fun carefulIsSlower() {
        val text = "これはまだありますか"
        val normal = (0 until 20).sumOf { TypingPacing.human(Random(it)).plan(text).sumOf { s -> s.delayMs } }
        val careful = (0 until 20).sumOf { TypingPacing.human(Random(it), TypingPacing.Limits.CAREFUL).plan(text).sumOf { s -> s.delayMs } }
        assertTrue("$normal < $careful", normal < careful)
    }

    /** Records what is written to the input field; when [accepts] is false it behaves like a field that does not accept partial text (reading back is always empty). */
    private class Field(private val accepts: Boolean = true, private val writable: Boolean = true) : TextField {
        val writes = mutableListOf<String>()
        private var text = ""
        override fun read(): String? = if (accepts) text else ""
        override fun write(text: String): Boolean {
            if (!writable) return false
            writes += text
            this.text = text
            return true
        }
    }

    @Test fun leadInWritesGrowingPrefixesAndLeavesTheWholeTextToTheCaller() = runTest {
        val text = "こんにちは,world"
        // The segments laid out from the same seed are the same as those at write time
        val plan = TypingPacing.human(Random(1)).plan(text)
        val pacing = TypingPacing.human(Random(1))
        val field = Field()
        val slept = mutableListOf<Long>()
        assertTrue(pacing.leadIn(field, text) { slept += it })
        assertEquals(plan.dropLast(1).map { text.substring(0, it.end) }, field.writes)
        assertEquals(plan.map { it.delayMs }, slept)
    }

    @Test fun leadInStopsWhenTheFieldRejectsPartialText() = runTest {
        val rejecting = Field(accepts = false)
        assertFalse(TypingPacing.human(Random(1)).leadIn(rejecting, "hello") {})
        assertEquals(listOf("h"), rejecting.writes)
        val locked = Field(writable = false)
        assertFalse(TypingPacing.human(Random(1)).leadIn(locked, "hello") {})
        // When not split nothing is written, and the caller writes the whole text at once
        val instant = Field()
        assertFalse(TypingPacing.Instant.leadIn(instant, "hello") { error("no wait") })
        assertTrue(instant.writes.isEmpty())
    }

    @Test fun passwordAndPasteOnlyWebFieldsAreWrittenAtOnce() {
        val human = TypingPacing.human(Random(1))
        assertSame(human, human.forField(web = false, secret = false))
        assertSame(TypingPacing.Instant, human.forField(web = false, secret = true))
        assertSame(TypingPacing.Instant, human.forField(web = true, secret = false))
    }
}

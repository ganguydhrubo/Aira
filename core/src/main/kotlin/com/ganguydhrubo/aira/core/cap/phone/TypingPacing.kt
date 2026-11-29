package com.ganguydhrubo.aira.core.cap.phone

import com.ganguydhrubo.aira.core.screen.uistate.Pace
import com.ganguydhrubo.aira.core.screen.uistate.TextField
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * Pacing of typing into an input field (pure logic, does not touch the input field): a person's typing comes out character by character, while CJK text is committed word by word through an input method,
 * with uneven speed between characters and an occasional pause after punctuation and spaces. [plan] arranges a text into a series of ever-longer prefixes and how long to wait before each piece;
 * the last piece is always the whole text.
 *
 * - Latin letters, digits and punctuation each wait a random amount within [Limits.latinMs]; CJK characters each wait [Limits.cjkMs],
 *   and several in a row ([Limits.cjkGroup]) are committed together;
 * - After each piece there is a chance ([Limits.pauseChance], doubled after punctuation and spaces) of pausing longer by [Limits.pauseMs];
 * - When there are many characters several are merged into one piece, at most [Limits.maxSteps] pieces; when the total duration exceeds [Limits.maxTotalMs] each piece is shortened proportionally, so a long message does not take minutes to type.
 * - A character is never split: surrogate pairs, combining marks, variation selectors and zero-width-joiner emoji sequences all count as one with the character before.
 *
 * [Instant] writes the whole text at once without waiting (used by "fast", tests and callers that need no pacing).
 */
class TypingPacing(private val random: Random?, val limits: Limits = Limits()) {
    /** Durations are in milliseconds. */
    data class Limits(
        val latinMs: LongRange = 60L..170L,
        val cjkMs: LongRange = 160L..380L,
        val cjkGroup: IntRange = 1..3,
        val pauseChance: Double = 0.05,
        val pauseMs: LongRange = 300L..900L,
        val maxSteps: Int = 40,
        val maxTotalMs: Long = 6_000L,
    ) {
        companion object {
            /** Apps that limit browsing speed (and all apps in "human-like"): typed more slowly with more pauses, a long message at most 12 seconds. */
            val CAREFUL = Limits(
                latinMs = 90L..230L, cjkMs = 220L..520L, pauseChance = 0.1, pauseMs = 500L..1_400L, maxSteps = 60, maxTotalMs = 12_000L,
            )
        }
    }

    /** One piece: after waiting [delayMs], the input field holds the first [end] UTF-16 units of the whole text. */
    data class Step(val end: Int, val delayMs: Long)

    /** Has pacing (is not [Instant]). */
    val paced: Boolean get() = random != null

    /** Arranges [text] into pieces; with [Instant] or an empty string there is just one piece (the whole text, no wait). */
    fun plan(text: String): List<Step> {
        val r = random ?: return listOf(Step(text.length, 0))
        val units = units(text)
        if (units.size <= 1) return listOf(Step(text.length, Pace.pick(r, limits.latinMs)))
        val per = ceil(units.size.toDouble() / limits.maxSteps).toInt().coerceAtLeast(1)
        val steps = mutableListOf<Step>()
        var i = 0
        while (i < units.size) {
            // CJK text is committed word by word by an input method (several in a row, not crossing into other scripts); when there are many characters at least per characters to a piece
            val group = if (isCjk(text, units[i])) {
                val want = Pace.pick(r, limits.cjkGroup)
                var k = 1
                while (k < want && i + k < units.size && isCjk(text, units[i + k])) k++
                k
            } else 1
            val upto = minOf(i + maxOf(group, per), units.size)
            var wait = 0L
            for (j in i until upto) wait += Pace.pick(r, if (isCjk(text, units[j])) limits.cjkMs else limits.latinMs)
            val end = if (upto == units.size) text.length else units[upto]
            val last = text.codePointBefore(end)
            val boundary = Character.isWhitespace(last) || isPunctuation(last)
            if (r.nextDouble() < limits.pauseChance * (if (boundary) 2 else 1)) wait += Pace.pick(r, limits.pauseMs)
            steps += Step(end, wait)
            i = upto
        }
        val total = steps.sumOf { it.delayMs }
        if (total <= limits.maxTotalMs) return steps
        val scale = limits.maxTotalMs.toDouble() / total
        return steps.map { it.copy(delayMs = (it.delayMs * scale).roundToLong()) }
    }

    /**
     * The pacing used for this input field: a password field ([secret]) is not split (the original cannot be read back, and a half text cannot be checked); a web field that only takes input by paste ([web])
     * is not split (the text written in is not received by the app). Those two are still written at once ([Instant]), and the rest follow this pacing.
     */
    fun forField(web: Boolean, secret: Boolean): TypingPacing = if (web || secret) Instant else this

    /**
     * Writes the prefixes of [text] into [field] piece by piece as [plan] says, leaving the whole-text piece to the caller (still writing the whole at once and checking by read-back), and returns after waiting out the pause of the last piece.
     * After writing the first piece it reads back to check: when the field does not accept a half text (the read-back does not match, cannot be read) or cannot be written to, it stops at once and returns false, and the caller still writes the whole text at once.
     * Returns true when all prefixes were written; with no splitting ([Instant], only one character) it writes nothing and returns false.
     */
    suspend fun leadIn(field: TextField, text: String, sleep: suspend (Long) -> Unit = { delay(it) }): Boolean {
        val steps = plan(text)
        if (steps.size < 2) return false
        for ((k, s) in steps.dropLast(1).withIndex()) {
            sleep(s.delayMs)
            val prefix = text.substring(0, s.end)
            if (!field.write(prefix)) return false
            if (k == 0) {
                val back = field.read() ?: return false
                if (back.filterNot { it.isWhitespace() } != prefix.filterNot { it.isWhitespace() }) return false
            }
        }
        sleep(steps.last().delayMs)
        return true
    }

    companion object {
        /** Writes the whole text at once. */
        val Instant = TypingPacing(null)

        /** Pacing of typing like a person; [random] can be replaced with a fixed seed (tests). */
        fun human(random: Random = Random.Default, limits: Limits = Limits()) = TypingPacing(random, limits)

        /** The start of each character in [text] (UTF-16 index): surrogate pairs, combining marks, variation selectors and zero-width-joiner sequences count as one with the character before. */
        internal fun units(text: String): List<Int> {
            val out = mutableListOf<Int>()
            var i = 0
            var joinNext = false
            while (i < text.length) {
                val cp = text.codePointAt(i)
                val attach = out.isNotEmpty() && (joinNext || attaches(cp))
                if (!attach) out += i
                joinNext = cp == ZWJ
                i += Character.charCount(cp)
            }
            return out
        }

        private const val ZWJ = 0x200D

        private fun attaches(cp: Int): Boolean = when (Character.getType(cp)) {
            Character.NON_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt() -> true
            else -> cp == ZWJ || cp in 0xFE00..0xFE0F || cp in 0x1F3FB..0x1F3FF
        }

        private fun isCjk(text: String, at: Int): Boolean = when (Character.UnicodeScript.of(text.codePointAt(at))) {
            Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> true
            else -> false
        }

        private fun isPunctuation(cp: Int): Boolean = when (Character.getType(cp)) {
            Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(), Character.START_PUNCTUATION.toInt(),
            Character.END_PUNCTUATION.toInt(), Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt() -> true
            else -> false
        }
    }
}

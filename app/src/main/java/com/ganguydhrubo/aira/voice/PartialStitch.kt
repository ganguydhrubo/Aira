package com.ganguydhrubo.aira.voice

import kotlin.math.abs
import kotlin.math.floor

/**
 * When one utterance is long and the recognition service decodes only the latest stretch (the decoding window), joins the successive intermediate results into the full text up to now. Pure logic.
 *
 * [carried] is the words already kept, and [tail] is the stretch still changing; the two stretches join directly on screen. When a new result comes in after the window moves on:
 * 1. First find where the beginning of the new result falls within the words already shown: only letters and digits are compared (punctuation, spaces and case do not count),
 *    the first [LOOK] characters of the new result are compared position by position, and the position that matches most counts (a few characters may be rewritten); on a tie the one nearest to the position estimated by time is taken;
 *    if fewer than half match, or fewer than 3, it counts as not found and falls back to an estimate by time proportion.
 * 2. In the overlapping stretch, the first [HOLD] characters keep what is already shown: the beginning of the new result is the very front of the window, where the preceding text was cut off and is most easily decoded wrongly or twice;
 *    the same stretch in the previous result still has context before it, so it is more reliable. Only where the two results are identical for [RUN] characters in a row going on is it switched to the new result
 *    (the two may be offset by [SLACK] characters; no switching in the middle of an English word or number). If no identical place is found within [REACH] characters, the whole is replaced by the new result from the beginning of the window.
 *
 * Used only for the preview while held; the final text does not pass through here.
 */
internal class PartialStitch {
    /** The words already kept: normally only appended; when the new result does not match what is shown, or no identical place is found in the overlap, it falls back to the beginning of the window. */
    var carried = ""
        private set

    /** The stretch still changing. */
    var tail = ""
        private set

    /** The position of the previous result's window beginning within [carried] + [tail]. */
    private var anchor = 0
    private var lastStart = 0L
    private var lastDuration = 0L
    private var seen = false

    /** A new utterance (the previous one is fully settled): start from scratch, not aligned with the previous one. */
    fun reset() {
        carried = ""; tail = ""; anchor = 0; lastStart = 0; lastDuration = 0; seen = false
    }

    /** One intermediate result [partial], whose window runs from [startMs] to [durationMs] (when missing, the previous one's is used); an empty one does not count. */
    fun feed(partial: String, startMs: Long?, durationMs: Long?) {
        if (partial.isEmpty()) return
        val start = startMs ?: lastStart
        if (seen && (start > lastStart || carried.isNotEmpty())) merge(partial, start)
        else { tail = partial; anchor = carried.length }
        seen = true
        lastStart = start
        lastDuration = durationMs ?: lastDuration
    }

    private fun merge(next: String, start: Long) {
        val shown = carried + tail
        val old = letters(shown)
        val new = letters(next)
        val from = old.indexOfFirst { it.index >= anchor }.let { if (it < 0) old.size else it }
        val span = lastDuration - lastStart
        val estimate = if (span > 0) from + (old.size - from) * ((start - lastStart).toDouble() / span) else from.toDouble()

        var at = -1
        var atScore = 0
        var atDistance = 0.0
        val look = minOf(LOOK, new.size)
        for (k in from until old.size) {
            val n = minOf(look, old.size - k)
            if (n < 2) break
            var score = 0
            for (i in 0 until n) if (old[k + i].char == new[i].char) score++
            if (score < minOf(3, n) || 2 * score < n) continue
            val distance = abs(k - estimate)
            if (at < 0 || score > atScore || (score == atScore && distance < atDistance)) { at = k; atScore = score; atDistance = distance }
        }
        if (at < 0) {
            // Does not match: estimate the window beginning by time proportion
            val k = floor(estimate + 0.5).toInt().coerceIn(from, old.size)
            val cut = if (k < old.size) old[k].index else shown.length
            carried = shown.substring(0, cut); tail = next; anchor = cut
            return
        }
        val cut = old[at].index
        for (j in HOLD until HOLD + REACH) {
            for (shift in SHIFTS) {
                val i = at + j + shift
                if (i < at || i + RUN > old.size || j + RUN > new.size) continue
                if ((0 until RUN).any { old[i + it].char != new[j + it].char }) continue
                if (midWord(shown, old[i].index) || midWord(next, new[j].index)) continue
                carried = shown.substring(0, old[i].index); tail = next.substring(new[j].index); anchor = cut
                return
            }
        }
        carried = shown.substring(0, cut); tail = next; anchor = cut
    }

    private class Letter(val index: Int, val char: Char)

    private fun letters(text: String): List<Letter> =
        text.withIndex().filter { it.value.isLetterOrDigit() }.map { Letter(it.index, it.value.lowercaseChar()) }

    /** Whether [index] is in the middle of an English word or number (the previous character is also an English letter or digit). */
    private fun midWord(text: String, index: Int): Boolean = index > 0 && latin(text[index]) && latin(text[index - 1])

    private fun latin(c: Char) = c.code < 128 && c.isLetterOrDigit()

    companion object {
        /** This many characters at the beginning of the new result are used to match the position. */
        const val LOOK = 12

        /** This many characters at the beginning of the overlap keep what is already shown. */
        const val HOLD = 8

        /** Within this many characters afterwards look for a place where the two are identical. */
        const val REACH = 12

        /** Only this many identical characters in a row allow switching. */
        const val RUN = 2

        /** The two may be offset by at most this many characters. */
        const val SLACK = 2

        private val SHIFTS = (-SLACK..SLACK).sortedBy { abs(it) }
    }
}

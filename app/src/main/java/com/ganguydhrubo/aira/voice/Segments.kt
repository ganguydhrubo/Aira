package com.ganguydhrubo.aira.voice

/**
 * Reopening after the recognition service ended a segment by itself while held, and joining the segments together.
 * Segments of unspaced scripts (such as Japanese) join directly, and other text (English and so on) gets a space between segments. Pure logic, not touching the system.
 */
class Segments {
    private var done = ""
    private var pending = ""

    /** The intermediate result of the current segment; returns the full text up to now. */
    fun partial(text: String): String {
        pending = text.trim()
        return full()
    }

    /** The current segment is recognised, and [text] is this segment's final text. */
    fun segmentDone(text: String) {
        done = join(done, text.trim())
        pending = ""
    }

    /** The completed segments plus the intermediate result of the segment not yet complete; used when the final result does not arrive after release. */
    fun full(): String = join(done, pending).trim()

    companion object {
        /** This many characters at the end (by code point) may still be changed by the recognition service, and are drawn lighter on screen. */
        private const val TAIL = 4

        fun split(full: String): SpeechEvent.Partial {
            val n = full.codePointCount(0, full.length)
            if (n <= TAIL) return SpeechEvent.Partial("", full)
            val cut = full.offsetByCodePoints(0, n - TAIL)
            return SpeechEvent.Partial(full.substring(0, cut), full.substring(cut))
        }

        private fun join(a: String, b: String): String = when {
            a.isEmpty() -> b
            b.isEmpty() -> a
            noSpace(a.codePointBefore(a.length)) || noSpace(b.codePointAt(0)) || b.codePointAt(0).toChar() in ATTACHED -> a + b
            else -> "$a $b"
        }

        /** Punctuation that follows the preceding text with no space before it. */
        private const val ATTACHED = ",.!?;:)"

        /** Itself whitespace, or belonging to a script that does not separate words with spaces (ideographs, kana and their full-width punctuation). */
        private fun noSpace(cp: Int): Boolean {
            if (Character.isWhitespace(cp)) return true
            when (Character.UnicodeScript.of(cp)) {
                Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> return true
                else -> {}
            }
            val block = Character.UnicodeBlock.of(cp)
            return block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION ||
                block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS
        }
    }
}

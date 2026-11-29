package com.ganguydhrubo.aira.selfcheck

import java.util.Locale

/**
 * The comparison used when the self-check recognises text on the self-check page. The text the screen reader gives is not always identical to what is written on the page: buttons are shown in all caps by the default system theme,
 * so the reader gets upper case; whitespace may also have one more or one fewer, or be a non-breaking space. So both sides are normalised first, then compared:
 * leading and trailing whitespace removed, inner whitespace merged into one ordinary space, case ignored.
 */
internal object SelfCheckText {
    private val SPACES = Regex("[\\s\\p{Z}]+")

    /**
     * Normalise any decimal digit variant to ASCII digits: Arabic-Indic digits (U+0660 to U+0669), Extended Arabic-Indic digits (U+06F0 to U+06F9), full-width digits and so on.
     * In languages such as Arabic the text the screen reader gives reports digits in the local script, while the page template and other code work with ASCII digits, so without unifying them they are not recognised.
     */
    fun digitsToAscii(s: String): String = buildString(s.length) {
        for (c in s) {
            val d = Character.digit(c, 10)
            append(if (d >= 0) ('0' + d) else c)
        }
    }

    fun normalize(s: String): String = digitsToAscii(s).replace(SPACES, " ").trim().uppercase(Locale.ROOT).lowercase(Locale.ROOT)

    fun same(a: String, b: String): Boolean = normalize(a) == normalize(b)

    fun contains(text: String, part: String): Boolean = normalize(text).contains(normalize(part))

    /**
     * Text carrying a number ("Tapped %d times", "Timer %d", "Row %d"). [template] is the whole sentence with the number replaced by [sentinel];
     * when recognising, the two parts before and after the number are compared as above, and only digits may lie between them.
     */
    class Numbered(template: String, sentinel: String) {
        private val parts = normalize(template).split(normalize(sentinel))

        fun matches(s: String): Boolean {
            if (parts.size != 2) return false
            val (head, tail) = parts
            val n = normalize(s)
            if (n.length <= head.length + tail.length || !n.startsWith(head) || !n.endsWith(tail)) return false
            return n.substring(head.length, n.length - tail.length).all(Char::isDigit)
        }
    }
}

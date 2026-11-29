package com.ganguydhrubo.aira.core.learn.memory

import java.text.Normalizer

/**
 * One common way of writing numbers, shared by memory validation and skill redaction: full-width digits become half-width,
 * and spaces, hyphens, dots and commas between digits are removed
 * ("138 0013 8000" and "1,234" both become a single run of digits).
 * Decimal digits of every language are first normalised to ASCII, so digits on an Arabic or Persian UI and Latin digits count as the same value.
 */
internal object NumberText {
    private val SEPARATED = Regex("\\d(?:[\\s\\-.,]*\\d)+")
    private const val MIN_SEPARATED = 3

    fun collapse(s: String): String {
        val t = asciiDigits(Normalizer.normalize(s, Normalizer.Form.NFKC))
        return SEPARATED.replace(t) { m ->
            val digits = m.value.filter(Char::isDigit)
            if (digits.length >= MIN_SEPARATED) digits else m.value
        }
    }

    /** NFKC only handles full-width forms; Arabic-Indic, Persian and other decimal digits (Nd) must also land on ASCII, or the \d in [SEPARATED] will not recognise them. */
    private fun asciiDigits(s: String): String = buildString(s.length) {
        for (c in s) {
            append(if (Character.getType(c) == Character.DECIMAL_DIGIT_NUMBER.toInt()) '0' + Character.digit(c, 10) else c)
        }
    }
}

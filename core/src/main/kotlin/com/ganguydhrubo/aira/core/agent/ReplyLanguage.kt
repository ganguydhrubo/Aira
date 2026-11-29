package com.ganguydhrubo.aira.core.agent

import java.lang.Character.UnicodeScript

/**
 * Whether the final answer's language follows the user: counted by the writing system (Unicode script) each letter belongs to, with no model and no word list. Pure functions.
 *
 * Scripts are grouped into language families: Han characters and kana are counted together, and if kana is enough (at least [KANA_SHARE] of the two) it counts as Japanese, otherwise as Han-script text; hangul is Korean;
 * Latin, Cyrillic, Arabic and other scripts each form a family. Digits, punctuation, whitespace and markdown symbols do not count as letters.
 *
 * To be fair across scripts: Han and Japanese text is not split into words by spaces, so one character (kana) is roughly one word and is counted by characters; scripts split by spaces are counted by words
 * (letters of the same script joined together count as one word), not by letters, otherwise one English word would be worth several characters. Latin and Cyrillic words with no lowercase letter
 * (GB, OS, model abbreviations) are mostly units and abbreviations, and do not count.
 *
 * Parts of the answer that do not count: text inside any kind of quotation marks (corner brackets, double and angle quotes, straight and curly quotes), text in parentheses (half-width and full-width), code in backticks, URLs, and angle-bracket tags.
 * These are mostly original text copied or marked, which should be kept as it is. Besides, when a line (or a cell separated by | or the ideographic comma) holds only one run of one language family
 * and no more than [NAME_UNITS] units, it is treated as a name or label (an App name in a list, one cell of a table) and does not count either: an answer that only lists foreign-language names is not judged to have switched language.
 *
 * To judge a language switch all must hold: the user's sentence has at least [MIN_USER_UNITS] units, the rest of the answer's body has at least [MIN_ANSWER_UNITS] units,
 * the answer's largest language family takes at least [MISMATCH_SHARE], and it is not the largest family in the user's sentence.
 */
internal object ReplyLanguage {
    const val MIN_USER_UNITS = 3
    const val MIN_ANSWER_UNITS = 20
    const val MISMATCH_SHARE = 0.6
    const val NAME_UNITS = 6
    const val KANA_SHARE = 0.1

    /** A language family; [display] is the wording written for the model. */
    data class Family(val display: String)

    val HAN_SCRIPT = Family("Han script")
    val JAPANESE = Family("Japanese")
    val KOREAN = Family("Korean")

    /** The language family of the answer [answer] and of the user's sentence [user]. */
    data class Mismatch(val answer: Family, val user: Family)

    /** Returns the language families of both sides when the answer's body is clearly not in the language of the user's sentence; otherwise (or when there are too few characters to judge) null. */
    fun mismatch(user: String, answer: String): Mismatch? {
        val u = units(user, skipNames = false)
        val a = units(stripQuoted(answer), skipNames = true)
        val uTotal = u.values.sum()
        val aTotal = a.values.sum()
        if (uTotal < MIN_USER_UNITS || aTotal < MIN_ANSWER_UNITS) return null
        val userFamily = u.maxBy { it.value }.key
        val (answerFamily, count) = a.maxBy { it.value }
        if (count < aTotal * MISMATCH_SHARE || answerFamily == userFamily) return null
        return Mismatch(answerFamily, userFamily)
    }

    /** The number of units of each language family in [text] (see the class description); when [skipNames] is set, a line or cell with only one short run is not counted. */
    fun units(text: String, skipNames: Boolean): Map<Family, Int> {
        val cells = text.split(CELL).map { cell -> runsOf(cell).filter { it.units > 0 } }
        val counted = (if (skipNames) cells.filterNot { it.size == 1 && it[0].units <= NAME_UNITS } else cells).flatten()
        val han = counted.filter { it.key == HAN }.sumOf { it.units }
        val kana = counted.filter { it.key == KANA }.sumOf { it.units }
        val cjk = if (kana > 0 && kana >= (han + kana) * KANA_SHARE) JAPANESE else HAN_SCRIPT
        val out = LinkedHashMap<Family, Int>()
        for (r in counted) {
            val family = when (r.key) {
                HAN, KANA -> cjk
                UnicodeScript.HANGUL.name -> KOREAN
                else -> Family(r.key.lowercase().replaceFirstChar(Char::uppercaseChar) + " script")
            }
            out[family] = (out[family] ?: 0) + r.units
        }
        return out
    }

    /** Remove what is inside quotes, parentheses and backticks, and URLs and tags (parentheses may nest, and both inside and outside are removed). */
    fun stripQuoted(text: String): String {
        var s = FENCE.replace(text, " ")
        for (r in listOf(INLINE_CODE, URL, TAG, QUOTES)) s = r.replace(s, " ")
        while (true) {
            val next = PARENS.replace(s, " ")
            if (next == s) return s
            s = next
        }
    }

    /** A run of letters of the same script: [key] is the script (Han and kana are recorded separately before merging), and [units] is the number of units. */
    private data class Run(val key: String, var units: Int)

    /**
     * Cut a cell into runs: letters of the same script count as the same run when only spaces, hyphens, apostrophes, combining marks (or letters belonging to no script) lie between them.
     * Han characters and kana are one unit each; for other scripts each word is one unit, and Latin and Cyrillic words with no lowercase letter do not count.
     */
    private fun runsOf(cell: String): List<Run> {
        val out = mutableListOf<Run>()
        var current: Run? = null
        val word = StringBuilder()
        fun endWord() {
            val r = current
            if (word.isNotEmpty() && r != null && countsAsWord(word)) r.units++
            word.clear()
        }
        var i = 0
        while (i < cell.length) {
            val cp = cell.codePointAt(i)
            i += Character.charCount(cp)
            val type = Character.getType(cp)
            if (type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt()) continue
            // Letters that belong to no particular script (such as the prolonged sound mark) follow the characters before and after them and do not count themselves
            if (Character.isLetter(cp) && UnicodeScript.of(cp).let { it == UnicodeScript.COMMON || it == UnicodeScript.INHERITED }) continue
            if (Character.isLetter(cp)) {
                val key = keyOf(cp)
                if (current?.key != key) { endWord(); current = Run(key, 0).also { out += it } }
                if (key == HAN || key == KANA) current!!.units++ else word.appendCodePoint(cp)
            } else if (cp == ' '.code || cp == '-'.code || cp == '\''.code || cp == '’'.code) {
                endWord()
            } else {
                endWord()
                current = null
            }
        }
        endWord()
        return out
    }

    private fun countsAsWord(word: CharSequence): Boolean {
        val script = UnicodeScript.of(Character.codePointAt(word, 0))
        if (script != UnicodeScript.LATIN && script != UnicodeScript.CYRILLIC) return true
        return word.codePoints().anyMatch(Character::isLowerCase)
    }

    private fun keyOf(cp: Int): String = when (val s = UnicodeScript.of(cp)) {
        UnicodeScript.HAN -> HAN
        UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA -> KANA
        else -> s.name
    }

    private const val HAN = "HAN"
    private const val KANA = "KANA"

    /** Lines, table cells and items separated by the ideographic comma are each one cell. */
    private val CELL = Regex("[\n|\u3001]")
    private val FENCE = Regex("```[\\s\\S]*?```")
    private val INLINE_CODE = Regex("`[^`\\n]*`")
    private val URL = Regex("(?i)\\b(?:https?://|www\\.)\\S+")
    private val TAG = Regex("<[^<>\\n]*>")
    private val QUOTES = Regex("\u300C[^\u300D\n]*\u300D|\u300E[^\u300F\n]*\u300F|\u201C[^\u201D\n]*\u201D|\"[^\"\n]*\"|\u300A[^\u300B\n]*\u300B")
    /** Only the innermost pair of parentheses is matched, and removed repeatedly until none is left; half-width and full-width parentheses can be mixed. */
    private val PARENS = Regex("[(\uFF08][^()\uFF08\uFF09\n]*[)\uFF09]")
}

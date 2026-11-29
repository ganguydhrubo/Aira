package com.ganguydhrubo.aira.core.learn.skills

import com.ganguydhrubo.aira.core.learn.memory.NumberText

/**
 * When distilling a skill, removes this run's specific values: text inside quotes in the goal and the answer, digit strings of 2+ digits, amounts;
 * when drafting, the screen text quoted by verification and the text typed this time are also treated as specific values. Personal names are not recognised - this relies on quotes and the user reviewing it.
 * All text is first normalised (NFKC; separated digits are merged into one run of ASCII digits), and comparison and replacement use the same basis.
 */
object SkillRedactor {
    const val PLACEHOLDER = "<param>"

    private val QUOTED = listOf("\u300C", "\u300D", "\u300E", "\u300F", "“", "”", "\"", "\"", "‘", "’")
        .chunked(2).map { (open, close) -> Regex(Regex.escape(open) + "([^" + Regex.escape(close) + "\\n]+)" + Regex.escape(close)) }
    private val AMOUNT = Regex("[¥$€£]\\s*\\d+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?\\s*(?i:dollars?|usd|bucks|yuan|rmb|euros?|eur|pounds?|gbp|rupees?|inr)\\b")
    private val DIGITS = Regex("\\d{2,}")
    private val ONLY_DIGITS = Regex("\\d+")
    private val PIECE_SPLIT = Regex("[\\s,.:;!?\u3001\u3002\u00B7]+")
    /** These lines in the draft header are identifiers and are not scanned for digits (run id, package name); exempt only inside the header. */
    private val KEEP_LINES = Regex("^(?:name|apps|packages|domains|learned_from|source):")

    fun norm(s: String): String = NumberText.collapse(s)

    fun literals(goal: String, criteria: List<String>): Set<String> {
        val out = LinkedHashSet<String>()
        fun quoted(t: String) = QUOTED.forEach { re -> re.findAll(t).forEach { out += it.groupValues[1].trim() } }
        val g = norm(goal)
        quoted(g)
        out += numbers(g)
        criteria.map(::norm).forEach(::quoted)
        return keep(out)
    }

    /**
     * The whole text (screen text quoted by verification, typed text), the digits and amounts in it, and the pieces split at whitespace and punctuation all count as specific values
     * (in "Sam: see you tomorrow" the name must also be replaced when it appears on its own).
     */
    fun textLiterals(texts: List<String>): Set<String> =
        keep(texts.map(::norm).flatMap { t -> listOf(t.trim()) + numbers(t) + t.split(PIECE_SPLIT) })

    /** Longest first, so a short value does not split a long one; pure digits only replace a whole run of digits ("12" does not touch "1200"). */
    fun redact(md: String, literals: Set<String>): String {
        var out = norm(md)
        for (lit in keep(literals.map(::norm)).sortedByDescending { it.length }) {
            out = if (ONLY_DIGITS.matches(lit)) Regex("(?<!\\d)" + lit + "(?!\\d)").replace(out, PLACEHOLDER)
            else out.replace(lit, PLACEHOLDER)
        }
        return out
    }

    /**
     * The full draft is scanned once more: remaining amounts and digit strings of 2+ digits are all replaced (order numbers, phone numbers and prices are mostly values of this run);
     * [keepDigits] are digits that come with app names (appearing in built-in skill names and aliases), and are kept.
     */
    fun scrubNumbers(md: String, keepDigits: Set<String>): String {
        val lines = norm(md).lines()
        val frontEnd = if (lines.firstOrNull()?.trimEnd() == "---") (1 until lines.size).firstOrNull { lines[it].trimEnd() == "---" } ?: -1 else -1
        return lines.mapIndexed { i, line ->
            if (i in 1 until frontEnd && KEEP_LINES.containsMatchIn(line)) line
            else DIGITS.replace(AMOUNT.replace(line) { m -> if (m.value.filter(Char::isDigit) in keepDigits) m.value else PLACEHOLDER }) { m ->
                if (m.value in keepDigits) m.value else PLACEHOLDER
            }
        }.joinToString("\n")
    }

    private fun numbers(t: String) = AMOUNT.findAll(t).map { it.value.trim() } + DIGITS.findAll(t).map { it.value }

    // Replacing a one-letter value would mess up the body (e.g. "I", "a"); pure digits are exempt
    private fun keep(values: Iterable<String>) =
        values.map { it.trim() }.filter { it.isNotEmpty() && (it.length >= 2 || ONLY_DIGITS.matches(it)) }.toSet()
}

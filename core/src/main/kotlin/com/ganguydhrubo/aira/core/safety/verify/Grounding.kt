package com.ganguydhrubo.aira.core.safety.verify

/**
 * Code backstop: after the verifier says pass, check the text evidence once more with a rule that does not depend on the model. The code checks only what it can check reliably: whether something is literally there,
 * not whether a value belongs to the thing the answer says it does (that is for the verifier model, see the verifier prompt). In the answer body (before "Basis:"):
 * - Quoted original text ("...", curly quotes, 'single' quotes; except what is already in the goal) must be found in some material;
 *   a quote that uses a single letter in place of a number the answer itself wrote ("Today +N" for "Today +2,271" in the body) speaks of the answer's own wording, not of text on screen;
 * - Numbers with a unit, currency, percent sign or magnitude (k/M/B, thousand/million/billion), decimals, integers of three or more digits, and ids embedded in letters must be found in some material as whole words;
 * - Dates and times (Oct 23, 2026-10-23, 14:05) must be found the same way.
 * In "Basis:" only quotes are checked: each quote must be found in some material (a ... in a quote splits it into parts, and all parts must be in the same place);
 * the rest of the text in the basis (source, web address, read time, counts in the narration) is not a fact to check: a match helps to locate, a mismatch does not veto.
 * Integers of two digits or fewer with no unit are never required anywhere. Numbers in the goal and its original text count as known.
 * Two more sources also count as known, each proving only what it can prove: if the goal or the evidence says "tomorrow" or "Tuesday", the day computed from the runtime clock;
 * the result of an arithmetic expression written in the answer (a operator b = c, where a and b are both found in the evidence), and the rounding of a number that says it is approximate (about, approx, ~, ≈).
 * Both sides are normalised before comparing: full-width / half-width (NFKC), zero-width characters, citation numbers and footnotes, thousands separators, k/M/B scaling, punctuation and whitespace; both sides are compared line by line,
 * a line of the answer is not joined to the next (list numbers at the start of a line are removed per line), the material is not joined into one long string; the "Current app:" line does not count as screen text.
 * Citation numbers are bounded with explicit lookarounds, not \b: a word boundary would treat letters and digits as one run and read the 46 in "@e46shows" as a number in the answer.
 */
internal object Grounding {
    private val QUOTED = Regex("“([^”]*)”|\"([^\"]*)\"|‘([^’]*)’")
    private val EVIDENCE = Regex("(?i:basis|evidence)\\**\\s*:")
    /**
     * A magnitude after a number (thousand / million / billion with only whitespace between, or a K / M / B / k right after the number, e.g. "1.2 million views" or "5.3K"; punctuation in between means it is not a magnitude);
     * letters that continue a word are not magnitudes (kg, MB, Mbps). A leading ordinal at the start of a line or quote ("5 Spirited Away") is removed first by [ORDINAL].
     */
    private val NUMBER = Regex("(?<!\\d)(?<!\\d[.,])\\d+(?:[.,]\\d+)*(?!\\d)((?:[ \\t]*(?i:thousand|million|billion)(?![A-Za-z])|[kKMB](?![A-Za-z])))?")
    private val THOUSANDS = Regex("^\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?$")
    /** Words right after a number that show it is a quantity (an ordinal is never followed by them): units, magnitudes. */
    private const val UNIT_WORDS = "[A-Za-z%℃°]"

    /** An ordinal is not a value to check: Step/Item/Page/Row N, the first/last N results..., Top N, No.N, #N, list numbers at the start of a line (1. 2) 3)). A year such as "Season 2026" is a value, not an ordinal.
     * The words must stand alone: the "row" at the end of "tomorrow 35°" does not make 35 an ordinal. */
    private val ORDINAL = Regex(
        "(?<![A-Za-z])(?i:(?:step|item|page|row|line|chapter|episode|result|rank|position)[ \\t]+\\d+)|(?<![A-Za-z])(?i:(?:first|last)[ \\t]+\\d+(?=[ \\t]+(?:results?|items?|rows?|lines?|entries|names?|posts?|videos?|messages?|songs?|tracks?)))|(?<![A-Za-z])(?i:top)[ \\t]*\\d+|(?<![A-Za-z])(?i:no)\\.[ \\t]*\\d+|#\\d+" +
            "|(?m)^[ \\t]*\\d+[ \\t]*[.)](?!\\d)" +
            // An ordinal at the start of a line or quote followed by a space is a name ("5 Spirited Away..."): not a value
            "|(?m)(?:^|(?<=[“\"‘]))[ \\t]*\\d{1,3}[ \\t]*[.](?!\\d)|(?m)(?:^|(?<=[“\"‘]))[ \\t]*\\d{1,3}[ \\t]+(?=\\p{L})(?!$UNIT_WORDS)",
    )
    /** An English month name (full or abbreviated), as a whole word. */
    private const val MONTH = "(?<![A-Za-z])(?i:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)(?![A-Za-z])"
    private val MONTH_NUMBER = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    /** A date component: a run of digits or a month name. */
    private val COMPONENT = Regex("\\d+|$MONTH")

    /** Dates and times; with . as separator only year.month.day (three parts) is accepted, so 1561.5 is not read as a date. */
    private val DATE = Regex(
        "(?<!\\d)(?:$MONTH\\.?[ \\t]+\\d{1,2}(?:st|nd|rd|th)?(?:,?[ \\t]+\\d{4})?(?!\\d)|\\d{1,2}(?:st|nd|rd|th)?[ \\t]+(?:of[ \\t]+)?$MONTH\\.?(?:,?[ \\t]+\\d{4})?|$MONTH\\.?[ \\t]+\\d{4}|\\d{4}\\s*[-/]\\s*\\d{1,2}(?:\\s*[-/]\\s*\\d{1,2})?|\\d{4}\\.\\d{1,2}\\.\\d{1,2}" +
            "|\\d{1,2}\\s*:\\s*\\d{2}(?:\\s*:\\s*\\d{2})?)(?!\\d)",
    )
    /** The unit right after a number that shows it is a measured value (a counting word like "items" does not count: the answer counted that itself). */
    private val UNIT_AFTER = Regex(
        "^\\s*(?:%|‰|℃|°|(?i:degrees?|dollars?|euros?|pounds?|yen|yuan|cents?|inch(?:es)?|miles?|kilometers?|kilometres?|meters?|metres?|centimeters?|centimetres?|millimeters?|millimetres?|kilograms?|kilos?|grams?|tonnes?|tons?|lbs?|ounces?|hours?|hrs?|minutes?|mins?|seconds?|secs?|milliseconds?|years?|stars?|USD|EUR|GBP|CNY|RMB)(?![A-Za-z])" +
            "|(?:km|cm|mm|kg|mAh|GB|MB|KB|TB|Hz|ms|[kKwWmgGM])(?![A-Za-z]))",
    )
    private val CURRENCY_BEFORE = Regex("[¥$€£]\\s*$")
    private val ZERO_WIDTH = Regex("[\\u200B\\u200C\\u200D\\uFEFF\\u2060]")
    /** Emphasis and code marks in the answer (**bold**, __bold__, ~~strike~~, `code`) are only layout, not content; a single * may be a multiplication sign and is left alone. */
    private val MARKUP = Regex("\\*\\*|__|~~|`")
    private val FRAGMENT_BREAK = Regex("[^\\p{L}]+")
    private val PIECE_BREAK = Regex("[^\\p{L}\\p{N}]+")
    /**
     * How different models write citations: element numbers (@e16, @v2, possibly inside brackets), square-bracket footnotes ([1], [^2]).
     * They are not part of the answer's content and are removed before comparing. Bounded with lookarounds: a citation followed straight by letters (@e46shows)
     * or glued after a word (thousand@e47) must also be recognised; one that runs on into a domain (name@e46mail.com) is an e-mail address, not a citation.
     */
    private val REF_CITATION = Regex(
        "[(\\[]\\s*@[ev]\\d+(?:\\s*,\\s*@[ev]\\d+)*\\s*[)\\]]|(?<![0-9_])@[ev]\\d+(?!\\d)(?![A-Za-z0-9-]*\\.[A-Za-z])",
    )
    private val FOOTNOTE = Regex("\\[\\^?\\d{1,3}]")
    private val MAGNITUDE = mapOf("billion" to 9, "b" to 9, "million" to 6, "m" to 6, "thousand" to 3, "k" to 3)
    const val APP_HEADER = "Current app:"
    /** A text fragment in the basis that is too short matches any screen by chance ("on screen", "settings"), so it does not count. */
    private const val MIN_FRAGMENT = 4
    /** How many characters a line of the screen must have to count when it appears in the basis. */
    private const val MIN_LINE_IN_BASIS = 2

    private data class Num(val value: String, val magnitude: String) {
        /** The value scaled by its magnitude (5.3 thousand equals 5300); null if it cannot be computed. */
        val scaled: String? = value.toBigDecimalOrNull()?.let { v ->
            (MAGNITUDE[magnitude.lowercase()]?.let { v.movePointRight(it) } ?: v).stripTrailingZeros().toPlainString()
        }
        fun matches(screen: Num) = (value == screen.value && (magnitude.isEmpty() || magnitude == screen.magnitude)) ||
            (scaled != null && scaled == screen.scaled)
    }

    /** [Token]: an id embedded in Latin letters (G7541, a3f899c), compared as one whole word, not as a number. [Quote] includes quotes in the basis. */
    enum class Kind { Quote, Number, Date, Token }

    /** A concrete fact in the answer. Numbers and dates can be written as text; only a quote with no digits can exist only on screen (e.g. the selected state of a radio button). */
    data class Claim(val kind: Kind, val text: String) {
        val visualOnly: Boolean get() = kind == Kind.Quote && text.none(Char::isDigit)
    }

    /**
     * Result of the backstop. [unmatched] are the facts not found in any evidence source; [anchored] means at least one fact, or one place in the basis, matched.
     * [found]: true when matched, false when not, null when the answer has nothing to check (or only numbers matched, with no quote or basis to locate by).
     * [items] is the number of items in the answer that can be traced to evidence (used by the evaluation's answer_grounded, see [check]).
     */
    class Result(
        val found: Boolean?, val claims: List<Claim>, val unmatched: List<Claim>, val anchored: Boolean, val located: Boolean = false, val items: Int = 0,
    )

    /** After NFKC, … is already .... */
    private const val CUT = "..."
    /** The words in the answer right next to ... (compared only if at least a few characters). */
    private val BEFORE_CUT = Regex("([^\\n.“”\"]{2,20})\\.\\.\\.")

    private fun isCut(line: String) = line.trimEnd().endsWith(CUT)

    /**
     * Whether the answer rests on truncated text: the words in the answer right next to ..., and original text in quotes (with leading and trailing ... removed), appear on screen only in truncated lines,
     * and run right up to the cut. Truncated text is only part of the value and cannot be verified as a whole value.
     * Only truncation on screen counts: when the answer itself uses ... to leave out the second half of a quote and the screen line is complete, it is not truncation.
     */
    fun builtOnTruncated(answer: String, screens: List<String>): Boolean {
        val a = canon(answer)
        val raw = screens.flatMap { canon(it).lines() }.filter { it.isNotBlank() && !it.startsWith(APP_HEADER) }
        fun onlyOnCutLines(piece: String): Boolean {
            val p = norm(piece)
            if (p.length < 2) return false
            val hits = raw.filter { p in norm(it) }
            return hits.isNotEmpty() && hits.all { l -> isCut(l) && norm(l.trimEnd().removeSuffix(CUT)).endsWith(p) }
        }
        // The quote starts with ... (the first half of the screen line was cut off): the text appears only in lines starting with ...
        fun onlyOnHeadCutLines(piece: String): Boolean {
            val p = norm(piece)
            if (p.length < 2) return false
            val hits = raw.filter { p in norm(it) }
            return hits.isNotEmpty() && hits.all { l -> l.trimStart().startsWith(CUT) && norm(l.trimStart().removePrefix(CUT)).startsWith(p) }
        }
        val quoted = quotes(a).map(String::trim)
        if (quoted.any { q -> q.endsWith(CUT) && onlyOnCutLines(q.removeSuffix(CUT)) }) return true
        if (quoted.any { q -> q.startsWith(CUT) && onlyOnHeadCutLines(q.removePrefix(CUT).removeSuffix(CUT)) }) return true
        if (quoted.any(::onlyOnCutLines)) return true
        // The words right next to ... may be preceded by the answer's own words ("requires Kotlin + Jetpack..."): compare the longest tail that appears on screen
        return BEFORE_CUT.findAll(a).any { m ->
            val cap = m.groupValues[1]
            val tail = cap.indices.map { cap.substring(it) }.firstOrNull { t -> norm(t).length >= 2 && raw.any { norm(t) in norm(it) } }
            tail != null && onlyOnCutLines(tail)
        }
    }

    /** Removes citation numbers and footnotes (not part of the answer's content). */
    fun stripRefs(s: String): String = s.replace(REF_CITATION, " ").replace(FOOTNOTE, " ")

    /** Normalises both sides before comparing: full-width / half-width (NFKC), zero-width characters, layout marks, citation numbers and footnotes. */
    private fun canon(s: String): String =
        stripRefs(java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC).replace(ZERO_WIDTH, "").replace(MARKUP, ""))

    private fun norm(s: String) = s.filter { it.isLetterOrDigit() }

    // Empty quotes ("" in JSON) have no original text to check: skip them, so they cannot abort the whole task
    private fun quotes(s: String) = QUOTED.findAll(s).mapNotNull { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } }.toList()

    private fun num(m: MatchResult): Num {
        val raw = m.value.substring(0, m.value.length - m.groupValues[1].length)
        return Num(if (THOUSANDS.matches(raw)) raw.replace(",", "") else raw, m.groupValues[1].trim())
    }

    private fun numbers(s: String): List<Num> = NUMBER.findAll(s).map(::num).toList()

    /**
     * The numbers in [s] that count as facts: those with a magnitude, unit or currency symbol, decimals, and integers of three or more digits.
     * Integers of two digits or fewer with no unit are counts, ordinals or ranks, and do not count.
     */
    private fun valueNumbers(s: String, known: Set<String>): List<Num> = NUMBER.findAll(s).mapNotNull { m ->
        val n = num(m)
        if (n.scaled != null && n.scaled in known) return@mapNotNull null
        val after = s.substring(m.range.last + 1, minOf(s.length, m.range.last + 14))
        val unit = n.magnitude.isNotEmpty() || UNIT_AFTER.containsMatchIn(after) || CURRENCY_BEFORE.containsMatchIn(s.substring(0, m.range.first))
        val decimal = '.' in n.value
        val long = n.value.substringBefore('.').substringBefore(',').length >= 3
        n.takeIf { unit || decimal || long }
    }.toList()

    /** A date component as a number string: digits without leading zeros, a month name as its month number. */
    private fun componentValue(t: String): String =
        if (t[0].isDigit()) t.trimStart('0').ifEmpty { "0" } else (MONTH_NUMBER.indexOf(t.take(3).lowercase()) + 1).toString()

    private fun components(s: String) = COMPONENT.findAll(s).map { componentValue(it.value) }.toList()

    /** The ways a date's components may be ordered on screen (year first, month first, day first; with or without the year). A time is only matched as written. */
    private fun dateVariants(c: List<String>, time: Boolean): List<List<String>> = when {
        time -> listOf(c)
        c.size == 3 && c.any { it.length == 4 } -> {
            val year = c.first { it.length == 4 }
            val rest = c.toMutableList().also { it.remove(year) }
            listOf(c, listOf(year, rest[0], rest[1]), listOf(year, rest[1], rest[0]), rest + year, listOf(rest[1], rest[0], year), rest, rest.reversed())
        }
        c.size == 2 -> listOf(c, c.reversed())
        else -> listOf(c)
    }

    /** Whether the date written as [d] is in [digits], the date components of a screen line. */
    private fun dateInDigits(d: String, digits: List<String>): Boolean =
        dateVariants(components(d), ':' in d).any { v -> v.isNotEmpty() && digits.windowed(v.size).any { it == v } }

    private fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'
    private fun Char.isAsciiAlnum() = isAsciiLetter() || this in '0'..'9'

    /**
     * Whether the number from [start] to [end] (exclusive) in [s] on screen is one whole word: the character before it must not be an ASCII letter or digit; when ASCII letters follow straight after,
     * they must end the run (a unit, e.g. 128GB) and not continue with digits. Digits in hashes, web address ids and ids like a3f899c do not count as numbers on screen.
     * Decimal points and thousands separators inside the number do not matter.
     */
    private fun wholeToken(s: String, start: Int, end: Int): Boolean {
        if (s.getOrNull(start - 1)?.isAsciiAlnum() == true) return false
        var i = end
        while (i < s.length && s[i].isAsciiLetter()) i++
        return i == end || i == s.length || s[i] !in '0'..'9'
    }

    /**
     * Which lines of [text] (by line number in [text]) match facts in the answer: when excerpts are given to the verifier model these lines are always kept ([EvidenceLedger.excerpt]). Not a checking rule.
     */
    fun hitLines(goal: String, answer: String, text: String, today: java.time.LocalDate? = null): Set<Int> {
        val r = check(goal, answer, listOf(text), today)
        val ok = r.claims.filter { it !in r.unmatched }
        if (ok.isEmpty()) return emptySet()
        val pieces = ok.filter { it.kind == Kind.Quote }.flatMap { q -> q.text.split(CUT).flatMap { it.split(PIECE_BREAK) } }.map(::norm).filter { it.length >= 2 }
        val raw = canon(text).lines()
        return raw.indices.filter { i ->
            val l = raw[i]
            if (l.isBlank() || l.startsWith(APP_HEADER)) return@filter false
            val line = lines(listOf(l)).single()
            pieces.any { it in line.text } || ok.any { c ->
                when (c.kind) {
                    Kind.Quote -> false
                    Kind.Number -> numbers(c.text).firstOrNull()?.let { n -> line.nums.any(n::matches) } == true
                    Kind.Date -> dateInDigits(c.text, line.digits)
                    Kind.Token -> c.text.lowercase() in line.tokens
                }
            }
        }.toSet()
    }

    /** The whole numbers in one line of the screen (see [wholeToken]). */
    private fun screenNumbers(s: String): List<Num> = NUMBER.findAll(s).mapNotNull { m ->
        val n = num(m)
        n.takeIf { wholeToken(s, m.range.first, m.range.first + m.value.length - m.groupValues[1].length) }
    }.toList()

    /** The whole date components (digit strings and month names) in one line of the screen (used for dates). */
    private fun screenComponents(s: String) = COMPONENT.findAll(s).filter { it.value[0].isLetter() || wholeToken(s, it.range.first, it.range.last + 1) }
        .map { componentValue(it.value) }.toList()

    private class Line(val text: String, val nums: List<Num>, val digits: List<String>, val tokens: Set<String>)

    private val ALNUM_RUN = Regex("[A-Za-z0-9]+")

    /** The Latin letter-and-digit runs in a line (compared as ids, case-insensitive). */
    private fun alnumRuns(s: String) = ALNUM_RUN.findAll(s).map { it.value.lowercase() }.toSet()

    /**
     * Every Latin word of [item] is a whole word in some line on screen (case-insensitive): "Sunny" is not seen in "Sunnyday Dolls".
     * Pieces in other scripts are left to [textIn] alone.
     */
    private fun latinWordsOn(item: String, ls: List<Line>): Boolean =
        item.split(PIECE_BREAK).filter { it.isNotEmpty() && it.all { c -> c.isAsciiAlnum() } }
            .all { w -> ls.any { w.lowercase() in it.tokens } }

    /**
     * The ids embedded in Latin letters in [s] (the number is not a whole word, see [wholeToken]), and the text with them replaced by blanks of the same length:
     * an id is checked as one whole value, and the digits inside it no longer count as numbers.
     */
    private fun idTokens(s: String): Pair<List<String>, String> {
        val ids = NUMBER.findAll(s).filterNot { m -> wholeToken(s, m.range.first, m.range.first + m.value.length - m.groupValues[1].length) }
            .mapNotNull { m ->
                var a = m.range.first
                var b = m.range.last + 1
                while (a > 0 && s[a - 1].isAsciiAlnum()) a--
                while (b < s.length && s[b].isAsciiAlnum()) b++
                a until b
            }.distinct().toList()
        var t = s
        ids.forEach { r -> t = t.replaceRange(r, " ".repeat(r.last - r.first + 1)) }
        return ids.map { s.substring(it) } to t
    }

    private fun lines(screens: List<String>) = screens.flatMap { canon(it).lines() }
        .filter { it.isNotBlank() && !it.startsWith(APP_HEADER) }.map { Line(norm(it), screenNumbers(it), screenComponents(it), alnumRuns(it)) }

    /** At least one line of the quote (which may span several lines) can be found in some line on screen. */
    fun quoteInReads(quote: String, screens: List<String>): Boolean {
        val ls = lines(screens)
        return canon(quote).lines().map(::norm).filter { it.length >= 2 }.any { q -> ls.any { q in it.text } }
    }

    /** true when matched, false when not; null when the answer has nothing to check. */
    fun found(goal: String, answer: String, screens: List<String>): Boolean? = check(goal, answer, screens).found

    /** Relative days: today, tomorrow, the day after tomorrow, yesterday, and weekday names. */
    private val RELATIVE_DAY = Regex("(?i)(?<![A-Za-z])(?:day after tomorrow|today|tomorrow|yesterday|(monday|tuesday|wednesday|thursday|friday|saturday|sunday))(?![A-Za-z])")
    /** The range looked at when turning a weekday into a date: yesterday to a week ahead. */
    private const val WEEK_AHEAD = 7L

    /** The date(s) [word] resolves to for [today] (a weekday may have two between yesterday and a week ahead). */
    private fun resolve(word: MatchResult, today: java.time.LocalDate): List<java.time.LocalDate> = when (word.value.lowercase()) {
        "today" -> listOf(today)
        "tomorrow" -> listOf(today.plusDays(1))
        "day after tomorrow" -> listOf(today.plusDays(2))
        "yesterday" -> listOf(today.minusDays(1))
        else -> {
            val dow = java.time.DayOfWeek.valueOf(word.groupValues[1].uppercase())
            (-1L..WEEK_AHEAD).map(today::plusDays).filter { it.dayOfWeek == dow }
        }
    }

    /** The year, month and day in a date written out; null when there is only year and month, or it is a time. */
    private fun dateParts(d: String): Triple<Int?, Int, Int>? {
        if (':' in d) return null
        val c = components(d).map { it.toInt() }
        val monthFirst = d.trim().firstOrNull()?.isLetter() == true
        return when {
            c.size == 3 && c[0] >= 1000 -> Triple(c[0], c[1], c[2])
            c.size == 3 && c[2] >= 1000 -> if (monthFirst) Triple(c[2], c[0], c[1]) else Triple(c[2], c[1], c[0])
            c.size == 2 && c.none { it >= 1000 } -> if (monthFirst) Triple(null, c[0], c[1]) else Triple(null, c[1], c[0])
            else -> null
        }
    }

    /**
     * Dates the runtime clock can testify for: a line in the goal or the evidence says something like "tomorrow" or "Tuesday", and the day computed from [today];
     * written as a concrete date in the answer body (outside quotes and "Basis:"), the clock vouches for it. A relative phrase only in the answer proves nothing; times, dates inside quotes,
     * and dates in the basis (the answer says it read them from the page) are not vouched for by the clock.
     */
    private fun clockDates(body: String, basis: String, said: List<String>, today: java.time.LocalDate?): Set<String> {
        today ?: return emptySet()
        val meant = said.flatMap { t -> RELATIVE_DAY.findAll(t).flatMap { resolve(it, today) }.toList() }.toSet()
        if (meant.isEmpty()) return emptySet()
        val plain = QUOTED.replace(body) { " ".repeat(it.value.length) }
        val quotedOrRead = quotes(body).joinToString("\n") + "\n" + basis
        return plain.lines().flatMap { DATE.findAll(it).toList() }.mapNotNull { m ->
            val text = m.value.trim()
            val (y, mo, d) = dateParts(text) ?: return@mapNotNull null
            if (DATE.findAll(quotedOrRead).any { it.value.trim() == text }) return@mapNotNull null
            text.takeIf { meant.any { it.monthValue == mo && it.dayOfMonth == d && (y == null || it.year == y) } }
        }.toSet()
    }

    private const val NUM_TOKEN = "(\\d+(?:,\\d{3})*(?:\\.\\d+)?)"
    /** One operand: may carry a currency symbol, a unit right after it (letters, ℃, °, %), and a source in brackets ("399 (product page)"). */
    private const val OPERAND = "([¥$€£]?)\\s*$NUM_TOKEN\\s*([\\p{L}℃°%]{0,12})\\s*(?:[(][^()\\n]{1,20}[)])?\\s*"
    /**
     * One arithmetic step written in the answer: a operator b = c (or ≈ c, = about c); operators are + - − × * ÷ /. When c is followed by %, the result of ÷ and / is compared as a percentage.
     */
    private val EXPRESSION = Regex(
        OPERAND + "([+\\-−×*÷/])\\s*" + OPERAND + "(=|≈)\\s*((?i:approximately|approx\\.?|about)|~|≈)?\\s*([¥$€£]?)\\s*$NUM_TOKEN(\\s*%)?\\s*([\\p{L}℃°]{0,12})",
    )

    /** A standard unit: its dimension and the factor that converts it to the base unit. */
    private class Unit(val dimension: String, val factor: java.math.BigDecimal)

    /**
     * Synonyms and conversions of standard units (a closed table, no other guessing): kilometers/km, meters/m, yuan/RMB/CNY/¥, grams/g, kilograms/kg,
     * hours/h, minutes/min, %/percent. The longest spelling is recognised first.
     */
    private val UNITS: List<Pair<String, Unit>> = listOf(
        "kilometers" to Unit("length", java.math.BigDecimal(1000)), "kilometres" to Unit("length", java.math.BigDecimal(1000)), "kilometer" to Unit("length", java.math.BigDecimal(1000)), "kilometre" to Unit("length", java.math.BigDecimal(1000)), "km" to Unit("length", java.math.BigDecimal(1000)),
        "meters" to Unit("length", java.math.BigDecimal.ONE), "metres" to Unit("length", java.math.BigDecimal.ONE), "meter" to Unit("length", java.math.BigDecimal.ONE), "metre" to Unit("length", java.math.BigDecimal.ONE), "m" to Unit("length", java.math.BigDecimal.ONE),
        "yuan" to Unit("cny", java.math.BigDecimal.ONE), "CNY" to Unit("cny", java.math.BigDecimal.ONE), "RMB" to Unit("cny", java.math.BigDecimal.ONE), "¥" to Unit("cny", java.math.BigDecimal.ONE),
        "kilograms" to Unit("mass", java.math.BigDecimal(1000)), "kilogram" to Unit("mass", java.math.BigDecimal(1000)), "kg" to Unit("mass", java.math.BigDecimal(1000)),
        "grams" to Unit("mass", java.math.BigDecimal.ONE), "gram" to Unit("mass", java.math.BigDecimal.ONE), "g" to Unit("mass", java.math.BigDecimal.ONE),
        "hours" to Unit("time", java.math.BigDecimal(3600)), "hour" to Unit("time", java.math.BigDecimal(3600)), "hrs" to Unit("time", java.math.BigDecimal(3600)), "hr" to Unit("time", java.math.BigDecimal(3600)), "h" to Unit("time", java.math.BigDecimal(3600)),
        "minutes" to Unit("time", java.math.BigDecimal(60)), "minute" to Unit("time", java.math.BigDecimal(60)), "mins" to Unit("time", java.math.BigDecimal(60)), "min" to Unit("time", java.math.BigDecimal(60)),
        "percent" to Unit("percent", java.math.BigDecimal.ONE), "%" to Unit("percent", java.math.BigDecimal.ONE),
    ).sortedByDescending { it.first.length }

    /** The standard unit recognised in the currency symbol and the letters after the number; null when not recognised (counted as no unit written). */
    private fun unitOf(before: String, after: String): Unit? =
        UNITS.firstOrNull { (k, _) -> before == k }?.second ?: UNITS.firstOrNull { (k, _) -> after.startsWith(k, ignoreCase = k.all { it.isAsciiLetter() }) && !after.drop(k.length).take(1).any { it.isAsciiLetter() } }?.second

    /** The unit of an operand in an expression: those in the table use the standard unit; ones written but not in the table (the dollar sign, miles...) each count as their own dimension and only agree with the same kind. */
    private fun operandUnit(before: String, after: String): Unit? =
        unitOf(before, after) ?: (before + after.trim()).takeIf { it.isNotBlank() }?.let { Unit("other:" + it.lowercase(), java.math.BigDecimal.ONE) }
    /** A mark right before a number that says it is approximate. */
    private val APPROX_BEFORE = Regex("(?:(?i:approximately|approx\\.?|about|around)|[~≈])\\s*[¥$€£]?\\s*$")

    /**
     * [x] is the result of rounding [d]: when not approximate, only rounding to the last digit as written in [x] counts (integers must be equal, decimals by decimal places);
     * when it says it is approximate (about, ≈) trailing 0s also count as precision (900 rounded to the hundreds), and the relative error must not exceed [MAX_ROUND_ERROR].
     */
    private fun roundsTo(x: java.math.BigDecimal, d: java.math.BigDecimal, approx: Boolean): Boolean {
        val diff = (x - d).abs()
        if (diff.signum() == 0) return true
        val power = when {
            x.scale() > 0 -> -x.scale()
            approx -> minOf(-x.stripTrailingZeros().scale(), MAX_ROUND_POWER).coerceAtLeast(0)
            else -> 0
        }
        val half = java.math.BigDecimal.ONE.scaleByPowerOfTen(power).divide(java.math.BigDecimal(2))
        if (diff > half) return false
        return !approx || (d.signum() != 0 && diff.divide(d.abs(), java.math.MathContext.DECIMAL64) <= MAX_ROUND_ERROR)
    }

    private const val MAX_ROUND_POWER = 6
    private val MAX_ROUND_ERROR = java.math.BigDecimal("0.05")
    private val HUNDRED = java.math.BigDecimal(100)

    private fun plainValue(s: String) = s.replace(",", "").toBigDecimalOrNull()

    /**
     * An expression written in the answer with both operands matched in the evidence, and its result ("6363−5464=899"): returns how the result is written (the same way as the number in the answer).
     * [grounded] tells whether a number is matched in the evidence (not counting numbers in the goal).
     */
    private fun computed(body: String, grounded: (String) -> Boolean): Set<String> = body.lines().flatMap { EXPRESSION.findAll(it).toList() }.mapNotNull { m ->
        val g = m.groupValues
        val (aCur, aRaw, aUnit, op) = listOf(g[1], g[2], g[3], g[4])
        val (bCur, bRaw, bUnit, eq) = listOf(g[5], g[6], g[7], g[8])
        val (approxWord, cCur, cRaw, pct) = listOf(g[9], g[10], g[11], g[12])
        val cUnitText = g[13]
        if (!grounded(aRaw) || !grounded(bRaw)) return@mapNotNull null
        var a = plainValue(aRaw) ?: return@mapNotNull null
        var b = plainValue(bRaw) ?: return@mapNotNull null
        var c = plainValue(cRaw) ?: return@mapNotNull null
        val mc = java.math.MathContext.DECIMAL64
        // Addition and subtraction need the same dimension: those with a unit are converted to the standard unit (kilometers and km are the same, kilometers and meters differ by 1000 times); an expression with different dimensions does not count
        if (op in setOf("+", "-", "−")) {
            val ua = operandUnit(aCur, aUnit)
            val ub = operandUnit(bCur, bUnit)
            val uc = unitOf(cCur, if (pct.isNotBlank()) "%" else cUnitText)
            val units = listOfNotNull(ua, ub, uc)
            if (units.map { it.dimension }.distinct().size > 1) return@mapNotNull null
            val base = ua ?: ub ?: uc
            if (base != null) {
                a = a * (ua ?: base).factor; b = b * (ub ?: base).factor
                c = c * (uc ?: ua ?: base).factor
            }
        }
        val r = when (op) {
            "+" -> a + b
            "-", "−" -> a - b
            "×", "*" -> a * b
            else -> if (b.signum() == 0) return@mapNotNull null else a.divide(b, mc)
        }
        val result = if (pct.isNotBlank() && (op == "÷" || op == "/")) r * HUNDRED else r
        val approx = eq == "≈" || approxWord.isNotEmpty()
        cRaw.replace(",", "").takeIf { roundsTo(c, result, approx) }
    }.toSet()

    /** A single letter standing for a number in a quote ("Today +N": the N). */
    private val PLACEHOLDER = Regex("(?<![A-Za-z])[A-Za-z](?![A-Za-z])")

    /**
     * The quote [q] speaks of the answer's own wording: it has letters standing for numbers, and after replacing the letters with numbers it is exactly a stretch written in the answer body (outside quotes) ("Today +N" for "Today +2,271").
     */
    private fun template(q: String, plain: String): Boolean {
        if (!PLACEHOLDER.containsMatchIn(q)) return false
        val pattern = q.trim().split(Regex("\\s+")).joinToString("\\s*") { w ->
            PLACEHOLDER.split(w).joinToString("\\d+(?:[.,]\\d+)*") { Regex.escape(it) }
        }
        return Regex(pattern).containsMatchIn(plain)
    }

    private val EMPHASIS = Regex("\\*\\*|__|`")
    /** List marks at the start of a line (1. 2) 3) ① - * •). */
    private val LIST_MARK = Regex("^[ \\t]*(?:\\(?\\d{1,3}[.):]|[①-⑳]|[-*•·])[ \\t]*")
    /** The value in a "label: value" list line. */
    private val LABEL_VALUE = Regex("^[^:]{1,12}:\\s*(.+)$")
    /** An item must have at least this many characters (a single character or punctuation is on every screen and cannot be used to pad the count). */
    private const val MIN_ITEM = 2

    fun check(goal: String, answer: String, screens: List<String>, today: java.time.LocalDate? = null): Result {
        val a = canon(answer)
        val entries = screens.map { lines(listOf(it)) }
        val ls = entries.flatten()
        val g = canon(goal)
        val goalNums = numbers(g).map { it.value }.toSet()
        // Numbers in the goal are compared by value (1000.0 and 1000 are the same number)
        val goalValues = numbers(g).mapNotNull { it.scaled }.toSet()
        val goalText = norm(g).lowercase()
        val at = EVIDENCE.find(a)
        val basis = at?.let { a.substring(it.range.last + 1) }.orEmpty()
        val body = at?.let { a.substring(0, it.range.first) } ?: a

        fun numOnScreen(n: Num) = ls.any { l -> l.nums.any(n::matches) }
        /** [q] in the lines [where]: the whole thing in one line, or each part split at punctuation and whitespace in some line (numbers in it compared as whole numbers). */
        fun textIn(q: String, where: List<Line>): Boolean {
            val t = norm(q)
            if (t.isEmpty() || where.any { t in it.text }) return true
            val pieces = q.split(PIECE_BREAK).map(::norm).filter(String::isNotEmpty)
            // An ordinal at the start of a line ("5 Spirited Away") or digits inside letters (AQ3A) are not numbers and are not compared
            return pieces.size > 1 && pieces.all { p -> where.any { p in it.text } } &&
                screenNumbers(ORDINAL.replace(q.trim(), " ")).all { n -> where.any { l -> l.nums.any(n::matches) } }
        }
        /** The quote is in one source: the parts split by ... each match and are in the same place. */
        fun quoteFound(q: String): Boolean {
            val parts = q.split(CUT).filter { norm(it).isNotEmpty() }.ifEmpty { listOf(q) }
            return entries.any { e -> parts.all { textIn(it, e) } }
        }
        fun dateOnScreen(d: String): Boolean = ls.any { l -> dateInDigits(d, l.digits) }

        // Take values line by line: a line of the answer is not joined to the next, and list numbers at the start of a line are removed per line
        fun values(line: String): List<Claim> {
            val dates = DATE.findAll(line).map { it.value }.filter { d -> components(d).any { it !in goalNums } }.toList()
            val (ids, plain) = idTokens(ORDINAL.replace(DATE.replace(line, " "), " "))
            return dates.map { Claim(Kind.Date, it.trim()) } + ids.filter { norm(it).lowercase() !in goalText }.map { Claim(Kind.Token, it) } +
                valueNumbers(plain, goalValues).map { Claim(Kind.Number, it.value + it.magnitude) }
        }
        val plainBody = QUOTED.replace(body, " ")
        val bodyQuotes = quotes(body).filter { norm(it).length >= 2 && norm(it).lowercase() !in goalText && !template(it, plainBody) }
        val basisQuotes = quotes(basis).filter { norm(it).length >= 2 }
        val bodyLines = body.lines().map { it.replace(EMPHASIS, "") }
        val lineClaims = bodyLines.map(::values)
        val claims = (bodyQuotes.map { Claim(Kind.Quote, it) } + lineClaims.flatten() + basisQuotes.map { Claim(Kind.Quote, it) }).distinct()

        // Where the goal or evidence says "tomorrow" or "Tuesday": every line of the goal and the evidence
        val byClock = clockDates(body, basis, listOf(g) + screens.flatMap { canon(it).lines() }.filter { it.isNotBlank() && !it.startsWith(APP_HEADER) }, today)
        fun matched(c: Claim) = when (c.kind) {
            Kind.Quote -> quoteFound(c.text)
            Kind.Number -> numbers(c.text).firstOrNull()?.let(::numOnScreen) ?: false
            Kind.Date -> dateOnScreen(c.text) || c.text in byClock
            Kind.Token -> ls.any { c.text.lowercase() in it.tokens }
        }
        // Numbers matched in the evidence (numbers in the goal do not count: a result computed from numbers the goal gave must still be read on screen)
        fun grounded(n: Num) = (n.scaled == null || n.scaled !in goalValues) && numOnScreen(n)
        fun groundedRaw(raw: String) = numbers(raw).firstOrNull()?.let(::grounded) == true
        val known = a.lines().flatMap { numbers(ORDINAL.replace(DATE.replace(it, " "), " ")) }.filter(::grounded).mapNotNull { it.scaled?.toBigDecimalOrNull() }
        // The result of a written expression, and numbers that say they are approximate (about, ≈) and, rounded to the written precision, equal a matched number
        val derivedNums = computed(body, ::groundedRaw) + body.lines().flatMap { line ->
            NUMBER.findAll(line).mapNotNull { m ->
                val n = num(m)
                val x = n.scaled?.toBigDecimalOrNull() ?: return@mapNotNull null
                if (!APPROX_BEFORE.containsMatchIn(line.substring(0, m.range.first))) return@mapNotNull null
                (n.value + n.magnitude).takeIf { known.any { roundsTo(x, it, approx = true) } }
            }.toList()
        }
        val unmatched = claims.filterNot { matched(it) || (it.kind == Kind.Number && it.text in derivedNums) }

        // Text in the basis outside quotes only helps to locate (one match is enough); a mismatch does not veto
        val basisNorm = norm(basis)
        val fragments = QUOTED.replace(basis, " ").split(FRAGMENT_BREAK).map(::norm).filter { it.length >= MIN_FRAGMENT }
        val located = (basisQuotes.isNotEmpty() && basisQuotes.all(::quoteFound)) || fragments.any { f -> ls.any { f in it.text } } ||
            ls.any { it.text.length >= MIN_LINE_IN_BASIS && it.text in basisNorm }

        val quoteMatched = claims.any { it.kind == Kind.Quote && it !in unmatched }
        val found = when {
            unmatched.isNotEmpty() -> false
            quoteMatched || located -> true
            // No quote and the basis did not locate: only numbers matched, and numbers may be on screen by chance, so they alone do not count as a match
            else -> null
        }

        // Items that can be traced to evidence: lines of the answer with a matched fact (identical lines count once), plus list items with no value whose whole text is in some line on screen;
        // take the larger of that and the number of different facts matched
        val okClaims = claims.filter { it !in unmatched }.toSet()
        val rows = mutableSetOf<String>()
        val bare = mutableSetOf<String>()
        bodyLines.forEachIndexed { i, raw ->
            val key = norm(raw)
            if (key.isEmpty()) return@forEachIndexed
            val inLine = lineClaims[i] + quotes(raw).map { Claim(Kind.Quote, it) }
            if (inLine.any { it in okClaims }) { rows += key; return@forEachIndexed }
            if (inLine.isNotEmpty() || !LIST_MARK.containsMatchIn(raw)) return@forEachIndexed
            val item = raw.replace(LIST_MARK, "").trim().let { t -> LABEL_VALUE.find(t)?.groupValues?.get(1) ?: t }
            if (norm(item).length >= MIN_ITEM && norm(item).lowercase() !in goalText && textIn(item, ls) && latinWordsOn(item, ls)) bare += norm(item)
        }
        val okInBody = (bodyQuotes.map { Claim(Kind.Quote, it) } + lineClaims.flatten()).filter { it in okClaims }.toSet()
        val items = maxOf(rows.size, okInBody.size) + bare.size
        return Result(found, claims, unmatched, anchored = located || claims.size > unmatched.size, located = located, items = items)
    }
}

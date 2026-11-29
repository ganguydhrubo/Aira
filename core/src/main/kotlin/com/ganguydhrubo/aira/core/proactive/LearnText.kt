package com.ganguydhrubo.aira.core.proactive

import com.ganguydhrubo.aira.core.learn.memory.SensitiveFilter
import java.text.Normalizer

/**
 * Two literal checks for short text to be stored (topic names, contact display names): looks like a link, or has a long digit run (order numbers, phone numbers, verification codes and the like).
 * Both run on text unified to NFKC for full/half width ([nfkc]), so full-width forms cannot slip past.
 */
internal object LearnText {
    // Only listed top-level domains are recognised, so ordinary names like Node.js, Vue.js, README.md are not taken for links. So unlisted domains are still not recognised;
    // ones that are common words, common names or company-name suffixes (to, in, id, de, us, one, wang, au, page, art, ltd…) are left out on purpose:
    // "Mr.Wang" and "Co.Ltd" are not links
    private const val TLDS =
        "com|cn|net|org|io|co|me|app|top|xyz|info|cc|tv|ly|gl|link|site|shop|vip|ink|ai|" +
            "dev|edu|gov|mil|int|tech|club|online|store|live|pro|mobi|biz|cloud|work|fun|icu|red|asia|wiki|news|email|" +
            "uk|hk|tw|jp|kr|fr|ru|eu|ca|br|mx|sg"
    private val URL_LIKE = Regex(
        "(?:[a-z][a-z0-9+.-]*://|www\\.|[a-z0-9-]+\\.(?:$TLDS)(?![a-z0-9]))",
        RegexOption.IGNORE_CASE,
    )

    fun nfkc(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC)

    fun urlLike(nfkc: String): Boolean = URL_LIKE.containsMatchIn(nfkc)

    /** Has a digit run longer than [LearnTuning.DIGIT_RUN_MAX], or a number written in groups ([groupedEnd]). */
    fun longDigits(nfkc: String): Boolean = longestDigitRun(nfkc) > LearnTuning.DIGIT_RUN_MAX || hasGrouped(nfkc)

    private val URL_SPAN = Regex(
        "(?:[a-z][a-z0-9+.-]*://\\S+|www\\.\\S+|[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.(?:$TLDS)(?![a-z0-9])(?:/\\S*)?)",
        RegexOption.IGNORE_CASE,
    )

    /**
     * A summarised sentence (longer than a topic name, may carry amounts and dates) before storing: links are replaced whole with "…", digit runs longer than [maxDigits]
     * (order numbers, card numbers, phones) are also replaced with "…", and a number written in groups ("138 1234 5678", see [groupedEnd]) is replaced whole with "…";
     * short numbers (amounts, hours, dates) and dates stay. NFKC is applied first.
     */
    fun maskLinksAndLongNumbers(s: String, maxDigits: Int): String {
        val text = URL_SPAN.replace(nfkc(s), "…")
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (!Character.isDigit(cp)) {
                out.appendCodePoint(cp)
                i += Character.charCount(cp)
                continue
            }
            val date = dateEnd(text, i)
            if (date > 0) {
                out.append(text, i, date)
                i = date
                continue
            }
            val grouped = groupedEnd(text, i, maxDigits)
            if (grouped > 0) {
                out.append('…')
                i = grouped
                continue
            }
            var j = i
            var digits = 0
            while (j < text.length && Character.isDigit(text.codePointAt(j))) {
                j += Character.charCount(text.codePointAt(j))
                digits++
            }
            if (digits > maxDigits) out.append('…') else out.append(text, i, j)
            i = j
        }
        return out.toString()
    }

    /**
     * Whether text to be stored (sentences, topic names, contact display names) passes the sensitive-info check: besides the main [SensitiveFilter],
     * also checks login-credential forms it does not recognise ([authCode]). A hit drops the whole entry. [full] is the cleaned, uncut text.
     */
    fun sensitive(full: String): Boolean = SensitiveFilter.hit(full) != null || authCode(nfkc(full))

    // The character set does not start with a colon ("[:" may be read as the start of a named character class by Android's regex engine); the colon goes later
    /**
     * One-line overview of a summary before storing: cleaned to one line; the whole sentence is dropped (returns null) if it fails the sensitive-info check; links and long digit runs masked; cut to the length limit
     * ([LearnTuning.BRIEF_MAX_CJK] mainly for Japanese/Korean text, [LearnTuning.BRIEF_MAX] for others). Null when empty.
     */
    fun brief(raw: String): String? {
        val full = NoticeFilter.clean(raw, 1_000)
        if (full.isEmpty() || sensitive(full)) return null
        val masked = maskLinksAndLongNumbers(full, LearnTuning.NOTE_DIGIT_RUN_MAX)
        val max = if (mostlyCjk(masked)) LearnTuning.BRIEF_MAX_CJK else LearnTuning.BRIEF_MAX
        // Count by characters (code points), not UTF-16 units: fifty characters is fifty
        val end = if (masked.codePointCount(0, masked.length) <= max) masked.length else masked.offsetByCodePoints(0, max)
        return masked.substring(0, end).trim().ifEmpty { null }
    }

    /** At least thirty percent of the text is East Asian characters (Han, kana, Hangul). */
    private fun mostlyCjk(s: String): Boolean {
        var cjk = 0
        var total = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (!Character.isWhitespace(cp)) {
                total++
                val script = Character.UnicodeScript.of(cp)
                if (script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA ||
                    script == Character.UnicodeScript.KATAKANA || script == Character.UnicodeScript.HANGUL) cjk++
            }
            i += Character.charCount(cp)
        }
        return total > 0 && cjk * 10 >= total * 3
    }

    // Digits are always written \p{Nd} (decimal digits of all scripts, same meaning on the desktop JVM and Android), never \d; whitespace is only space and tab
    // (text is already cleaned to one line before it comes in). Ignore-case is not used (on the JVM it only covers ASCII): the whole text is lowercased first, and the word lists are all written in lowercase.
    private const val CODE = "(?:[a-z]{1,3}-)?\\p{Nd}{4,}|\\p{Nd}{3}[ -]\\p{Nd}{3,4}"
    private const val GAP = "[ \t:=,(\\[\u3010\u300c\u300e\u201c\"]{0,4}(?:(?:is|was|are|es|é)[ \t]*:?[ \t]*)?"
    // What follows a password word may be letters and digits mixed ("contrase\u00f1a abc12345"), but it must contain a digit: otherwise in Latin-script languages any word after it would count
    private const val SECRET = "(?=[a-z0-9]*\\p{Nd})[a-z0-9]{4,}"

    // Names for "a code used to log in or confirm identity" that [SensitiveFilter] does not recognise. Only this kind: pickup codes, redeem codes, invite codes, postcodes are not credentials and are not here.
    private const val AUTH_WORDS =
        "login code|log-in code|sign-in code|verification code|confirmation code|authentication code|authorization code|security code|sms code|one-time code|" +
            "\u8a8d\u8a3c\u30b3\u30fc\u30c9|\u78ba\u8a8d\u30b3\u30fc\u30c9|\u8a8d\u8a3c\u756a\u53f7|\u6697\u8a3c\u756a\u53f7|セキュリティコード|" +
            "인증번호|인증 ?코드|보안 ?코드|확인 ?코드|" +
            "c[oó]digo de (?:verificaci[oó]n|verificação|seguridad|segurança|confirmaci[oó]n|confirmação|acceso|acesso)|" +
            "код (?:подтверждения|проверки|доступа|авторизации|для входа)|проверочный код|" +
            "kode (?:verifikasi|otp|keamanan|konfirmasi|login|masuk)|" +
            "رمز التحقق|رمز التأكيد|رمز الدخول|کد تایید|کد تأیید|کد ورود"
    // Ways of saying "password" in forms and languages that [SensitiveFilter] does not recognise
    private const val PASSWORD_WORDS =
        "ワンタイムパスワード|パスワード|パスコード|비밀번호|contraseña|senha|пароль|kata sandi|كلمة المرور|رمز عبور"
    private val AUTH_THEN_CODE = Regex("(?:$AUTH_WORDS)$GAP(?:$CODE)")
    private val PASSWORD_THEN_SECRET = Regex("(?:$PASSWORD_WORDS)$GAP$SECRET")
    private val CODE_THEN_AUTH =
        Regex("(?<!\\p{Nd})\\p{Nd}{4,}[ \t]*(?:is|was)(?: your| the| my)?[ \t]*(?:$AUTH_WORDS|$PASSWORD_WORDS)")
    private val SPACES = Regex("[ \t]+")

    // A bare "code" in English: not counted when the word before it shows it is not a credential (zip code, error code…). With a colon, equals sign or "is" between, 4 digits count;
    // when only separated by spaces, 5 or more digits are needed — 4 digits are mostly a year ("… of Code 2026")
    private val ENGLISH_CODE = Regex(
        "(?<![a-z])codes?(?![a-z])(?:[ \t]*(?:[:=]|(?:is|was)(?![a-z])[ \t]*:?)[ \t]*(?:$CODE)" +
            "|[ \t]{1,2}(?:(?:[a-z]{1,3}-)?\\p{Nd}{5,}|\\p{Nd}{3}[ -]\\p{Nd}{3,4}))",
    )
    private val CODE_IS_YOUR = Regex("(?<!\\p{Nd})\\p{Nd}{4,} is (?:your|the) (?:[a-z-]+ ){0,3}?code(?![a-z])")
    private val NOT_AUTH = setOf(
        "zip", "postal", "post", "area", "country", "dial", "error", "status", "exit", "return", "response", "http",
        "promo", "promotion", "coupon", "discount", "voucher", "invite", "invitation", "referral",
        "pickup", "collection", "tracking", "booking", "reservation", "order", "product", "item", "model",
        "qr", "bar", "source", "color", "colour", "dress", "course", "class", "room", "gate", "door",
    )

    /**
     * Whether it looks like it carries a login credential: "login code 482913", "482913 is your login code", "Your code is 482913" and the like — the credential's name right next to
     * a code of 4 or more digits (only a very short connector allowed between). [nfkc] is text unified for full/half width. It is only the part that can be checked literally, not a guarantee.
     */
    fun authCode(nfkc: String): Boolean {
        val t = nfkc.lowercase()
        if (AUTH_THEN_CODE.containsMatchIn(t) || PASSWORD_THEN_SECRET.containsMatchIn(t) || CODE_THEN_AUTH.containsMatchIn(t)) return true
        // Codes with spaces inside ("login code 4 8 2 9 1 3"): remove whitespace and check again. Only for the "code" names: what follows the password words is letters and digits,
        // and removing whitespace would merge the rest of the sentence into one word ("senha alterada em 12 de …"); English code needs the previous word and cannot be merged either
        val compact = SPACES.replace(t, "")
        if (AUTH_THEN_CODE.containsMatchIn(compact)) return true
        if (ENGLISH_CODE.findAll(t).any { wordBefore(t, it.range.first) !in NOT_AUTH }) return true
        return CODE_IS_YOUR.findAll(t).any { m ->
            val at = m.value.lastIndexOf("code")
            wordBefore(t, m.range.first + at) !in NOT_AUTH
        }
    }

    /** The English word right before [index] (separated by space or hyphen), empty string when none. */
    private fun wordBefore(s: String, index: Int): String {
        var end = index
        while (end > 0 && (s[end - 1] == ' ' || s[end - 1] == '-' || s[end - 1] == '\t')) end--
        var start = end
        while (start > 0 && s[start - 1] in 'a'..'z') start--
        return s.substring(start, end)
    }

    /** Where a digit run starting at [i] ends (exclusive); [i] itself when [i] is not a digit. */
    private fun digitsEnd(s: String, i: Int): Int {
        var j = i
        while (j < s.length && Character.isDigit(s.codePointAt(j))) j += Character.charCount(s.codePointAt(j))
        return j
    }

    private fun digitCount(s: String, from: Int, to: Int): Int = s.codePointCount(from, to)

    private fun hyphen(c: Char): Boolean = c == '-' || c == '‐' || c == '‑' || c == '–'

    private fun joiner(c: Char): Boolean = c == ' ' || hyphen(c)

    /**
     * Whether a date starts at [i]: "year-month-day" (four, one or two, one or two digits) or "day-month-year" (one or two, one or two, four digits), joined by hyphens,
     * with no other digit run right before or after. If so returns its end (exclusive), otherwise -1.
     * A date must stay, and must not be merged with a following time of day into a "grouped number". Only the shape is checked, not month lengths.
     */
    private fun dateEnd(s: String, i: Int): Int {
        if (i > 0 && (Character.isDigit(s[i - 1]) || hyphen(s[i - 1]))) return -1
        val a = digitsEnd(s, i)
        if (a >= s.length || !hyphen(s[a])) return -1
        val b = digitsEnd(s, a + 1)
        if (b >= s.length || !hyphen(s[b])) return -1
        val c = digitsEnd(s, b + 1)
        val first = digitCount(s, i, a)
        val mid = digitCount(s, a + 1, b)
        val last = digitCount(s, b + 1, c)
        val shaped = mid in 1..2 && ((first == 4 && last in 1..2) || (first in 1..2 && last == 4))
        if (!shaped) return -1
        if (c + 1 < s.length && hyphen(s[c]) && Character.isDigit(s[c + 1])) return -1
        return c
    }

    /**
     * Whether a number written in groups starts at [i] (phones and card numbers are often written so: "138 1234 5678", "138-1234-5678"): several digit runs each separated by one space or hyphen,
     * with at least [GROUPED_DIGITS_MIN] digits in total, at least one run of three or more digits (a score line or a list of two-digit numbers does not count), and either three or more runs,
     * or two runs of which one is already longer than [maxDigits] ("010-12345678": the area code is masked with it). Only two runs that are each short is a range
     * ("15000-25000 INR"), left alone. If so returns its end (exclusive), otherwise -1. Stops at a date; a date is not merged in.
     */
    private fun groupedEnd(s: String, i: Int, maxDigits: Int): Int {
        var end = digitsEnd(s, i)
        var total = digitCount(s, i, end)
        var widest = total
        var groups = 1
        while (end + 1 < s.length && joiner(s[end]) && Character.isDigit(s.codePointAt(end + 1)) && dateEnd(s, end + 1) < 0) {
            val next = digitsEnd(s, end + 1)
            val n = digitCount(s, end + 1, next)
            total += n
            if (n > widest) widest = n
            groups++
            end = next
        }
        val shaped = groups >= 3 || (groups == 2 && widest > maxDigits)
        return if (shaped && total >= GROUPED_DIGITS_MIN && widest >= 3) end else -1
    }

    /** Grouped numbers must reach at least this many digits in total: mobile 11, landline with area code 10 or more, card 13 or more; a date with a time of day does not reach it. */
    private const val GROUPED_DIGITS_MIN = 10

    private fun hasGrouped(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (!Character.isDigit(cp)) { i += Character.charCount(cp); continue }
            val date = dateEnd(s, i)
            if (date > 0) { i = date; continue }
            if (groupedEnd(s, i, LearnTuning.DIGIT_RUN_MAX) > 0) return true
            i = digitsEnd(s, i)
        }
        return false
    }

    /** The longest digit run (digits of all scripts count, no regex \d: it means different things on the desktop JVM and on Android). */
    private fun longestDigitRun(s: String): Int {
        var best = 0
        var run = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            run = if (Character.isDigit(cp)) run + 1 else 0
            if (run > best) best = run
            i += Character.charCount(cp)
        }
        return best
    }
}

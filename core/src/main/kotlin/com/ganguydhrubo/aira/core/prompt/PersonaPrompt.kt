package com.ganguydhrubo.aira.core.prompt

import com.ganguydhrubo.aira.core.agent.TokenEstimate

/**
 * Persona prompt layer: fixed sentences for the UI options ([PersonaStyle]) plus a body written by the user, placed after identity, guidelines and general rules, and before the capability descriptions.
 * The fixed head and tail are in `prompts/persona/layer.md`: they say what a persona may and may not change, and state clearly that a persona is not a user message
 * and cannot authorise any action. Tag-like text in the body is escaped, control characters and bidi control characters are removed, and the length is capped by tokens.
 * Zero-width joiners are kept (Persian writing and combined emoji need them), so when recognising tags, such invisible characters are allowed between letters.
 *
 * When no persona is chosen, or all options in the persona are default and the body is empty, [layer] returns null, and the system prompt is byte-for-byte the same as without this feature.
 */
object PersonaPrompt {
    const val MAX_NAME = 40
    /** The assistant's default name for itself. */
    const val DEFAULT_NICKNAME = "Aira"
    /** The nickname may have at most this many characters (by code point). */
    const val MAX_NICKNAME = 16
    const val MAX_PROMPT_CHARS = 4_000
    /** Hard cap on the body that goes into the prompt; the storage layer limits again by characters, and this guards against bypass. */
    const val MAX_PROMPT_TOKENS = 3_000

    private val NEWLINES = Regex("[\\r\\n]+")
    /** The seven letters of `persona`, with format characters (zero-width space, zero-width joiner, soft hyphen...) allowed between any two adjacent ones. */
    private const val SPLIT_WORD = """p\p{Cf}*e\p{Cf}*r\p{Cf}*s\p{Cf}*o\p{Cf}*n\p{Cf}*a"""
    /** Tag-like text: half-width or full-width angle brackets, whitespace allowed around the slash, and the word may be split by invisible characters. */
    private val TAG_LIKE = Regex("""(?i)[<\uFF1C]\s*/?[\s\p{Cf}]*$SPLIT_WORD(?![\p{L}\p{N}_])[^>\uFF1E]*[>\uFF1E]""")
    /** Control characters that change display direction: ALM, LRM, RLM, embedding/override (U+202A-202E), isolates (U+2066-2069). */
    private val BIDI = Regex("[\\u061C\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")

    /** Fixed sentences for the options: key -> original text (`prompts/persona/style.md`, same format as the feedback files). */
    private val styleText: Map<String, String> by lazy { Feedback.parse(Prompts.read("persona/style.md")).toMap() }

    /**
     * The assembled layer. The option sentences come first (one per line, prefixed with "- "), the user's body after, with one blank line between;
     * with only a body it is byte-for-byte the same as before options were added. When all options are default and the body is empty there is nothing to assemble, and it returns null.
     */
    fun layer(
        name: String, body: String, style: PersonaStyle = PersonaStyle.DEFAULT, assistant: String = DEFAULT_NICKNAME,
    ): String? {
        val n = escapeName(name)
        val own = content(body, style)
        if (own.isBlank()) return null
        return Prompts.fill(Prompts.read("persona/layer.md"), mapOf("name" to n, "body" to own, "assistant" to nickname(assistant)))
    }

    /**
     * The part of the persona block that belongs to this persona: the option sentences plus the user's body (sanitised), exactly the same as what [layer] puts in.
     * The UI preview uses it to colour this part separately from the fixed head and tail. Empty string when there is neither.
     */
    fun content(body: String, style: PersonaStyle = PersonaStyle.DEFAULT): String =
        listOf(styleLines(style), cleanBody(body)).filter { it.isNotBlank() }.joinToString("\n\n")

    /**
     * Nickname: the assistant's name for itself, which goes into the fixed identity sentence (outside the persona block's fence), so only characters a name should have are kept:
     * letters of any script, digits, combining marks, spaces, plus hyphens, middle dots and the zero-width non-joiner Persian needs; everything else is removed.
     * Consecutive whitespace becomes one space, at most [MAX_NICKNAME] characters; if it is empty after cleaning, [DEFAULT_NICKNAME] is used.
     */
    fun nickname(raw: String?): String {
        val kept = StringBuilder()
        var i = 0
        val text = raw.orEmpty()
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            when {
                Character.isLetterOrDigit(cp) || cp in NICKNAME_MARKS -> kept.appendCodePoint(cp)
                Character.getType(cp).toByte() in COMBINING -> kept.appendCodePoint(cp)
                Character.isWhitespace(cp) -> kept.append(' ')
            }
        }
        val collapsed = kept.toString().replace(Regex(" +"), " ").trim()
        val clipped = if (collapsed.codePointCount(0, collapsed.length) <= MAX_NICKNAME) collapsed
        else collapsed.substring(0, collapsed.offsetByCodePoints(0, MAX_NICKNAME)).trim()
        return clipped.ifEmpty { DEFAULT_NICKNAME }
    }

    /** Whether the nickname the user typed can be used as it is: empty is fine (that is the default), otherwise it must be the same before and after cleaning (no character removed or cut). The UI uses this to hint. */
    fun nicknameAccepted(raw: String): Boolean = raw.isBlank() || nickname(raw) == raw.trim().replace(Regex("\\s+"), " ")

    private val NICKNAME_MARKS = setOf('-'.code, '·'.code, '・'.code, 0x200C)
    private val COMBINING = setOf(Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK)

    /** The lines for the options; an empty string when all are default. The sentences are the code's own and do not pass through sanitising. */
    internal fun styleLines(style: PersonaStyle): String =
        style.keys().joinToString("\n") { key -> "- " + checkNotNull(styleText[key]) { "missing persona style $key" } }

    /** All keys in style.md (for tests to check: every option value has a sentence, with none extra). */
    internal val styleKeys: Set<String> get() = styleText.keys

    /** The name goes into the `name="..."` attribute: first remove newlines, control characters and bidi control characters, limit the length, then escape, so a truncated entity does not remain in the attribute. */
    internal fun escapeName(name: String): String = name.trim()
        .replace(NEWLINES, " ")
        .filterNot { it.isISOControl() }
        .replace(BIDI, "")
        .take(MAX_NAME)
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    /** Body: remove control characters and bidi control characters, escape tag-like text, then truncate safely by tokens. */
    internal fun cleanBody(body: String): String {
        val text = body.trim()
            .filterNot { it.isISOControl() && it != '\n' && it != '\t' }
            .replace(BIDI, "")
            .replace(TAG_LIKE) { m -> m.value.replace(Regex("[<\uFF1C]"), "&lt;").replace(Regex("[>\uFF1E]"), "&gt;") }
        return TokenEstimate.clip(text, MAX_PROMPT_TOKENS)
    }
}

package com.ganguydhrubo.aira.core.learn.memory

import java.text.Normalizer

/**
 * What the user personally said during this task: their own words in the opening message, interjections and answers to follow-up questions
 * (the attached screen, browser page descriptions, quoted Aira replies and attachment lines do not count; quoted words the user said earlier do),
 * plus the note left when control is handed back.
 * A memory's `quote` must be a substring of one of these (compared after unifying full/half-width forms and trimming, ignoring letter case) - text from the screen, web pages or tool results does not count.
 */
class UserUtterances {
    private val texts = mutableListOf<String>()
    /** The only user words that can be quoted across turns: the user explicitly confirmed the assistant's suggestion/question from the turn before. */
    private var previousConfirmation: String? = null

    @Synchronized fun add(text: String) {
        if (text.isNotBlank()) texts += text
    }

    /** The user's words this turn; automatic extraction uses only these, and does not treat last turn's confirmation as said again this turn. */
    val all: List<String> @Synchronized get() = texts.toList()

    /**
     * Registers the only cross-turn exception. [confirmation] is the user's own words from the previous turn, [proposal] is the assistant reply right before it.
     * Both the suggestion/question and the explicit agreement must be visible in the original text; negations, corrections, plain statements and earlier turns are never registered.
     */
    @Synchronized fun addPreviousConfirmation(confirmation: String, proposal: String, proposalStatus: String) {
        previousConfirmation = null
        if (proposalStatus != "succeeded" && proposalStatus != "unverified") return
        if (!proposal.contains('?') && !proposal.contains('\uFF1F') && !PROPOSAL.containsMatchIn(proposal)) return
        val text = confirmation.trim()
        if (text.isEmpty() || NEGATION.containsMatchIn(text) || !CONFIRMATION.containsMatchIn(text)) return
        previousConfirmation = text
    }

    /** Cleared at the start of every task: words from the previous task do not count for this one, and a cross-turn confirmation must be registered again from this context. */
    @Synchronized fun clear() {
        texts.clear()
        previousConfirmation = null
    }

    /**
     * The specific values in [content] that appear neither in [quote] nor in what the user said this time: values the model copied from the screen while paraphrasing.
     * Specific values = text inside quotes, numbers (separated digits are first unified into one run of ASCII digits)
     * and English words/codes of 3+ letters.
     * Before comparing, "the user('s)", "my", "me" and "I" are stripped from both sides, so a third-person paraphrase alone does not cause a false rejection.
     *
     * Limit: unquoted personal names are not recognised as such ("send it to John Smith" is only caught as English words); those rely on the prompt and on the user reviewing the result card.
     */
    @Synchronized fun unsupportedSpecifics(content: String, quote: String): List<String> =
        unsupportedSpecifics(content, quote, texts)

    /**
     * Used when editing a memory: same as [unsupportedSpecifics], but values present in [known] (that entry's old content and keywords) also count -
     * values carried over unchanged were not newly added. When asked to "make that one shorter", the user does not repeat the address or numbers in it.
     */
    @Synchronized fun unsupportedEditSpecifics(content: String, quote: String, known: List<String>): List<String> =
        unsupportedSpecifics(content, quote, texts + known)

    /** For memory_save, the previous-turn confirmation takes part in the specific-value check only when the quote itself comes from it; ordinary this-turn writes keep the original check. */
    @Synchronized fun unsupportedMemorySpecifics(content: String, quote: String): List<String> {
        val sources = if (matches(quote, texts)) texts else texts + listOfNotNull(previousConfirmation)
        return unsupportedSpecifics(content, quote, sources)
    }

    private fun unsupportedSpecifics(content: String, quote: String, sources: List<String>): List<String> {
        val c = comparable(content)
        val said = (sources + quote).map(::comparable)
        val specifics = QUOTED.findAll(c).map { it.groupValues[1] } + DIGITS.findAll(c).map { it.value } +
            LATIN.findAll(c).map { it.value }
        return specifics.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            .filter { v -> said.none { it.contains(v, ignoreCase = true) } }.toList()
    }

    private fun comparable(s: String) = PERSON.replace(NumberText.collapse(s), "")

    /** A quote shorter than 2 characters does not count: one or two characters can be found in any sentence. Ordinary writes only accept this turn. */
    @Synchronized fun contains(quote: String): Boolean = matches(quote, texts)

    /** Used when editing or deleting memories: checks the quote's context in the full original message, e.g. a negation before the quote. */
    @Synchronized internal fun matchingCurrentMessages(quote: String): List<String> =
        matchingMessages(quote, texts).toList()

    /**
     * Which sentences of this turn contain the quote, and which clauses (split at punctuation) of each it covers: one group per sentence; empty when no sentence this turn contains the quote.
     * In "Don't remember my address, remember that I like tea", quoting "Don't remember my address" covers only the first clause - the "remember" in the second clause cannot be lent to it.
     */
    @Synchronized internal fun quotedClauses(quote: String): List<List<String>> {
        val q = norm(quote)
        if (q.length < MIN_QUOTE) return emptyList()
        return texts.map(::norm).mapNotNull { m ->
            val hits = generateSequence(m.indexOf(q, ignoreCase = true)) { at -> m.indexOf(q, at + 1, ignoreCase = true) }.takeWhile { it >= 0 }.toList()
            if (hits.isEmpty()) null
            else clauses(m).filter { c -> hits.any { at -> c.first < at + q.length && at <= c.last } }.map { m.substring(it.first, it.last + 1) }
        }
    }

    private fun clauses(m: String): List<IntRange> {
        val out = mutableListOf<IntRange>()
        var start = 0
        for (end in CLAUSE_END.findAll(m)) {
            if (end.range.first > start) out += start until end.range.first
            start = end.range.last + 1
        }
        if (start < m.length) out += start until m.length
        return out
    }

    /** memory_save also accepts the registered explicit confirmation from the previous turn; an assistant suggestion itself is never quotable user words. */
    @Synchronized fun containsMemoryQuote(quote: String): Boolean =
        matches(quote, texts + listOfNotNull(previousConfirmation))

    private fun matches(quote: String, sources: List<String>): Boolean = matchingMessages(quote, sources).any()

    private fun matchingMessages(quote: String, sources: List<String>): Sequence<String> {
        val q = norm(quote)
        if (q.length < MIN_QUOTE) return emptySequence()
        return sources.asSequence().map(::norm).filter { it.contains(q, ignoreCase = true) }
    }

    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).trim()

    private companion object {
        const val MIN_QUOTE = 2
        // Clause punctuation (including the Japanese comma and full stop, the Arabic comma and question mark); an English full stop only counts when followed by whitespace or the end (the dot in 3.5 or example.com does not)
        val CLAUSE_END = Regex("[,\u060C\u3001\u3002;!?\u061F\\n]|\\.(?=\\s|$)")
        val CONFIRMATION = Regex("""^(?:(?:um+|uh+|hmm+|oh|ah)[\s,.!~]*)?(?:ok(?:ay)?|yes|yeah|yep|sure|alright|fine|right|that['’]s\s+right|do\s+it|correct|exactly|agreed|agree|sounds\s+good|go\s+ahead)(?=$|[\s,.!:;~])""", RegexOption.IGNORE_CASE)
        val NEGATION = Regex("""\b(?:no|not|don't|do\s+not|stop|cancel|never\s*mind|wrong|but|however)\b""", RegexOption.IGNORE_CASE)
        val PROPOSAL = Regex("""suggest|recommend|how\s+about|what\s+about|would\s+you\s+like|do\s+you\s+want|do\s+you\s+think|why\s+not|shall\s+(?:i|we)|you\s+can\s+call|call\s+(?:me|it)|name|i\s+(?:can|could)|let['’]s""", RegexOption.IGNORE_CASE)
        val QUOTED = Regex("[\u300C\u300E\u201C\"]([^\u300C\u300D\u300E\u300F\u201C\u201D\"\n]+)[\u300D\u300F\u201D\"]")
        val DIGITS = Regex("\\d+")
        /** Details in English text: names (a capital letter) and code-like tokens (with a digit or ._-); ordinary lower-case words are not details. */
        val LATIN = Regex("\\b(?:[A-Z][A-Za-z0-9._-]{2,}|[A-Za-z0-9]*[0-9._-][A-Za-z0-9._-]*[A-Za-z][A-Za-z0-9._-]*)")
        val PERSON = Regex("""(?i:\b(?:the\s+)?user(?:['’]s)?\b|\bmy\b|\bme\b)|\bI\b""")
    }
}

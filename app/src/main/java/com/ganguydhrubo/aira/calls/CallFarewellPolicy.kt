package com.ganguydhrubo.aira.calls

/** Accepts only an unambiguous closing from a caller's final utterance. No transcript is retained. */
internal object CallFarewellPolicy {
    private const val THANKS = "thanks?(?: you)?(?: so much| very much| a lot)?|thank you(?: so much| very much)?|many thanks|much appreciated|cheers"
    private const val COURTESY = "ok(?:ay)?|alright|all right|sure|fine|right|great|got it|yes|yeah|yep|well|um+|uh+|$THANKS"
    private const val CLOSING_CONTEXT = "(?:ok(?:ay)? )?that(?:'s| is) (?:all|it)(?: for now)?|(?:i )?(?:have|got) nothing else|" +
        "(?:i )?(?:won't|will not) (?:take|keep) (?:up )?(?:any )?more (?:of )?your time|" +
        "(?:we(?:'ll| will)? )?(?:talk|speak|chat|catch up)(?: to you)? (?:later|another time|soon)|" +
        "(?:let's|let us) (?:leave it|stop|end)(?: it)? (?:there|here|for now)"
    private const val GOODBYE = "(?:good ?bye|bye(?: bye)?|see (?:you|ya)(?: later| soon| then)?|take care)(?: now)?"
    private const val SELF_HANGUP = "(?:i(?:'ll| will)?|we(?:'ll| will)?) (?:go ahead and |just |am going to )?hang up(?: now| the phone| first)?"
    private const val REQUEST_HANGUP = "(?:(?:please|kindly) )?(?:(?:you can|go ahead and|feel free to) )?hang up(?: now| the phone| please)?|" +
        "(?:you can|please|go ahead and|feel free to) end the call(?: now| please)?|" +
        "(?:we can|you can) hang up now"

    private val splitClause = Regex("[,.!;]+")
    private val spaces = Regex("\\s+")
    private val closing = Regex("(?:(?:$COURTESY) ?){0,4}(?:(?:$GOODBYE)(?: (?:$GOODBYE))?|$SELF_HANGUP|$REQUEST_HANGUP)(?: (?:$THANKS))?")
    private val beforeClosing = Regex("(?:$COURTESY)|(?:$CLOSING_CONTEXT)")
    private val afterClosing = Regex(THANKS)
    private val quoteOrQuestion = "?\"“”"
    private val reportedSpeech = Regex(
        "for example|for instance|e\\.g\\.|such as|suppose|assuming|quote|quoting|verbatim|(?:the )?(?:phrase|sentence|words)|" +
            "(?:can|could|should|may|might|would|will|just|simply|try to|to) (?:just |simply |first |directly )?(?:say|reply|respond|answer|read)|" +
            "(?:he|she|they|the other party|the caller) (?:said|says|replied|answered)|(?:repeat|relay|paraphrase|repeating|paraphrasing)",
    )

    private val settledEnding = Regex(
        "(?:(?:so|well|ok(?:ay)?|alright|then|right) ?)*" +
            "(?:(?:let's|let us|we'll|we will) (?:leave it|stop|end|wrap up|finish)(?: it)?(?: there| here| for now| at that)?|" +
            "that(?:'s| is) (?:all|it)(?: for now)?|" +
            "i(?:'ll| will) (?:let you go|stop here)|" +
            "i (?:won't|will not) (?:take|keep) (?:up )?(?:any )?more (?:of )?your time|" +
            "(?:have|enjoy) (?:a|your) (?:good|nice|great|lovely) (?:day|one|evening|night|weekend))",
    )

    private fun normalize(text: String) = text.trim().lowercase().replace(spaces, " ")

    /** A natural closing sentence, never a lone acknowledgement, a question or quoted words. */
    fun isAssistantClosing(text: String): Boolean {
        if (isExplicitCallerFarewell(text)) return true
        if (text.length !in 1..180 || text.any { it in quoteOrQuestion }) return false
        val normalized = normalize(text)
        if (reportedSpeech.containsMatchIn(normalized)) return false
        val ending = normalized.split(splitClause).map(String::trim).lastOrNull(String::isNotEmpty) ?: return false
        return settledEnding.matches(ending)
    }

    fun isExplicitCallerFarewell(text: String): Boolean {
        if (text.length !in 1..100 || text.any { it in quoteOrQuestion }) return false
        val clauses = text.split(splitClause).map(::normalize).filter(String::isNotEmpty)
        if (clauses.size !in 1..8) return false

        var foundClosing = false
        for (clause in clauses) {
            when {
                closing.matches(clause) -> foundClosing = true
                !foundClosing && beforeClosing.matches(clause) -> Unit
                foundClosing && afterClosing.matches(clause) -> Unit
                else -> return false
            }
        }
        return foundClosing
    }
}

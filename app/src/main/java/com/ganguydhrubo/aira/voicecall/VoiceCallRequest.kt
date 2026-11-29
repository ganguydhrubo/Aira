package com.ganguydhrubo.aira.voicecall

import com.ganguydhrubo.aira.core.frontdesk.DeskWords

/** The echo window capacity: only this many of the assistant's most recent characters are kept, and earlier content no longer takes part in echo judgement. */
const val ECHO_WINDOW_CAPACITY_CHARS = 500

/**
 * Voice request execution safety gate: the user's original words (words) carried when the model calls a front-desk tool in a call must first pass these five rules before execution is allowed,
 * and it is better to refuse to execute than to execute by mistake.
 *
 * (1) no transcript for this turn -> Reject; (2) callId already seen (including cross-turn replay) -> Reject; (3) the normalised utterance is not a substring of this turn's transcript
 * -> Reject - one-way containment: the model may quote only a fragment of what the user said, and must not add words the user did not say;
 * (4) most of this turn's whole-sentence transcript is what the assistant just said in the echo window (playback came back as the user transcript) -> Reject. Judged by the whole sentence, not by the fragment the model quoted:
 * the user picking one option from the question just read out to answer ("six or eight?" -> "six please") does not count as echo; a sentence that is too short (under
 * [ECHO_MIN_CHARS] characters) cannot be told apart as echo or a short answer, and does not count either;
 * (5) pass -> Accept (the user's whole original sentence). What is handed to the background is always the whole sentence - the model's fragment is only used for checking, and cutting out negations or conditions cannot change what the user meant.
 * One sentence may ask for several things: accepting does not consume the transcript, every call in the same turn carries the whole sentence, and which part each does is explained by the desk's title and notes;
 * when the user speaks in the next turn ([onUserTurnStart]) or a new transcript is registered, the previous turn's transcript is void.
 *
 * It is also this call's check of the original words for the front-desk executor ([DeskWords]): at the gate the words have already been replaced by the whole sentence, and checking again at execution is of what was let through.
 *
 * @param echoWindow a ring buffer of what the assistant has said, with capacity [ECHO_WINDOW_CAPACITY_CHARS] characters.
 */
class VoiceCallRequest(
    private val echoWindow: RingBuffer<String> = RingBuffer(ECHO_WINDOW_CAPACITY_CHARS),
) : DeskWords {
    /** An offered callId is void at once: even if it was rejected at the time, replaying it later with the same callId is always Reject. */
    private val seenCallIds = mutableSetOf<String>()

    /** The user transcript of this turn, keeping only the latest; void when the user speaks in the next turn. */
    private var currentTranscript: String? = null

    /** The original words accepted recently (transcripts that passed the gate, what the user typed), checked against when the front desk executes a tool; only the most recent [ACCEPTED_KEPT] are kept. */
    private val accepted = ArrayDeque<String>()

    /** Returns the sentence as it is when it is an original user sentence accepted recently (it was already a whole sentence at the gate). */
    @Synchronized
    override fun said(fragment: String): String? = fragment.takeIf { it in accepted }

    /** Cancel accepts only the most recently accepted sentence: what the user says now, not something earlier. */
    @Synchronized
    override fun saidNow(fragment: String): String? = fragment.takeIf { it == accepted.lastOrNull() }

    /** What the user typed is first-hand speech to begin with (the gate guards against the model forging), so it is recorded directly as accepted original words. */
    @Synchronized
    fun acceptTyped(text: String) {
        remember(text)
    }

    private fun remember(text: String) {
        if (accepted.lastOrNull() == text) return
        accepted.addLast(text)
        while (accepted.size > ACCEPTED_KEPT) accepted.removeFirst()
    }

    /** The user spoke again: the previous turn's transcript can no longer authorise any call. */
    @Synchronized
    fun onUserTurnStart() {
        currentTranscript = null
    }

    /** Registers this turn's final+complete user transcript; a new turn overwrites the old transcript. */
    @Synchronized
    fun onUserTranscript(text: String) {
        currentTranscript = text
    }

    @Synchronized
    fun offer(callId: String, utterance: String): VoiceCallDecision {
        if (!seenCallIds.add(callId)) return VoiceCallDecision.Reject
        val transcript = currentTranscript ?: return VoiceCallDecision.Reject
        val normalizedUtterance = normalizeForMatch(utterance)
        val normalizedTranscript = normalizeForMatch(transcript)
        // An empty string is a substring of any string, so when it is empty after normalisation it is better to refuse to execute
        if (normalizedUtterance.isEmpty() || normalizedTranscript.isEmpty()) {
            return VoiceCallDecision.Reject
        }
        // (3) one-way containment: the utterance the model gives must fall inside this turn's transcript; being longer than the transcript means words the user did not say were stuffed in
        if (normalizedUtterance !in normalizedTranscript) {
            return VoiceCallDecision.Reject
        }
        val echo = normalizeForMatch(echoWindow.snapshot().joinToString(""))
        if (isMostlyEcho(normalizedTranscript, echo)) return VoiceCallDecision.Reject
        remember(transcript)
        return VoiceCallDecision.Accept(transcript)
    }

    private companion object {
        const val ACCEPTED_KEPT = 16
    }
}

sealed interface VoiceCallDecision {
    /** Accept, carrying the original (unnormalised) whole-sentence user transcript of this turn. */
    data class Accept(val text: String) : VoiceCallDecision

    data object Reject : VoiceCallDecision
}

/** Normalisation: removes whitespace and punctuation, unifies lower case, and keeps only letters and digits (including CJK ideographs). */
private fun normalizeForMatch(text: String): String =
    text.lowercase().filter(Char::isLetterOrDigit)

/** A sentence must have at least this many characters (after normalisation) before it can be judged as echo. */
private const val ECHO_MIN_CHARS = 4

/** When the echo covers this proportion of a sentence, the sentence is taken as playback coming back. */
private const val ECHO_COVER_RATIO = 0.8

/** In the normalised whole sentence [turn], the longest common continuous stretch with the echo [echo] covers most of the sentence (and the stretch is not too short). */
private fun isMostlyEcho(turn: String, echo: String): Boolean {
    if (turn.length < ECHO_MIN_CHARS || echo.isEmpty()) return false
    val covered = longestCommonRun(turn, echo)
    return covered >= ECHO_MIN_CHARS && covered >= turn.length * ECHO_COVER_RATIO
}

/** The length of the longest common substring of two strings (a dynamic programme rolled by row). */
private fun longestCommonRun(a: String, b: String): Int {
    var best = 0
    var previous = IntArray(b.length + 1)
    for (i in 1..a.length) {
        val row = IntArray(b.length + 1)
        for (j in 1..b.length) {
            if (a[i - 1] == b[j - 1]) {
                row[j] = previous[j - 1] + 1
                if (row[j] > best) best = row[j]
            }
        }
        previous = row
    }
    return best
}

/**
 * A ring buffer with capacity counted in characters: entries are appended one by one, and when the total characters exceed [capacityChars] the whole oldest entry is dropped;
 * a single entry over capacity keeps only the most recent tail.
 */
class RingBuffer<T : CharSequence>(private val capacityChars: Int) {
    init {
        require(capacityChars > 0) { "capacityChars must be positive" }
    }

    private val entries = ArrayDeque<T>()
    private var totalChars = 0

    @Synchronized
    fun append(item: T) {
        if (item.isEmpty()) return
        if (item.length >= capacityChars) {
            @Suppress("UNCHECKED_CAST")
            val tail = item.subSequence(item.length - capacityChars, item.length) as T
            entries.clear()
            entries.addLast(tail)
            totalChars = tail.length
            return
        }
        entries.addLast(item)
        totalChars += item.length
        while (totalChars > capacityChars) {
            totalChars -= entries.removeFirst().length
        }
    }

    @Synchronized
    fun snapshot(): List<T> = entries.toList()
}

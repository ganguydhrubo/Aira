package com.ganguydhrubo.aira.voicecall

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Execution safety gate: each of the 5 rules has a pass and a fail case, plus cross-turn replay, several offers in one turn, whole-sentence echo checks and the echo window ring boundary. */
class VoiceCallRequestTest {

    // Rule 1: no transcript for this turn -> Reject
    @Test
    fun offerWithoutTranscriptRejects() {
        val gate = VoiceCallRequest(RingBuffer(10))
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "open the camera"))
    }

    // Rule 5, pass: match -> Accept (the user's whole original sentence, not the normalised form)
    @Test
    fun matchingUtteranceAcceptsWithOriginalTranscript() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("Open Messages, please")
        assertEquals(
            VoiceCallDecision.Accept("Open Messages, please"),
            gate.offer("c1", "open messages please"),
        )
    }

    // Rule 3, pass: punctuation, whitespace and case are normalised away, so a substring match is enough
    @Test
    fun punctuationWhitespaceAndCaseAreNormalized() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("Hello, world!")
        assertEquals(VoiceCallDecision.Accept("Hello, world!"), gate.offer("c1", "hello world"))
    }

    // Rule 3, pass: one-way containment, no equal length needed - an utterance that is a piece of the transcript passes, and what runs is the user's full words
    @Test
    fun partialOverlapAccepts() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("please open the camera for me")
        assertEquals(VoiceCallDecision.Accept("please open the camera for me"), gate.offer("c1", "open the camera"))
    }

    // Rule 5: the model quoting only a fragment cannot change what the user meant - negations are not cut out, the background always gets the whole sentence
    @Test
    fun aFragmentCannotDropANegation() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("never transfer money to him")
        assertEquals(VoiceCallDecision.Accept("never transfer money to him"), gate.offer("c1", "transfer money to him"))
        assertEquals("never transfer money to him", gate.said("never transfer money to him"))
        assertNull(gate.said("transfer money to him"))
    }

    // Rule 3, fail: the utterance is longer than this turn's transcript - the model added words the user never said -> Reject, transcript not consumed
    @Test
    fun utteranceLongerThanTranscriptRejectsAndKeepsTranscript() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("open the camera")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "open the camera and send a message"))
        assertEquals(VoiceCallDecision.Accept("open the camera"), gate.offer("c2", "open the camera"))
    }

    // Rule 3, fail: no match -> Reject, transcript not consumed, a later matching offer can still use it
    @Test
    fun mismatchedUtteranceRejectsAndKeepsTranscript() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("open the camera")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "open the calendar"))
        assertEquals(VoiceCallDecision.Accept("open the camera"), gate.offer("c2", "open the camera"))
    }

    // Rule 2: an offered callId is void - even if rejected before and the transcript matches now, a replay is still Reject
    @Test
    fun seenCallIdRejectsEvenWithMatchingTranscript() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("open the camera")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "open the calendar"))
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "open the camera"))
        // A rejected replay does not consume the transcript; a new callId still passes
        assertEquals(VoiceCallDecision.Accept("open the camera"), gate.offer("c2", "open the camera"))
    }

    // Rule 2, across turns: a callId accepted in an earlier turn is still Reject on replay after a new transcript is registered
    @Test
    fun replayedCallIdAcrossTurnsRejects() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("open the camera")
        assertEquals(VoiceCallDecision.Accept("open the camera"), gate.offer("c1", "open the camera"))
        gate.onUserTranscript("open the calendar")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "open the calendar"))
        assertEquals(VoiceCallDecision.Accept("open the calendar"), gate.offer("c2", "open the calendar"))
    }

    // Rule 5: one sentence may ask for several things - the transcript is not consumed on accept, each call carries the user's own words
    @Test
    fun oneUtteranceAuthorizesSeveralCalls() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("book dinner, then call a cab")
        // Every item carries the whole sentence (the user's words); which part each does is explained by the desk's title and notes
        assertEquals(VoiceCallDecision.Accept("book dinner, then call a cab"), gate.offer("c1", "book dinner"))
        assertEquals(VoiceCallDecision.Accept("book dinner, then call a cab"), gate.offer("c2", "call a cab"))
        assertEquals("book dinner, then call a cab", gate.said("book dinner, then call a cab"))
        // Words the user never said are still rejected within the same turn
        assertEquals(VoiceCallDecision.Reject, gate.offer("c3", "also transfer money"))
    }

    // Rule 5: when the user speaks again, the previous turn's transcript is void
    @Test
    fun nextUserTurnExpiresTheTranscript() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("open the camera")
        assertEquals(VoiceCallDecision.Accept("open the camera"), gate.offer("c1", "open the camera"))
        gate.onUserTurnStart()
        assertEquals(VoiceCallDecision.Reject, gate.offer("c2", "open the camera"))
    }

    // onUserTranscript overwrites each turn and keeps only the latest: an old transcript can no longer pass the check
    @Test
    fun newerTranscriptOverwritesOlder() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("hi there")
        gate.onUserTranscript("open the camera")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "hi there"))
        assertEquals(VoiceCallDecision.Accept("open the camera"), gate.offer("c2", "open the camera"))
    }

    // Rule 4, fail: the utterance is a substring of the assistant content in the echo window -> Reject (still echo after punctuation is normalised)
    @Test
    fun utteranceInsideEchoWindowRejects() {
        val window = RingBuffer<String>(64)
        val gate = VoiceCallRequest(window)
        window.append("Sure, opening the camera for you right now")
        // The assistant's playback was picked up by the server VAD and came back as a user transcript; the model calls aira_request with it unchanged
        gate.onUserTranscript("opening the camera for you right now")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "opening the camera for you right now"))
    }

    // Rule 4, pass: the echo covers only a small part of the sentence -> not echo (the user went on to say something else)
    @Test
    fun echoCoveringOnlyPartOfTheTurnDoesNotBlock() {
        val window = RingBuffer<String>(10)
        val gate = VoiceCallRequest(window)
        window.append("hi there")
        gate.onUserTranscript("hello world")
        assertEquals(VoiceCallDecision.Accept("hello world"), gate.offer("c1", "hello world"))
    }

    // Rule 4, pass: the question just read out has options and the user picks one -> not echo
    @Test
    fun answeringWithAnOptionFromTheSpokenQuestionPasses() {
        val window = RingBuffer<String>(ECHO_WINDOW_CAPACITY_CHARS)
        val gate = VoiceCallRequest(window)
        window.append("About the sushi booking, I am asking you: six or eight?")
        gate.onUserTranscript("six please")
        assertEquals(VoiceCallDecision.Accept("six please"), gate.offer("c1", "six"))
        gate.onUserTranscript("six")
        assertEquals(VoiceCallDecision.Accept("six"), gate.offer("c2", "six"))
    }

    // Rule 4, fail: the whole sentence is almost entirely what was just spoken (playback came back as the user transcript) -> Reject, even if only a fragment is quoted
    @Test
    fun aTurnMostlyMadeOfEchoRejectsEvenForAFragment() {
        val window = RingBuffer<String>(ECHO_WINDOW_CAPACITY_CHARS)
        val gate = VoiceCallRequest(window)
        window.append("Sure, opening the camera for you right now")
        gate.onUserTranscript("opening the camera for you right now please")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "open the camera"))
    }

    // Rule 4, pass: the echo window holds unrelated content, the utterance matches the transcript and is not in the window -> Accept
    @Test
    fun unrelatedEchoWindowContentDoesNotBlock() {
        val window = RingBuffer<String>(20)
        val gate = VoiceCallRequest(window)
        window.append("Nice weather today")
        gate.onUserTranscript("open the camera")
        assertEquals(VoiceCallDecision.Accept("open the camera"), gate.offer("c1", "open the camera"))
    }

    // Echo window ring boundary: content that exactly fills the capacity still takes full part in the echo check
    @Test
    fun echoWindowKeepsFullCapacityContent() {
        val window = RingBuffer<String>(ECHO_WINDOW_CAPACITY_CHARS)
        val gate = VoiceCallRequest(window)
        window.append("a".repeat(ECHO_WINDOW_CAPACITY_CHARS))
        gate.onUserTranscript("aaaa")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "aaaa"))
    }

    // Echo window 500-character ring boundary: beyond capacity the oldest entries are dropped one by one, dropped content is no longer judged as echo, kept content still is
    @Test
    fun echoWindowEvictsOldestEntryBeyondCapacity() {
        val window = RingBuffer<String>(ECHO_WINDOW_CAPACITY_CHARS)
        val gate = VoiceCallRequest(window)
        window.append("a".repeat(ECHO_WINDOW_CAPACITY_CHARS))
        window.append("bbbb")
        assertEquals(listOf("bbbb"), window.snapshot())
        gate.onUserTranscript("aaaa")
        assertEquals(VoiceCallDecision.Accept("aaaa"), gate.offer("c1", "aaaa"))
        gate.onUserTranscript("bbbb")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c2", "bbbb"))
    }

    // Echo window ring boundary: a single entry over capacity keeps only the most recent tail
    @Test
    fun oversizedEntryKeepsOnlyTail() {
        val window = RingBuffer<String>(ECHO_WINDOW_CAPACITY_CHARS)
        val gate = VoiceCallRequest(window)
        window.append("c".repeat(100) + "d".repeat(ECHO_WINDOW_CAPACITY_CHARS))
        assertEquals(listOf("d".repeat(ECHO_WINDOW_CAPACITY_CHARS)), window.snapshot())
        gate.onUserTranscript("cc")
        assertEquals(VoiceCallDecision.Accept("cc"), gate.offer("c1", "cc"))
        gate.onUserTranscript("dddd")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c2", "dddd"))
    }

    // Hardening: an utterance that is empty after normalisation (punctuation only) is refused - an empty string is a substring of anything and must not pass
    @Test
    fun emptyNormalizedUtteranceRejects() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("...")
        assertEquals(VoiceCallDecision.Reject, gate.offer("c1", "..."))
    }

    // Cancel only accepts the most recently accepted sentence: after the user says another sentence, the earlier one can no longer stop the task
    @Test
    fun cancelOnlyTakesTheLatestAcceptedWords() {
        val gate = VoiceCallRequest(RingBuffer(10))
        gate.onUserTranscript("cancel it")
        assertEquals(VoiceCallDecision.Accept("cancel it"), gate.offer("c1", "cancel it"))
        assertEquals("cancel it", gate.saidNow("cancel it"))
        gate.onUserTurnStart()
        gate.onUserTranscript("what is the weather tomorrow")
        assertEquals(VoiceCallDecision.Accept("what is the weather tomorrow"), gate.offer("c2", "weather"))
        assertEquals("cancel it", gate.said("cancel it"))
        assertNull(gate.saidNow("cancel it"))
    }
}

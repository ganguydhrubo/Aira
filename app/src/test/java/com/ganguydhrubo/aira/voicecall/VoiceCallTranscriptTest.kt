package com.ganguydhrubo.aira.voicecall

import com.ganguydhrubo.aira.chat.ConversationCall
import com.ganguydhrubo.aira.core.agent.Turn as ChatTurn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceCallTranscriptTest {

    private class Harness(conversationId: String? = "conv-9") {
        var now = 1_000L
        val appended = mutableListOf<Pair<String, ChatTurn>>()
        val recorded = mutableListOf<Pair<String, ConversationCall>>()
        val transcript = VoiceCallTranscript(
            conversationId = { conversationId },
            appendTurn = { id, turn -> appended += id to turn },
            nowMillis = { now },
            callId = "call-1",
            recordCall = { id, call -> recorded += id to call },
        )
    }

    @Test
    fun `aggregates question, answer and time`() {
        val h = Harness()
        h.transcript.onUser("what is the weather tomorrow")
        h.now = 2_000L
        h.transcript.onAssistant("Sunny tomorrow")
        h.transcript.onAssistant("High of 25 degrees")
        assertEquals(
            listOf(VoiceCallTranscript.Turn("what is the weather tomorrow", "Sunny tomorrow\nHigh of 25 degrees", 1_000L)),
            h.transcript.turns(),
        )
    }

    @Test
    fun `a new user utterance closes the previous turn`() {
        val h = Harness()
        h.transcript.onUser("first sentence")
        h.transcript.onAssistant("answer one")
        h.now = 5_000L
        h.transcript.onUser("second sentence")
        h.transcript.onAssistant("answer two")
        assertEquals(
            listOf(
                VoiceCallTranscript.Turn("first sentence", "answer one", 1_000L),
                VoiceCallTranscript.Turn("second sentence", "answer two", 5_000L),
            ),
            h.transcript.turns(),
        )
    }

    @Test
    fun `what the assistant says before the user speaks becomes an empty-question turn`() {
        val h = Harness()
        h.transcript.onAssistant("Hello, I am listening")
        assertEquals(listOf(VoiceCallTranscript.Turn("", "Hello, I am listening", 1_000L)), h.transcript.turns())
    }

    @Test
    fun `blank text is not admitted`() {
        val h = Harness()
        h.transcript.onUser("")
        h.transcript.onAssistant("   ")
        assertTrue(h.transcript.turns().isEmpty())
    }

    @Test
    fun `ending writes back to the originating session, the same storage entry as chat`() = runTest {
        val h = Harness()
        h.transcript.onUser("take the cat for vaccination")
        h.transcript.onAssistant("Okay, noted")
        h.now = 3_000L
        h.transcript.onUser("also buy cat food")
        h.transcript.onAssistant("Added to the list")
        h.transcript.close()
        assertEquals(2, h.appended.size)
        val (id1, t1) = h.appended[0]
        assertEquals("conv-9", id1)
        assertEquals("take the cat for vaccination", t1.userText)
        assertEquals("Okay, noted", t1.outcome)
        // In a call the front desk is replying: written as a front-desk turn, so a turn that only dispatched a task without a reply is not drawn as an empty "Done"
        assertEquals(com.ganguydhrubo.aira.core.agent.DeskTurn.STATUS, t1.status)
        assertEquals(1_000L, t1.atMs)
        val (id2, t2) = h.appended[1]
        assertEquals("conv-9", id2)
        assertEquals("also buy cat food", t2.userText)
        assertEquals(3_000L, t2.atMs)
    }

    @Test
    fun `a last turn with a question and no answer is not written as an empty outcome`() = runTest {
        val h = Harness()
        h.transcript.onUser("take the cat for vaccination")
        h.transcript.onAssistant("Okay, noted")
        h.now = 3_000L
        h.transcript.onUser("also buy cat food") // the call hung up here, this sentence got no answer
        h.transcript.close()
        assertEquals(1, h.appended.size)
        val (id, turn) = h.appended[0]
        assertEquals("conv-9", id)
        assertEquals("take the cat for vaccination", turn.userText)
        assertEquals("Okay, noted", turn.outcome)
    }

    @Test
    fun `a call with only unanswered questions writes nothing`() = runTest {
        val h = Harness()
        h.transcript.onUser("Hello hello, can you hear me")
        h.transcript.close()
        assertTrue(h.appended.isEmpty())
    }

    @Test
    fun `an empty-question turn is not written back`() = runTest {
        val h = Harness()
        h.transcript.onAssistant("Hello, I am listening")
        h.transcript.close()
        assertTrue(h.appended.isEmpty())
    }

    @Test
    fun `ending twice does not write twice`() = runTest {
        val h = Harness()
        h.transcript.onUser("first sentence")
        h.transcript.onAssistant("answer")
        h.transcript.close()
        h.transcript.close()
        assertEquals(1, h.appended.size)
    }

    @Test
    fun `nothing is written when there is no originating session`() = runTest {
        val h = Harness(conversationId = null)
        h.transcript.onUser("first sentence")
        h.transcript.onAssistant("answer")
        h.transcript.close()
        assertTrue(h.appended.isEmpty())
    }

    @Test
    fun `the batch is still written when the caller coroutine is cancelled`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val appended = mutableListOf<String>()
        val transcript = VoiceCallTranscript(
            conversationId = { "conv-9" },
            appendTurn = { _, turn ->
                appended += turn.userText
                if (appended.size == 1) scope.cancel() // the whole call coroutine scope is torn down halfway through writing
                delay(1)
            },
            nowMillis = { 7L },
        )
        transcript.onUser("first sentence")
        transcript.onAssistant("A")
        transcript.onUser("second sentence")
        transcript.onAssistant("B")
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) { transcript.close() }
        advanceUntilIdle()
        job.join()
        assertEquals(listOf("first sentence", "second sentence"), appended)
    }

    @Test
    fun `a turn that dispatched a task is written back with the task id, even without an answer`() = runTest {
        val h = Harness()
        h.transcript.onTask("t0") // no current turn yet: ignored
        h.transcript.onUser("please book tomorrow night's sushi")
        h.transcript.onTask("t1")
        h.transcript.onTask("t1")
        h.transcript.onUser("check the weather again")
        h.transcript.onTask("t2") // hung up right after dispatching, this sentence got no answer
        h.transcript.close()
        assertEquals(listOf(listOf("t1"), listOf("t2")), h.appended.map { it.second.deskTasks })
        assertEquals(listOf("please book tomorrow night's sushi", "check the weather again"), h.appended.map { it.second.userText })
    }

    @Test
    fun `each turn is written as soon as it ends, without waiting for hang-up, which only adds the last turn`() = runTest {
        val appended = mutableListOf<String>()
        val transcript = VoiceCallTranscript(
            conversationId = { "conv-9" },
            appendTurn = { _, turn -> appended += turn.userText + "=" + turn.outcome },
            nowMillis = { 7L },
            writeScope = this,
        )
        transcript.onUser("first sentence")
        transcript.onAssistant("A")
        advanceUntilIdle()
        assertTrue("the turn still being answered is not written yet", appended.isEmpty())
        transcript.onUser("second sentence") // the user speaks the next sentence: the previous turn is finished, write it now
        advanceUntilIdle()
        assertEquals(listOf("first sentence=A"), appended)
        transcript.onUser("third sentence") // second sentenceno answer and no task dispatched: not written
        transcript.onAssistant("C")
        advanceUntilIdle()
        assertEquals(listOf("first sentence=A"), appended)
        transcript.close()
        assertEquals("hang-up adds the last turn, and turns already written are not written again", listOf("first sentence=A", "third sentence=C"), appended)
        transcript.close()
        assertEquals(2, appended.size)
    }

    @Test
    fun `every turn written into the session carries this call's id`() = runTest {
        val h = Harness()
        h.transcript.onUser("what time is it")
        h.transcript.onAssistant("Nine o'clock")
        h.transcript.close()
        assertEquals(listOf("call-1"), h.appended.map { it.second.callId })
    }

    @Test
    fun `connecting records an unfinished call, and hang-up adds the end, the reason and whether anyone spoke`() = runTest {
        val recorded = mutableListOf<ConversationCall>()
        var now = 5_000L
        val transcript = VoiceCallTranscript(
            conversationId = { "conv-9" },
            appendTurn = { _, _ -> },
            nowMillis = { now },
            writeScope = this,
            callId = "call-1",
            recordCall = { _, call -> recorded += call },
        )
        transcript.onConnected(4_000L)
        transcript.onConnected(4_500L) // reconnect: the connect time is unchanged and nothing is recorded again
        advanceUntilIdle()
        assertEquals(listOf(ConversationCall("call-1", 4_000L)), recorded)
        transcript.onUser("weather tomorrow")
        transcript.onAssistant("Sunny")
        now = 9_000L
        transcript.close(ConversationCall.END_IDLE)
        assertEquals(ConversationCall("call-1", 4_000L, 9_000L, ConversationCall.END_IDLE, spoke = true), recorded.last())
        assertEquals(2, recorded.size)
    }

    @Test
    fun `a call with nothing said is also recorded, marked as no speech`() = runTest {
        val h = Harness()
        h.transcript.onConnected(500L)
        h.transcript.onUser("hello") // no answer: does not count as having spoken
        h.transcript.close()
        val call = h.recorded.single().second
        assertFalse(call.spoke)
        assertEquals(500L, call.startMs)
        assertEquals(ConversationCall.END_HANGUP, call.endReason)
        assertTrue(h.appended.isEmpty())
    }

    @Test
    fun `a call that never connected is not recorded`() = runTest {
        val h = Harness()
        h.transcript.close()
        assertTrue(h.recorded.isEmpty())
    }
}

package com.ganguydhrubo.aira.calls

import com.ganguydhrubo.aira.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CallSummaryGeneratorTest {
    private class FakeModel(private val response: String) : ChatModel {
        override val capabilities = Capabilities(false, false, 4096, false)
        var received = ""
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            received = messages.flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString { it.text }
            assertTrue(system.contains("A request must not be written as a commitment that was reached"))
            assertTrue(tools.isEmpty())
            return ModelReply(listOf(Part.Text(response)), StopReason.EndTurn, null)
        }
    }

    @Test fun parsesStructuredSummaryAndLimitsUntrustedOutput() = runBlocking {
        val model = FakeModel("""The summary is as follows:{"purpose":"confirm the repair time","highlights":["visit on Friday"],"conclusion":"not booked yet","uncertainties":["the exact time is to be confirmed"],"actions":[{"text":"reply to confirm the time","status":"PENDING"}]}""")
        val result = CallSummaryGenerator.generate(model, listOf(CallTranscriptLine("caller", "Please contact me on Friday, the exact time to be confirmed.")))
        assertEquals("confirm the repair time", result?.purpose)
        assertEquals(CallFollowUp.Status.PENDING, result?.actions?.single()?.status)
        assertTrue(model.received.contains("Please contact me on Friday"))
    }

    @Test fun generatesSummaryAndDraftInOneRequestAndBoundsDraft() = runBlocking {
        var calls = 0
        val model = object : ChatModel {
            override val capabilities = Capabilities(false, false, 4096, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                calls++
                assertTrue(tools.isEmpty())
                assertTrue(system.contains("the other party's commitments must not be written as the owner's commitments"))
                return ModelReply(listOf(Part.Text("""{"purpose":"confirm the quote request","followUpDraft":"  ${"x".repeat(800)}  "}""")), StopReason.EndTurn, null)
            }
        }
        val result = CallSummaryGenerator.generate(model, listOf(CallTranscriptLine("caller", "Please send a quote, time to be confirmed")))!!
        assertEquals(1, calls)
        assertEquals("confirm the quote request", result.purpose)
        assertEquals(CallHistory.MAX_DRAFT_LENGTH, result.followUpDraft!!.length)
    }

    @Test fun absentBlankOrMalformedDraftKeepsSummaryWithoutInventingMessage() = runBlocking {
        for (field in listOf("", ",\"followUpDraft\":null", ",\"followUpDraft\":\"  \"", ",\"followUpDraft\":{}")) {
            val result = CallSummaryGenerator.generate(FakeModel("""{"purpose":"small talk"$field}"""), listOf(CallTranscriptLine("caller", "Hello")))!!
            assertEquals("small talk", result.purpose)
            assertNull(result.followUpDraft)
        }
    }

    @Test fun outgoingSummaryNamesTheOtherPartyAsRecipient() = runBlocking {
        val model = FakeModel("{}")
        CallSummaryGenerator.generate(model, listOf(CallTranscriptLine("caller", "Hello")), CallDirection.OUTGOING)
        assertTrue(model.received.startsWith("the answering party:"))
    }

    @Test fun malformedReplyFailsWithoutInventingFields() = runBlocking {
        assertNull(CallSummaryGenerator.generate(FakeModel("This call was nice."), listOf(CallTranscriptLine("caller", "Hello"))))
    }

    @Test fun deviceKeySubmissionIsNotAttributedToEitherParty() = runBlocking {
        val model = FakeModel("{}")
        CallSummaryGenerator.generate(model, listOf(
            CallTranscriptLine("system", "Submitted 3 keys, waiting for the other party to respond"),
            CallTranscriptLine("caller", "Please choose a service"),
        ))
        assertEquals("the caller: Please choose a service", model.received)
        val onlyStatus = FakeModel("{}")
        assertNull(CallSummaryGenerator.generate(onlyStatus, listOf(CallTranscriptLine("system", "Keys submitted"))))
        assertTrue(onlyStatus.received.isEmpty())
    }

    @Test fun emptyTranscriptDoesNotCallModel() = runBlocking {
        val model = FakeModel("{}")
        assertNull(CallSummaryGenerator.generate(model, emptyList()))
        assertTrue(model.received.isEmpty())
    }

    @Test fun currentConsentIsRequiredBeforeSubmittingTranscript() = runBlocking {
        val model = FakeModel("""{"purpose":"repair"}""")
        val transcript = listOf(CallTranscriptLine("caller", "Please arrange a repair"))
        var enabled = false
        assertNull(CallSummaryGenerator.generate(model, transcript, canSend = { enabled }))
        assertTrue(model.received.isEmpty())

        enabled = true
        assertEquals("repair", CallSummaryGenerator.generate(model, transcript, canSend = { enabled })?.purpose)
        assertTrue(model.received.contains("Please arrange a repair"))
    }
}

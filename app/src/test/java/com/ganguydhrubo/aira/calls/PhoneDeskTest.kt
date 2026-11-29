package com.ganguydhrubo.aira.calls

import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.frontdesk.DeskToolSet
import com.ganguydhrubo.aira.core.frontdesk.DeskTools
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneDeskTest {
    /** Records what was asked and how many times it was withdrawn; [reply] simulates the owner replying with a sentence (in the notification or in the conversation). */
    private class FakeAsk(var reach: OwnerReach = OwnerReach.Notified) : OwnerAsk {
        val questions = mutableListOf<String>()
        var cancels = 0
        private var onReply: ((String) -> Unit)? = null

        override fun ask(question: String, onReply: (String) -> Unit): OwnerReach {
            if (reach == OwnerReach.Unreachable) return reach
            questions += question
            this.onReply = onReply
            return reach
        }

        override fun cancel() {
            cancels++
        }

        /** Whether or not it was withdrawn, a late reply is still sent in: ignoring it is PhoneDesk's job. */
        fun reply(text: String) = onReply!!.invoke(text)
    }

    /** The hint handed to the model; [ended] is kept for the test to decide whether it was fully said. */
    private class FakeCues(var accept: Boolean = true) {
        val sent = mutableListOf<String>()
        val ended = mutableListOf<(Boolean) -> Unit>()
        val context = mutableListOf<String>()
        fun cue(text: String, end: (Boolean) -> Unit): Boolean {
            if (!accept) return false
            sent += text
            ended += end
            return true
        }
        fun context(text: String): Boolean {
            if (!accept) return false
            context += text
            return true
        }
    }

    private fun args(question: String) = buildJsonObject { put("question", question) }
    private fun JsonObject.status() = getValue("status").jsonPrimitive.content
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    @Test fun phoneHasOnlyAskOwner() = runBlocking {
        assertEquals(setOf(DeskTools.ASK_OWNER), DeskTools.specs(DeskToolSet.Phone).map { it.getValue("name").jsonPrimitive.content }.toSet())
        val ask = FakeAsk()
        val desk = PhoneDesk({ null }, ask)
        for (name in listOf(DeskTools.DISPATCH, DeskTools.ADD, DeskTools.ANSWER, DeskTools.CANCEL, "web_search", "check_tasks", "send_dtmf")) {
            assertEquals(name, "unsupported", desk.execute(name, buildJsonObject { put("words", "book me a table"); put("title", "x") }).status())
        }
        assertTrue(ask.questions.isEmpty())
    }

    @Test fun askOwnerReturnsImmediatelyAndRelaysReplyAsACueNotVerbatim() = runBlocking {
        val ask = FakeAsk()
        val cues = FakeCues()
        val desk = PhoneDesk({ null }, ask, cues::cue)
        val result = withTimeout(1_000) { desk.execute(DeskTools.ASK_OWNER, args("The other party asks if it can be moved to Sunday")) }
        assertEquals("asked", result.status())
        assertTrue(result.text("next").startsWith("Tell the caller you are checking"))
        assertEquals(listOf("The other party asks if it can be moved to Sunday"), ask.questions)
        assertTrue(cues.sent.isEmpty())
        ask.reply("Sunday is fine, after two in the afternoon")
        // What is handed to the model is a hint: it carries the owner's original words, states that it is not what the other party said and must not be read out, and is retold by the model
        val cue = cues.sent.single()
        assertTrue(cue.contains("Sunday is fine, after two in the afternoon"))
        assertTrue(cue.startsWith(PhoneDesk.CUE_MARK))
    }

    @Test fun secondAskWhilePendingIsBusy() = runBlocking {
        val ask = FakeAsk()
        val desk = PhoneDesk({ null }, ask, FakeCues()::cue)
        assertEquals("asked", desk.execute(DeskTools.ASK_OWNER, args("first question")).status())
        assertEquals("busy", desk.execute(DeskTools.ASK_OWNER, args("second question")).status())
        assertEquals(listOf("first question"), ask.questions)
        ask.reply("ok")
        // After it was replied to, another can be asked
        assertEquals("asked", desk.execute(DeskTools.ASK_OWNER, args("third question")).status())
    }

    @Test fun dtmfStillHandledByBridge() {
        assertEquals(CallToolRoute.Dtmf, callToolRoute(VolcRealtimeProtocol.DTMF_FUNCTION))
        assertEquals(CallToolRoute.Desk, callToolRoute(DeskTools.ASK_OWNER))
        // The user's front-desk tool names and invented names all enter PhoneDesk, which answers unsupported, and they never go to the user's front-desk executor
        assertEquals(CallToolRoute.Desk, callToolRoute(DeskTools.DISPATCH))
        assertEquals(CallToolRoute.Desk, callToolRoute("dial_number"))
    }

    @Test fun callEndCancelsOwnerAsk() = runBlocking {
        val ask = FakeAsk()
        val cues = FakeCues()
        val unrelayed = mutableListOf<String>()
        val desk = PhoneDesk({ null }, ask, cues::cue) { unrelayed += it }
        desk.execute(DeskTools.ASK_OWNER, args("add one more person?"))
        desk.close()
        assertEquals(1, ask.cancels)
        ask.reply("yes")
        assertTrue(cues.sent.isEmpty())
        assertTrue(unrelayed.isEmpty())
        assertEquals("unavailable", desk.execute(DeskTools.ASK_OWNER, args("still there")).status())
        assertEquals(listOf("add one more person?"), ask.questions)
    }

    @Test fun askWithoutAReachableOwnerSaysSoAndFreesTheSlot() = runBlocking {
        val ask = FakeAsk(OwnerReach.Unreachable)
        val desk = PhoneDesk({ null }, ask)
        assertEquals("unavailable", desk.execute(DeskTools.ASK_OWNER, args("can we pay a deposit")).status())
        ask.reach = OwnerReach.Notified
        assertEquals("asked", desk.execute(DeskTools.ASK_OWNER, args("can we pay a deposit")).status())
        assertEquals("invalid_arguments", PhoneDesk({ null }, FakeAsk()).execute(DeskTools.ASK_OWNER, args("  ")).status())
    }

    @Test fun aQuestionThatOnlyReachedTheConversationTellsTheCallerToExpectAFollowUp() = runBlocking {
        // When the notification cannot be sent (the ask channel is turned off) the question still goes into the conversation: it is still asked, but the model tells the other party it will be answered later
        val desk = PhoneDesk({ null }, FakeAsk(OwnerReach.InConversation))
        val result = desk.execute(DeskTools.ASK_OWNER, args("what time arriving"))
        assertEquals("asked", result.status())
        assertTrue(result.text("next").contains("get back to them"))
    }

    @Test fun cutReplyIsResentOnceThenHeldForTheNextAskAndLoggedIfNeverRelayed() = runBlocking {
        val ask = FakeAsk()
        val cues = FakeCues()
        val unrelayed = mutableListOf<String>()
        val desk = PhoneDesk({ null }, ask, cues::cue) { unrelayed += it }
        desk.execute(DeskTools.ASK_OWNER, args("what time arriving"))
        ask.reply("six")
        cues.ended.single().invoke(false)
        assertEquals(2, cues.sent.size)
        cues.ended[1].invoke(false)
        assertEquals(2, cues.sent.size)
        // Not spoken both times: kept, and the model gets it as the result the next time it asks, to be retold by it
        val held = desk.execute(DeskTools.ASK_OWNER, args("has the owner replied"))
        assertEquals("owner_replied", held.status())
        assertEquals("six", held.text("reply"))
        assertEquals(listOf("what time arriving"), ask.questions)
        assertTrue(unrelayed.isEmpty())

        // Once spoken it is not kept
        desk.execute(DeskTools.ASK_OWNER, args("how many people"))
        ask.reply("four")
        cues.ended.last().invoke(true)
        desk.close()
        assertTrue(unrelayed.isEmpty())
    }

    @Test fun withoutACueInputTheReplyWaitsForTheNextAskOrGoesToTheTranscript() = runBlocking {
        // The protocol has no text input that lets the model carry on replying (cue returns false): no retry, left for the next ask; whatever is not taken by hang-up is recorded into the call record
        val ask = FakeAsk()
        val cues = FakeCues(accept = false)
        val unrelayed = mutableListOf<String>()
        val desk = PhoneDesk({ null }, ask, cues::cue) { unrelayed += it }
        desk.execute(DeskTools.ASK_OWNER, args("want a private room"))
        ask.reply("no")
        assertTrue(cues.sent.isEmpty())
        assertTrue(unrelayed.isEmpty())
        desk.close()
        assertEquals(listOf("no"), unrelayed)
    }

    @Test fun withoutCuesTheModelIsToldToCollectTheReplyAndReAskingCollectsIt() = runBlocking {
        // A protocol that cannot take hints: the reply does not arrive by itself, and both the ask result and the prompt make the model ask again to fetch it
        val ask = FakeAsk()
        val desk = PhoneDesk({ null }, ask, canCue = false)
        val asked = desk.execute(DeskTools.ASK_OWNER, args("can it move to Sunday"))
        assertEquals("asked", asked.status())
        assertTrue(asked.text("next").contains("will NOT arrive by itself"))
        assertTrue(asked.text("next").contains("call ask_owner again"))
        // Not replied yet: asking again does not count as busy, it is told it is still waiting, and no new question is sent either
        val waiting = desk.execute(DeskTools.ASK_OWNER, args("can it move to Sunday"))
        assertEquals("still_waiting", waiting.status())
        assertEquals(listOf("can it move to Sunday"), ask.questions)
        // Replied: asking again gets the original words, to be retold by the model
        ask.reply("Sunday is fine")
        val replied = desk.execute(DeskTools.ASK_OWNER, args("can it move to Sunday"))
        assertEquals("owner_replied", replied.status())
        assertEquals("Sunday is fine", replied.text("reply"))
        // After it is taken, asking again is a new question
        assertEquals("asked", desk.execute(DeskTools.ASK_OWNER, args("how many people")).status())
        assertEquals(listOf("can it move to Sunday", "how many people"), ask.questions)
    }

    @Test fun withoutCuesAQuietQuestionAlsoSaysToCollectTheReply() = runBlocking {
        val next = PhoneDesk({ null }, FakeAsk(OwnerReach.InConversation), canCue = false)
            .execute(DeskTools.ASK_OWNER, args("what time arriving")).text("next")
        assertTrue(next.contains("get back to them"))
        assertTrue(next.contains("call ask_owner again"))
    }

    @Test fun cueCapableCallsKeepTheNoteWordingAndBusy() = runBlocking {
        val ask = FakeAsk()
        val desk = PhoneDesk({ null }, ask, FakeCues()::cue)
        val next = desk.execute(DeskTools.ASK_OWNER, args("what time arriving")).text("next")
        assertTrue(next.contains("will reach you as a note"))
        assertFalse(next.contains("call ask_owner again"))
        assertEquals("busy", desk.execute(DeskTools.ASK_OWNER, args("what time arriving")).status())
    }

    @Test fun thePromptsRelayRuleFollowsWhetherTheProtocolCanCue() {
        val cue = PhoneDesk.systemPrompt("call rules", null, null, canCue = true)
        val noCue = PhoneDesk.systemPrompt("call rules", null, null, canCue = false)
        assertTrue(cue.contains(PhoneDesk.RELAY_BY_CUE))
        assertFalse(cue.contains(PhoneDesk.RELAY_BY_ASKING))
        assertTrue(noCue.contains(PhoneDesk.RELAY_BY_ASKING))
        assertFalse(noCue.contains(PhoneDesk.RELAY_BY_CUE))
        // Which protocols can take hints: a standard call and a real-time protocol that can add a system text item can; a duplex dialogue protocol has only text input that is read out as it is, and cannot
        assertTrue(PhoneDesk.canCue(standard = true, protocol = CallVoiceProtocol.VOLC_DUPLEX))
        assertTrue(PhoneDesk.canCue(standard = false, protocol = CallVoiceProtocol.OPENAI_REALTIME))
        assertFalse(PhoneDesk.canCue(standard = false, protocol = CallVoiceProtocol.VOLC_DUPLEX))
    }

    @Test fun ownerTaskStateIsRenderedForTheDeskContext() = runBlocking {
        val state = MutableStateFlow<TaskState>(TaskState.Running(step = 3, note = "phone_call_dial"))
        val desk = PhoneDesk({ state }, FakeAsk())
        assertEquals(PhoneDesk.OWNER_TASK_PREFIX + "In progress", desk.ownerTaskLine())
        state.value = TaskState.WaitingInput("Which day?")
        assertEquals(PhoneDesk.OWNER_TASK_PREFIX + "Waiting for the owner", desk.ownerTaskLine())
        // It is also carried in the ask result, so the model still knows when the protocol cannot push the state
        assertEquals(PhoneDesk.OWNER_TASK_PREFIX + "Waiting for the owner", desk.execute(DeskTools.ASK_OWNER, args("x")).text("owner_task"))
        state.value = TaskState.Cancelled
        assertEquals(PhoneDesk.OWNER_TASK_PREFIX + "Cancelled", desk.ownerTaskLine())
        assertNull(PhoneDesk({ null }, FakeAsk()).ownerTaskLine())
    }

    @Test fun realtimePushesOnlyOwnerTaskChangesAsSilentContext() = runBlocking {
        val state = MutableStateFlow<TaskState>(TaskState.Running(step = 1, note = "a"))
        val cues = FakeCues()
        val desk = PhoneDesk({ state }, FakeAsk(), cues::cue, context = cues::context)
        val pushing = async { desk.pushOwnerTaskChanges() }
        yield()
        // The opening state is already in the prompt; a change of step count within the same state is not pushed
        state.value = TaskState.Running(step = 2, note = "b")
        yield()
        assertTrue(cues.context.isEmpty())
        state.value = TaskState.Succeeded("Already booked")
        withTimeout(1_000) { while (cues.context.isEmpty()) yield() }
        val line = cues.context.single()
        assertTrue(line.startsWith(PhoneDesk.CUE_MARK))
        assertTrue(line.contains(PhoneDesk.OWNER_TASK_PREFIX + "Done"))
        // The state is only background, and does not make the model speak
        assertTrue(cues.sent.isEmpty())
        desk.close()
        withTimeout(1_000) { pushing.await() }
        assertFalse(pushing.isCancelled)
    }
}

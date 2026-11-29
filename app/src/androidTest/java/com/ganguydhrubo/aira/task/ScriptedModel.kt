package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.DeviceTaskState
import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.prompt.Prompts
import com.ganguydhrubo.aira.core.safety.verify.Verifier
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/** A scripted model for device tests: each complete call first reports in (which call, the history received), then waits for the test to feed the next tool call. */
class ScriptedModel : ChatModel {
    class Call(val number: Int, val messages: List<Message>)

    override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 64_000, reasoning = false)
    private val calls = Channel<Call>(Channel.UNLIMITED)
    private val replies = Channel<List<Part>>(Channel.UNLIMITED)
    private val n = AtomicInteger()
    /** The number of pre-completion check requests received. */
    val verifierRequests = AtomicInteger()
    /** The number of requests to write the account after a stop; replies with [stopSummary] (blank by default, so the account is assembled from the record directly), and uses no script and is not counted. */
    val summaryRequests = AtomicInteger()
    @Volatile var stopSummary: String = ""
    /** The fixed answer of the check; passes by default. */
    @Volatile var verdict: String = PASS
    /**
     * When a task started from the UI proposes its first tool call, the model is asked once more "is the user discussing, wanting to read, or wanting to operate"; when no light model is set, this model is asked.
     * It answers ACT by default (the test scripts are all operating tasks), using no script and not counted; to test another judgement change it to READ / DISCUSS,
     * and when set to null this question needs the test to feed it like any other call.
     */
    @Volatile var intent: String? = "ACT"

    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        if (system == Prompts.role("task_stages")) return ModelReply(listOf(Part.Text("[]")), StopReason.EndTurn, null)
        // Check before handing over the answer: fixed answer, uses no script and is not counted
        if (system == Verifier.PROMPT) {
            verifierRequests.incrementAndGet()
            return ModelReply(listOf(Part.Text(verdict)), StopReason.EndTurn, null)
        }
        if (system == SUMMARY_PROMPT) {
            summaryRequests.incrementAndGet()
            return ModelReply(listOf(Part.Text(stopSummary)), StopReason.EndTurn, null)
        }
        // Title for a new conversation: fixed answer, uses no script and is not counted
        if (system == TITLE_PROMPT) return ModelReply(listOf(Part.Text("Test conversation")), StopReason.EndTurn, null)
        intent?.let { if (system == INTENT_PROMPT) return ModelReply(listOf(Part.Text(it)), StopReason.EndTurn, null) }
        calls.send(Call(n.incrementAndGet(), messages))
        val parts = replies.receive()
        return ModelReply(parts, if (parts.any { it is Part.ToolCall }) StopReason.ToolUse else StopReason.EndTurn, null)
    }

    /** [say] is what the model says in passing at this step (shown under the step in the UI). */
    fun feed(name: String, args: String = "{}", say: String? = null) =
        replies.trySend(listOfNotNull(say?.let { Part.Text(it) }, Part.ToolCall("c${n.get()}", name, args)))

    /** A reply with no calls: the final answer handed to the user, and the task ends there (if the check does not match it is sent back once). */
    fun answer(text: String) = replies.trySend(listOf(Part.Text(text)))

    companion object {
        private val INTENT_PROMPT by lazy { Prompts.role("intent_gate") }
        private val SUMMARY_PROMPT by lazy { Prompts.role("stop_summary") }
        private val TITLE_PROMPT by lazy { Prompts.role("conversation_title") }
        const val PASS = """{"checks": [{"criterion": "The screen shows the wanted result", "status": "met", "quote": null}], "verdict": "pass", "reason": "script"}"""
        const val CANNOT_VERIFY = """{"checks": [{"criterion": "The screen shows the wanted result", "status": "unknown", "quote": null}], "verdict": "cannot_verify", "reason": "script: cannot see the result"}"""
    }

    fun awaitCall(): Call = runBlocking {
        withTimeoutOrNull(30_000) { calls.receive() } ?: error("model not called; task state ${DeviceTaskState.state.value}")
    }
}

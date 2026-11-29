package com.ganguydhrubo.aira.voicecall

import com.ganguydhrubo.aira.calls.CallRealtimeSession
import com.ganguydhrubo.aira.calls.VolcRealtimeProtocol
import com.ganguydhrubo.aira.core.frontdesk.DeskReport
import com.ganguydhrubo.aira.core.frontdesk.DeskSurface
import com.ganguydhrubo.aira.core.frontdesk.DeskToolExecutor
import com.ganguydhrubo.aira.core.frontdesk.DeskTools
import com.ganguydhrubo.aira.core.frontdesk.FrontDesk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The layer between the in-app voice call and the front desk:
 * - front-desk tools the model calls in the call are handed to [executor], a dispatch returns a result at once, the task runs in the background, and the call does not wait;
 * - the front desk's report is turned by [copy] into one sentence and handed to the call session of the moment [session] to be said after the current sentence; when the session is no longer there it returns false,
 *   and when interrupted by an interjection it throws a cancellation, and in both cases the front desk hands it to the sink instead (write back to the session, send a notification). What was said goes to [onSpoken] (for the echo window).
 *
 * A user interjection only interrupts what is being said in the call, and does not touch background tasks.
 */
class VoiceDeskBridge(
    private val desk: FrontDesk,
    private val executor: DeskToolExecutor,
    private val session: () -> CallRealtimeSession?,
    private val copy: (DeskReport) -> String,
    private val onSpoken: (String) -> Unit = {},
) : DeskSurface {
    /** Attached to the front desk; after the returned handle is closed, reports all go to the sink. */
    fun attach(): AutoCloseable = desk.attach(this)

    /**
     * Attaches to the front desk following the call state, regardless of whether the call page is hidden: if not ended it keeps it; on failure it lets go (reports go to the chat page or the fallback), and after the user retries and reconnects it attaches again;
     * once it lands in Ended it lets go and returns, and the chat page takes the front desk back on that. It also lets go when cancelled.
     */
    suspend fun attachWhileLive(state: StateFlow<VoiceCallState>) {
        var handle: AutoCloseable? = null
        try {
            state.takeWhile { it !is VoiceCallState.Ended }.collect {
                if (it is VoiceCallState.Failed) {
                    handle?.close()
                    handle = null
                } else if (handle == null) {
                    handle = attach()
                }
            }
        } finally {
            handle?.close()
        }
    }

    /** Executes one tool call and returns the result to the call session; returns the result itself. */
    suspend fun onFunctionCall(callId: String, name: String, args: JsonObject): JsonObject {
        val result = execute(name, args)
        session()?.sendToolResult(callId, result)
        return result
    }

    /**
     * Executes one front-desk tool call. When the user's original words (words) exceed the limit of one sentence it is refused outright and never truncated (once cut it is no longer the original words);
     * other fields (note, title, task_id) are truncated by the tool parameter limits.
     */
    suspend fun execute(name: String, args: JsonObject): JsonObject {
        val words = (args["words"] as? JsonPrimitive)?.content
        if (words != null && words.length > VolcRealtimeProtocol.MAX_UTTERANCE_CHARS) return WORDS_TOO_LONG
        val bounded = JsonObject(
            args.mapValues { (key, value) ->
                if (key == "words" || value !is JsonPrimitive || !value.isString) value
                else JsonPrimitive(value.content.take(VolcRealtimeProtocol.MAX_FUNCTION_ARGUMENT_CHARS))
            },
        )
        return executor.execute(name, bounded)
    }

    /** When the session cannot take typed text directly, the typed text is dispatched as a task as it is (the title takes the first few characters). */
    suspend fun dispatchTyped(text: String): JsonObject = execute(
        DeskTools.DISPATCH,
        buildJsonObject { put("words", text) },
    )

    /**
     * Handed to the call to say, and it returns only after this sentence is finished (the front desk sends one by one by it). When interrupted by an interjection midway, or the call dropped before its turn,
     * it throws [CancellationException] per the front desk's convention: this one is then written back to the session by the front desk through the sink, and is not read out a second time.
     */
    override suspend fun deliver(report: DeskReport): Boolean {
        val live = session() ?: return false
        val text = copy(report).ifBlank { return true }
        val end = CompletableDeferred<Boolean>()
        if (!live.sendNotice(text) { end.complete(it) }) return false
        onSpoken(text)
        if (!end.await()) throw CancellationException("notice cut off")
        return true
    }

    private companion object {
        val WORDS_TOO_LONG = buildJsonObject { put("status", "rejected"); put("reason", "words_too_long") }
    }
}

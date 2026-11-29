package com.ganguydhrubo.aira.voicecall

import com.ganguydhrubo.aira.chat.ConversationCall
import com.ganguydhrubo.aira.core.agent.DeskTurn
import com.ganguydhrubo.aira.core.agent.Turn as ChatTurn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The text aggregation of one voice call: each complete user utterance opens a turn ([onUser]), and everything the assistant says
 * between two user utterances merges into the answer of the current turn ([onAssistant]); it is written back to the originating session through the same storage entry as chat.
 * When [writeScope] is given it is saved as you speak: when the user starts the next sentence the previous turn is finished and is written into the session on the spot, so if the app is killed mid-call only the turn being spoken is lost;
 * at session end ([close]) what is not yet written is written. When it is not given everything is written at once at the end.
 *
 * Assembly: the user / assistant transcript callbacks of the session orchestration (final only) are fed in; [conversationId] is the session that started this call
 * (null when started directly from the capsule with no originating session, and nothing is written back); [appendTurn] connects to the conversation storage's turn-by-turn writing.
 *
 * Call record: on connect ([onConnected]) one [ConversationCall] is recorded for the session, and at the end ([close]) the hang-up time, the reason and whether anything was said are added;
 * every turn written into the session carries [callId], and the chat page draws the start and end lines of the call by it. A call that did not connect is not recorded.
 */
class VoiceCallTranscript(
    private val conversationId: () -> String?,
    private val appendTurn: suspend (conversationId: String, turn: ChatTurn) -> Unit,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    /** The scope used for saving as you speak (it must outlive the call, and the assembler gives an app-level one); null means writing only at [close]. */
    private val writeScope: CoroutineScope? = null,
    /** The id of this call, recorded in the call record and on every turn. */
    val callId: String = java.util.UUID.randomUUID().toString(),
    /** Writes one call record (one with the same id replaces the old). */
    private val recordCall: suspend (conversationId: String, call: ConversationCall) -> Unit = { _, _ -> },
) {
    /** One question and answer turn: what the user asked, what the assistant answered (several segments joined by lines), the time of asking (milliseconds), and the id of the task the front desk dispatched in this turn. */
    data class Turn(val question: String, val answer: String, val at: Long, val tasks: List<String> = emptyList())

    private val lock = Any()
    private val done = mutableListOf<Turn>()
    private var open: Turn? = null
    private var closed = false

    /** The finished turns handed to the writing coroutine (the index in [done]); the writing coroutine writes them one by one in order. */
    private val queue = Channel<Pair<String, Int>>(Channel.UNLIMITED)
    private var writer: Job? = null

    /** The first so many entries in [done] have been written (or are not worth writing and were skipped); both the writing coroutine and [close] only move it forward. */
    @Volatile private var written = 0

    /** The moment of connecting; null when it did not connect. */
    private var connectedAt: Long? = null
    private var startWrite: Job? = null

    /** Connected: records the connect time (reconnecting does not change it), and records one unfinished call for the session. */
    fun onConnected(at: Long) {
        val record = synchronized(lock) {
            if (closed || connectedAt != null) return
            connectedAt = at
            ConversationCall(callId, at)
        }
        val id = conversationId() ?: return
        val scope = writeScope ?: return
        startWrite = scope.launch { withContext(NonCancellable) { recordCall(id, record) } }
    }

    /** The user said a complete sentence: closes the previous turn and opens a new one. Blank is ignored. */
    fun onUser(text: String) {
        if (text.isBlank()) return
        synchronized(lock) {
            if (closed) return
            open?.let {
                done += it
                handOver(done.lastIndex)
            }
            open = Turn(text.trim(), "", nowMillis())
        }
    }

    /** The assistant said a piece: merged into the current turn's answer; when the user has not spoken yet (such as the greeting) it becomes one empty-question turn. Blank is ignored. */
    fun onAssistant(text: String) {
        if (text.isBlank()) return
        synchronized(lock) {
            if (closed) return
            val current = open
            open = if (current == null) Turn("", text.trim(), nowMillis())
            else current.copy(answer = if (current.answer.isEmpty()) text.trim() else current.answer + "\n" + text.trim())
        }
    }

    /** The front desk dispatched a task in this turn: recorded on the current turn, so when the session is reopened after writing back it can be picked up again. Ignored when there is no current turn. */
    fun onTask(taskId: String) {
        synchronized(lock) {
            if (closed) return
            val current = open ?: return
            if (taskId !in current.tasks) open = current.copy(tasks = current.tasks + taskId)
        }
    }

    /** A finished turn is handed to the writing coroutine (called under the lock); when there is no writing scope or no originating session it is kept until [close]. */
    private fun handOver(index: Int) {
        val scope = writeScope ?: return
        val id = conversationId() ?: return
        if (writer == null) {
            writer = scope.launch {
                for ((conversation, i) in queue) {
                    val turn = synchronized(lock) { done[i] }
                    if (worthWriting(turn)) withContext(NonCancellable) { appendTurn(conversation, chatTurn(turn)) }
                    written = i + 1
                }
            }
        }
        queue.trySend(id to index)
    }

    /** All turns up to this moment, including the turn still waiting for an answer. */
    fun turns(): List<Turn> = synchronized(lock) { done + listOfNotNull(open) }

    /**
     * Session-end write-back: turns that have both a question and an answer are written one by one into the originating session, and written only once -
     * ending twice does not write again; when the wrap-up is cancelled in the call coroutine scope it is still written in full (NonCancellable),
     * and the assembler can simply call it in the finally of the call wrap-up. An empty-question turn (only the assistant spoke, such as a plain greeting) is not written;
     * a turn with a question but no answer and no dispatched task (hung up without an answer) is not written either - a chat bubble with an empty outcome is meaningless;
     * a turn that dispatched a task is written as usual, with the task id.
     */
    suspend fun close(endReason: String = ConversationCall.END_HANGUP) {
        val (writing, id) = synchronized(lock) {
            if (closed) return
            closed = true
            queue.close()
            writer to conversationId()
        }
        val endedAt = nowMillis()
        withContext(NonCancellable) {
            // First wait for the writing coroutine to finish writing what was handed to it (it does not matter if it was cancelled: what is not written is written below), then add the rest
            writing?.join()
            if (id == null) return@withContext
            turns().drop(written).filter(::worthWriting).forEach { appendTurn(id, chatTurn(it)) }
            // Record only one that connected: first wait for the connect entry to be written, then add the end
            val start = connectedAt ?: return@withContext
            startWrite?.join()
            recordCall(id, ConversationCall(callId, start, endedAt, endReason, spoke = turns().any(::worthWriting)))
        }
    }

    private fun worthWriting(turn: Turn) = turn.question.isNotBlank() && (turn.answer.isNotBlank() || turn.tasks.isNotEmpty())

    private fun chatTurn(turn: Turn) =
        ChatTurn(userText = turn.question, outcome = turn.answer, status = DeskTurn.STATUS, atMs = turn.at, deskTasks = turn.tasks, callId = callId)
}

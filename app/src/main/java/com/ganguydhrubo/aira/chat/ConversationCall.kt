package com.ganguydhrubo.aira.chat

import kotlinx.serialization.Serializable

/**
 * A voice call in a conversation: when it connected, when and why it hung up, and whether anything was said.
 * Every turn spoken during the call is saved into the conversation as usual ([com.ganguydhrubo.aira.core.agent.Turn.callId] points back to the [id] here);
 * this record is only for the UI: the chat page draws "Voice call · 9:41" and "Call ended · 3:12" before and after those turns,
 * and "Call history" at the top right of the call page lists them. A call where nothing was said is also recorded, and the chat page draws it as one line.
 *
 * [endMs] being null: still in the call, or the app was killed mid-call before the hang-up could be recorded.
 * [endReason] is a wire value such as [END_IDLE]; an unknown one is treated as an ordinary hang-up.
 */
@Serializable
data class ConversationCall(
    val id: String,
    val startMs: Long,
    val endMs: Long? = null,
    val endReason: String? = null,
    /** Whether this call has turns saved into the conversation; for one without, the chat page draws only a "No one spoke" line. */
    val spoke: Boolean = false,
) {
    val durationMs: Long? get() = endMs?.let { (it - startMs).coerceAtLeast(0) }

    companion object {
        const val END_HANGUP = "hangup"
        const val END_IDLE = "idle"
    }
}

/** Records are sorted by connect time; a newer record with the same number replaces the old (one is written on connect, and the end is filled in on hang-up). */
internal fun List<ConversationCall>.upsert(call: ConversationCall): List<ConversationCall> =
    (filterNot { it.id == call.id } + call).sortedBy { it.startMs }

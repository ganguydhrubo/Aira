package com.ganguydhrubo.aira.chat.ui

/** A locatable message position on the chat page. Turns start at 0; steerIndex is the number of the interjection within the turn. */
sealed interface ChatTarget {
    /** The user bubble; a steerIndex of null means the first user message of this turn. */
    data class Message(val turnIndex: Int, val steerIndex: Int?) : ChatTarget

    /** The answer completed or interrupted after an interjection. */
    data class Reply(val turnIndex: Int, val steerIndex: Int, val interrupted: Boolean) : ChatTarget

    /** The file card of this turn. */
    data class Files(val turnIndex: Int) : ChatTarget

    /** The result card of this turn. */
    data class Status(val turnIndex: Int) : ChatTarget

    /** The line at the start of a voice call (jumped to from the call history on the call page). */
    data class Call(val callId: String) : ChatTarget
}

/** A one-off jump request. serial makes two consecutive jumps to the same place count as a new request. */
data class ChatJump(val conversationId: String, val target: ChatTarget, val serial: Long)

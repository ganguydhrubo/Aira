package com.ganguydhrubo.aira.core.model

import com.ganguydhrubo.aira.core.agent.AgentLoop

/**
 * The history sent to the model after an interjection interrupts a streamed reply (see AgentLoop.keepInterrupted): the user's words,
 * the interrupted reply with only text (the sentence may break midway, with no thinking or calls), then the two user messages of the interjection and the runtime state.
 * The adapters of every provider must convert it as it is into a valid request.
 */
internal object InterruptedHistory {
    const val ASK = "Explain photosynthesis in detail"
    const val PARTIAL = "Photosynthesis is how green plants use light energy to turn carbon dioxide and water"
    val STEER = "${AgentLoop.STEER_MARKER}\nKeep it short"
    const val RUNTIME = "Current place: no screen or page read yet"

    val messages = listOf(
        Message(Role.User, listOf(Part.Text(ASK)), Author.User),
        Message(Role.Assistant, listOf(Part.Text(PARTIAL)), Author.Aira),
        Message(Role.User, listOf(Part.Text(STEER)), Author.User),
        Message(Role.User, listOf(Part.Text(RUNTIME)), Author.Aira),
    )
}

package com.ganguydhrubo.aira.core.model

interface ChatModel {
    val capabilities: Capabilities

    /** The model name, used only for records. */
    val name: String get() = ""

    /** On failure throws [ModelError]. */
    suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply
}

/** A model that supports text piece by piece; an implementation that does not continues to use [ChatModel.complete]. */
interface StreamingChatModel : ChatModel {
    /** What [onText] receives is the full visible text generated so far in this request; it does not include the model's private thinking or tool parameters. */
    suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply
}

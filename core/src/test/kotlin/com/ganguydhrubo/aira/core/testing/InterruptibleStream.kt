package com.ganguydhrubo.aira.core.testing

import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StreamingChatModel
import com.ganguydhrubo.aira.core.model.ToolSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation

/**
 * Wraps [inner] with a layer of streaming output, to test interjection interrupts: the first request sends out [chunks] in turn (each is the full visible text up to that point,
 * an empty string means start over and clear), then it stops until it is withdrawn; this request is not recorded in [inner]. Later requests reply per [inner]'s script, sending the whole text at once.
 */
class InterruptibleStream(private val inner: FakeChatModel, private val chunks: List<String>) : StreamingChatModel {
    override val name: String get() = inner.name
    override val capabilities: Capabilities get() = inner.capabilities
    /** The first request has finished sending [chunks] and is stopped. */
    val entered = CompletableDeferred<Unit>()
    /** The first request was withdrawn. */
    var cancelled = false
        private set
    private var first = true

    /** When asked without streaming (the UI shows no live text), the first request stops in the same way, only that no text is sent. */
    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        if (first) {
            first = false
            entered.complete(Unit)
            try { awaitCancellation() } finally { cancelled = true }
        }
        return inner.complete(system, messages, tools)
    }

    override suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply {
        if (first) {
            first = false
            chunks.forEach(onText)
            entered.complete(Unit)
            try { awaitCancellation() } finally { cancelled = true }
        }
        return inner.complete(system, messages, tools).also { reply ->
            reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.takeIf(String::isNotEmpty)?.let(onText)
        }
    }
}

package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.model.Usage
import kotlin.math.ceil

/**
 * How big the whole next request is (system prompt + tool definitions + messages, on the same basis as [ContextLimits]), with the fixed overhead counted only once:
 *
 * - With an anchor (the latest reply of the same model that has real usage): the input tokens of that request (reported by the provider, already including the prompt and tool definitions of the time)
 *   + the output in this reply that will be sent again (output minus the thinking tokens the provider reports separately; thinking does not count as context growth)
 *   + the estimate of the messages after it + the estimate of the change in fixed overhead since then (a group of tools was expanded and the like).
 * - With no anchor (the first step, the model changed, just compacted): messages + fixed overhead, all estimated.
 *
 * Estimates are always [TokenEstimate] multiplied by the same calibration ratio [scale] (see [ContextCompressor.scale]).
 */
internal object UsageMeter {
    /** The real usage of a reply, and the estimate of the fixed overhead when that request was sent (not multiplied by the ratio). */
    data class Anchor(val usage: Usage, val overhead: Int)

    fun of(messages: List<Message>, overhead: Int, scale: Double, anchorOf: (Message) -> Anchor? = { null }): Int {
        val at = messages.indexOfLast { it.role == Role.Assistant && anchorOf(it) != null }
        if (at < 0) return estimate(TokenEstimate.of(messages) + overhead, scale)
        val a = anchorOf(messages[at])!!
        val later = TokenEstimate.of(messages.subList(at + 1, messages.size)) + (overhead - a.overhead)
        return a.usage.inputTokens + resent(a.usage) + estimate(later, scale)
    }

    /** The part of a reply that will be sent out again as input next time: output minus the separately reported thinking tokens. */
    fun resent(u: Usage): Int = (u.outputTokens - u.reasoningTokens).coerceAtLeast(0)

    fun estimate(tokens: Int, scale: Double): Int = ceil(tokens * scale).toInt()
}

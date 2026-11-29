package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.record.RunSink

/**
 * The run record is written in causal order: the observations read in one call and recorded into the evidence ledger ([observed]) are first kept, and written after this call's tool result;
 * a read with no tool result (the screen read at handing back, a look after a batch is done) is written before the next other event. Nothing else is inserted between a model reply and its tool result.
 */
internal class RecordOrder(private val sink: RunSink) : RunSink {
    private val pending = mutableListOf<RunEvent.Observed>()

    fun observed(e: RunEvent.Observed) {
        synchronized(pending) { pending += e }
    }

    override fun event(e: RunEvent) {
        if (e !is RunEvent.ModelReply && e !is RunEvent.ToolResult) flush()
        sink.event(e)
        if (e is RunEvent.ToolResult) flush()
    }

    override fun media(mediaId: Int, png: ByteArray) = sink.media(mediaId, png)

    private fun flush() {
        val out = synchronized(pending) { pending.toList().also { pending.clear() } }
        out.forEach(sink::event)
    }
}

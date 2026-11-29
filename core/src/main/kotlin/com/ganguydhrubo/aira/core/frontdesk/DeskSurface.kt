package com.ganguydhrubo.aira.core.frontdesk

/** One report the front desk is to say: [event] is the change in a background task, [title] is the short name given to this task when it was dispatched. */
data class DeskReport(val event: DeskEvent, val title: String)

/**
 * The entry point currently attached to the front desk (chat page, voice call, phone...), which says the report in its own way of speaking.
 * Returning false means the entry point is offline and did not say it; if the user interrupts partway, [kotlinx.coroutines.CancellationException] is thrown.
 */
interface DeskSurface {
    suspend fun deliver(report: DeskReport): Boolean
}

/** Fallback when no entry point is online: write it back into this conversation and send a notification, implemented by the app layer. */
interface DeskSink {
    suspend fun record(conversationId: String, report: DeskReport)
}

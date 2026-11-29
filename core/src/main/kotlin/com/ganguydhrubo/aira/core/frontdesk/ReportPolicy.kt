package com.ganguydhrubo.aira.core.frontdesk

import com.ganguydhrubo.aira.core.agent.TaskState

/**
 * Which task events the front desk speaks of on its own: start, queue, needing the user's answer or action, and finish are always said; ones the user cancelled themselves are not said;
 * progress is not said within [progressQuietMs] of the last report on the same task, to avoid constant chatter; when the user asks about progress the front desk answers from the task board, not relying on this to let it through.
 * When [shouldReport] returns true it counts as reported, and timing restarts from this moment.
 */
class ReportPolicy(private val clock: () -> Long, private val progressQuietMs: Long = 90_000) {
    private val lastReportAt = HashMap<String, Long>()

    @Synchronized
    fun shouldReport(event: DeskEvent): Boolean {
        val report = when (event) {
            // Consistent with saysEnding: ones the user cancelled themselves are not said
            is DeskEvent.Cancelled -> false
            is DeskEvent.Progress -> quietPassed(event.taskId)
            else -> true
        }
        when (event) {
            is DeskEvent.Succeeded, is DeskEvent.Failed, is DeskEvent.Cancelled -> forget(event.taskId)
            else -> if (report) lastReportAt[event.taskId] = clock()
        }
        return report
    }

    private fun quietPassed(taskId: String): Boolean {
        val last = lastReportAt[taskId] ?: return true
        return clock() - last >= progressQuietMs
    }

    /** A finished task has no more progress, so its record is cleared. */
    private fun forget(taskId: String) {
        lastReportAt -= taskId
    }

    companion object {
        /**
         * When no entry point is attached (nobody is watching this conversation) and a report can only go through the fallback, whether this one is sent as a notification: finished ones and ones with unmet preconditions are sent;
         * start, queue and progress are not sent, so the user is not disturbed (which lines are written into the conversation is decided by the fallback itself). Ones that need the user's answer, confirmation or takeover are also only written into the conversation: the task itself sends that "needs your attention" notification with a reply box and
         * confirm and takeover buttons, and the front desk sending one again would be the same thing twice; a precondition task sends no separate reminder, so the front desk sends it.
         */
        fun notifies(event: DeskEvent): Boolean = when (event) {
            is DeskEvent.Started, is DeskEvent.Queued, is DeskEvent.Progress -> false
            is DeskEvent.NeedsAnswer -> false
            is DeskEvent.NeedsAction -> event.kind == ActionKind.Prerequisite
            is DeskEvent.Succeeded, is DeskEvent.Failed, is DeskEvent.Cancelled -> true
        }

        /** When a task the front desk follows ends with [end], whether the front desk will say that outcome: ones the user cancelled themselves are not said, all others are (consistent with [shouldReport]). */
        fun saysEnding(end: TaskState.Terminal): Boolean = end != TaskState.Cancelled
    }
}

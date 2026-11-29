package com.ganguydhrubo.aira.core.trigger

/** Plan management for the local user; the host handles persistence and re-arming alarms. */
interface ScheduleAdmin {
    fun list(threadId: String): List<TriggerDefinition>
    fun setEnabled(threadId: String, id: String, enabled: Boolean): Boolean
    fun remove(threadId: String, id: String): Boolean
    fun reschedule(threadId: String, id: String, atMs: Long): Boolean
    fun runNow(threadId: String, id: String): Boolean
    /** Saves the same plan after a full edit; the host checks current ownership again and keeps the latest run ledger. */
    fun edit(threadId: String, id: String, change: (TriggerDefinition) -> TriggerDefinition): EditedSchedule? = null
}

data class EditedSchedule(val plan: TriggerDefinition, val scheduled: Scheduled)

/**
 * The situation after saving a scheduled task: [onTime] false means the system did not grant exact alarms (the task may run late or not start);
 * in that case [userNotified] says whether the prompt to enable it was actually sent to the user this time.
 */
data class Scheduled(val onTime: Boolean, val userNotified: Boolean = false)

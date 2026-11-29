package com.ganguydhrubo.aira.core.screen.uistate

/**
 * System actions done through standard Android interfaces (intents): set an alarm or timer, open the alarm list, open a pre-filled new event.
 * Taken over by the clock and calendar apps installed on the phone; when no app takes it the port reports [SystemActionResult.NOT_SUPPORTED], and the model falls back to operating the UI.
 */
sealed interface SystemAction {
    /** [days] the days of weekly repeat, in java.util.Calendar's form (1 = Sunday ... 7 = Saturday), empty = rings once. */
    data class SetAlarm(val hour: Int, val minute: Int, val label: String? = null, val days: List<Int> = emptyList(), val vibrate: Boolean? = null) : SystemAction
    data class SetTimer(val seconds: Int, val label: String? = null) : SystemAction
    data object ShowAlarms : SystemAction
    /** Start and end are millisecond timestamps; with [allDay] only the date is looked at. */
    data class AddCalendarEvent(
        val title: String, val beginMs: Long, val endMs: Long? = null, val allDay: Boolean = false,
        val location: String? = null, val description: String? = null,
    ) : SystemAction

    /** No UI is left after handing to the app (alarm, timer); the others open that app's page on Aira's screen. */
    val silent: Boolean get() = this is SetAlarm || this is SetTimer
}

/**
 * Result of a system action. On failure [result]'s reason is [NOT_SUPPORTED] (no app takes this action), app_in_use_by_user, launch_failed and so on;
 * [handledBy] the package name of the app that took it; [nextAlarmBefore] / [nextAlarmAfter] are the next alarm the system reports before and after the action (millisecond timestamp, null if none),
 * and when [alarmReadable] is false it could not be read; [showing]: after the action [handledBy]'s page is open on Aira's screen (it should have been set quietly, yet the app opened a UI).
 */
data class SystemActionResult(
    val result: ActionResult,
    val handledBy: String? = null,
    val nextAlarmBefore: Long? = null,
    val nextAlarmAfter: Long? = null,
    val alarmReadable: Boolean = false,
    val showing: Boolean = false,
    /** After a batch direct write of events succeeds, the event URIs the calendar provider returns one by one. */
    val eventUris: List<String> = emptyList(),
) {
    companion object {
        const val NOT_SUPPORTED = "not_supported"
    }
}

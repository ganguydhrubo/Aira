package com.ganguydhrubo.aira.settings

import android.app.NotificationManager
import com.ganguydhrubo.aira.task.TaskService

/** What a notification channel looks like now (looking only at the system importance). */
enum class ChannelLevel {
    /** The channel is turned off (or the master switch is off). */
    Off,
    /** Will pop up on the screen. */
    HeadsUp,
    /** Only goes quietly into the notification shade. */
    Quiet,
}

/** One row for a channel on the notifications page: [warn] true means it does not match the expectation (should pop up but does not), and it needs to be marked. */
data class ChannelRow(val channelId: String, val level: ChannelLevel, val warn: Boolean)

/** The overall state of notifications, shown on the right of the "Notifications" row in settings. */
sealed interface NotificationSummary {
    data object Normal : NotificationSummary
    /** [count] channels should pop up but do not. */
    data class Lowered(val count: Int) : NotificationSummary
    /** The app's master notification switch is off. */
    data object AllOff : NotificationSummary
}

data class NotificationOverview(
    val appAllowed: Boolean,
    val attention: ChannelRow,
    val result: ChannelRow,
    val progress: ChannelRow,
    val summary: NotificationSummary,
) {
    companion object {
        /**
         * Works out each row's status and the overall status from the master switch and the importance of the three channels. A null importance means the channel is not created yet, so the level it is created with is used.
         * "Needs your attention" and "Task results" should pop up; anything other than "will pop up" is flagged with a warning (turned off counts too); "Task progress" being quiet or off does not affect tasks, so it is not flagged.
         * When the master switch is off, all three rows are "turned off" and not flagged (the problem is the master switch).
         */
        fun of(appAllowed: Boolean, attention: Int?, result: Int?, progress: Int?): NotificationOverview {
            fun row(id: String, importance: Int?, shouldPopUp: Boolean): ChannelRow {
                val level = if (!appAllowed) ChannelLevel.Off else levelOf(importance ?: initialImportance(id))
                return ChannelRow(id, level, warn = appAllowed && shouldPopUp && level != ChannelLevel.HeadsUp)
            }
            val a = row(TaskService.CHANNEL_ATTENTION, attention, shouldPopUp = true)
            val r = row(TaskService.CHANNEL_RESULT, result, shouldPopUp = true)
            val p = row(TaskService.CHANNEL_PROGRESS, progress, shouldPopUp = false)
            val lowered = listOf(a, r, p).count { it.warn }
            val summary = when {
                !appAllowed -> NotificationSummary.AllOff
                lowered > 0 -> NotificationSummary.Lowered(lowered)
                else -> NotificationSummary.Normal
            }
            return NotificationOverview(appAllowed, a, r, p, summary)
        }

        fun levelOf(importance: Int): ChannelLevel = when {
            importance == NotificationManager.IMPORTANCE_NONE -> ChannelLevel.Off
            importance >= NotificationManager.IMPORTANCE_HIGH -> ChannelLevel.HeadsUp
            else -> ChannelLevel.Quiet
        }

        private fun initialImportance(id: String): Int =
            TaskService.CHANNEL_IMPORTANCE[id] ?: NotificationManager.IMPORTANCE_DEFAULT
    }
}

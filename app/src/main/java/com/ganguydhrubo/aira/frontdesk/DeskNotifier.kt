package com.ganguydhrubo.aira.frontdesk

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.util.Log
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.core.agent.DeskTurn
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.frontdesk.ActionKind
import com.ganguydhrubo.aira.core.frontdesk.DeskEvent
import com.ganguydhrubo.aira.core.frontdesk.DeskReport
import com.ganguydhrubo.aira.core.frontdesk.DeskSink
import com.ganguydhrubo.aira.core.frontdesk.ReportPolicy
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.i18n.trPlural
import com.ganguydhrubo.aira.task.TaskService
import com.ganguydhrubo.aira.ui.MarkdownModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/** One front desk notification to send: tapping opens [conversationId]; when [needsYou] is true it goes through the "needs your attention" channel. */
data class DeskNotice(val conversationId: String, val title: String, val text: String, val needsYou: Boolean)

/**
 * The front desk's fallback when no entry point is online: a finished report is written back into the conversation as one front desk reply line (`status = desk_report`); which ones also send a notification is decided by
 * [ReportPolicy.notifies] (finished ones and ones with unmet preconditions are sent; start, queue and progress are not; for ones needing an answer, confirmation or takeover, the task's own notification with buttons reminds the user, and none is sent again here).
 * Which lines are written: only finished ones: when done, the full result text the background gave; when not done, one line "This one: not done...". Start, queue, progress and needs-your-attention are not written
 * (the chat page's progress bar and question card look at the task's live state and do not depend on lines in the conversation). When the run the front desk follows ends, the task no longer sends its own "task done"
 * ([DeskRegistry.reportsEnding]), so a finished task has only this one.
 * It is reached only when no entry point is attached to this conversation (the user is not watching it), so it sends whether or not Aira is in the foreground.
 * It is reached only when no entry point is attached to this conversation (the user is not watching it), so it sends whether or not Aira is in the foreground.
 */
class DeskNotifier(
    private val conversations: ConversationStore,
    private val notify: (DeskNotice) -> Unit,
) : DeskSink {
    override suspend fun record(conversationId: String, report: DeskReport) {
        val event = report.event
        if (event is DeskEvent.Queued) return
        val line = line(event)
        val outcome = rowText(report)
        if (outcome != null) withContext(Dispatchers.IO) {
            conversations.append(conversationId, Turn(userText = "", outcome = outcome, status = STATUS,
                runId = DeskTurn.RUN_PREFIX + UUID.randomUUID(), deskTasks = listOf(event.taskId)))
        }
        // Which ones send a notification is decided by ReportPolicy
        if (!ReportPolicy.notifies(event)) return
        val needsYou = event is DeskEvent.NeedsAnswer || event is DeskEvent.NeedsAction
        // Notifications do not render Markdown: the markup is removed from the body; the line written back into the conversation keeps the original text, and the chat page renders it as usual
        val text = MarkdownModel.toPlainText(line).ifBlank { line }
        notify(DeskNotice(conversationId, report.title, text, needsYou))
    }

    companion object {
        /** The status of the line the front desk's fallback writes back into the conversation. */
        const val STATUS = DeskTurn.REPORT_STATUS
        private const val TAG = "AiraDesk"

        /**
         * The line a finished report writes back into the conversation: when done it is the full result text (falling back to "This one: done" when the result is empty); when not done or cancelled it is one line "This one: ...";
         * start, queue, progress and needs-your-attention write no line, giving null.
         */
        fun rowText(report: DeskReport): String? = when (val event = report.event) {
            is DeskEvent.Succeeded -> event.answer.trim().ifBlank { tr(R.string.desk_report_line, report.title, line(event)) }
            is DeskEvent.Failed, is DeskEvent.Cancelled -> tr(R.string.desk_report_line, report.title, line(event))
            else -> null
        }

        /** One sentence for this change of a task (without the task name), in the UI language. */
        fun line(event: DeskEvent): String = when (event) {
            is DeskEvent.Started -> tr(R.string.desk_report_started)
            is DeskEvent.Queued -> trPlural(R.plurals.queue_ahead, event.position)
            is DeskEvent.Progress -> event.line
            is DeskEvent.NeedsAnswer -> tr(R.string.desk_report_needs_answer, event.prompt)
            is DeskEvent.NeedsAction -> tr(when (event.kind) {
                ActionKind.Confirm -> R.string.desk_report_needs_confirm
                ActionKind.Takeover -> R.string.desk_report_needs_takeover
                ActionKind.Prerequisite -> R.string.desk_report_needs_prerequisite
            })
            is DeskEvent.Succeeded -> tr(R.string.desk_report_succeeded, event.answer)
            is DeskEvent.Failed -> tr(R.string.desk_report_failed, event.reason)
            is DeskEvent.Cancelled -> tr(R.string.desk_report_cancelled)
        }

        /** Sent through the task notification channel: ones needing your attention go through "needs your attention", the rest through the result channel; tapping opens that conversation. */
        fun post(context: Context, notice: DeskNotice) {
            try {
                TaskService.ensureChannels(context)
                val channel = if (notice.needsYou) TaskService.CHANNEL_ATTENTION else TaskService.CHANNEL_RESULT
                context.getSystemService(NotificationManager::class.java).notify(TaskService.nextResultId(),
                    Notification.Builder(context, channel)
                        .setSmallIcon(R.drawable.ic_notification)
                        .setContentTitle(notice.title)
                        .setContentText(notice.text)
                        .setStyle(Notification.BigTextStyle().bigText(notice.text))
                        .setContentIntent(TaskService.openApp(context, notice.conversationId))
                        .setAutoCancel(true)
                        .build())
            } catch (e: Exception) {
                // If the notification cannot be sent (no notification permission and so on) the report was already written back into the conversation, and opening the conversation still shows it.
                Log.w(TAG, "could not post desk notice", e)
            }
        }
    }
}

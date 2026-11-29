package com.ganguydhrubo.aira.task

import android.app.Service.STOP_FOREGROUND_REMOVE

import com.ganguydhrubo.aira.i18n.tr
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.util.Log
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.memory.MemoryRuntime
import com.ganguydhrubo.aira.chat.SharedFile
import com.ganguydhrubo.aira.core.agent.Conversation
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.agent.Turn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.update
import com.ganguydhrubo.aira.core.cap.web.KeptPageClose
import com.ganguydhrubo.aira.task.TaskService.Companion.openApp
import com.ganguydhrubo.aira.task.TaskService.Companion.ACTION_CLOSE_KEPT_PAGE
import com.ganguydhrubo.aira.task.TaskService.Companion.CHANNEL_PROGRESS
import com.ganguydhrubo.aira.task.TaskService.Companion.ID_PROGRESS
import com.ganguydhrubo.aira.task.TaskService.Companion.ID_KEPT
import com.ganguydhrubo.aira.task.TaskService.Companion.REQUEST_CLOSE_KEPT
import com.ganguydhrubo.aira.task.TaskService.Companion.TAG
import com.ganguydhrubo.aira.task.TaskService.Companion.cancel
import com.ganguydhrubo.aira.task.TaskService.Companion.answer

// Task service: run-end wrap-up, kept pages and conversation records
/**
 * After a stop, write the account and record it as this turn's answer (the outcome is still cancelled). It is written in the background in a process-level scope: it does not block wrap-up, the next thing or another tap on stop, and finishes even if the service exits.
 * Whether written or not, it is removed from "organising".
 */
internal fun TaskService.summarizeStop(run: TaskRun, runId: String, draft: String?, store: ConversationStore) {
    MemoryRuntime.of(this).scope.launch(store.meter(run.conversationId)) {
        try {
            val text = runCatching { run.stopSummary(draft) }.onFailure { Log.w(TAG, "stop summary failed", it) }.getOrNull()
            if (text != null) withContext(Dispatchers.IO) {
                runCatching { store.updateTurn(run.conversationId, runId) { it.copy(outcome = text, outcomeSystemType = null) } }
                    .onFailure { Log.w(TAG, "could not save stop summary", it) }
            }
        } finally {
            taskState._summarizing.update { it - runId }
        }
    }
}

/** The failure notification still carries only a short reason; the confirmed progress is added in the conversation, so the next "Continue" does not treat it as never done. */
internal fun TaskService.summarizeFailure(run: TaskRun, runId: String, reason: String, store: ConversationStore) {
    MemoryRuntime.of(this).scope.launch {
        val text = runCatching { run.checkpointSummary() }
            .onFailure { if (it is CancellationException) throw it; Log.w(TAG, "failure summary failed", it) }.getOrNull()
        if (text != null) withContext(Dispatchers.IO) {
            runCatching { store.updateTurn(run.conversationId, runId) { it.copy(outcome = reason + "\n" + text) } }
                .onFailure { Log.w(TAG, "could not save failure summary", it) }
        }
    }
}

/** After a task wraps up: if all have ended, leave the foreground; if other tasks remain, hand the foreground to them, and release the queued tasks. */
internal fun TaskService.onRunEnded(run: TaskRun, store: ConversationStore) {
    val wasShown = taskState.shownRun === run
    val started = center.onEnded(run)
    // At wrap-up, the screen lock held on behalf of the successor goes to the first one released; if none is released (queued ones cancelled, or the same conversation still has a task running) it is released
    run.wakeHandoff?.let { lease ->
        run.wakeHandoff = null
        started.firstOrNull()?.let { it.wakeHandoff = lease } ?: lease.release()
    }
    publishRuns()
    if (wasShown) started.firstOrNull { it.conversationId == run.conversationId }?.show()
    // When the conversation becomes free, start the next one left for it, without waiting for tasks of other conversations
    val ready = center.takeReady(run.conversationId)
    if (center.runs().isEmpty()) {
        if (ready.isNotEmpty()) {
            ready.forEach(::startFollowUp)
            return
        }
        // A page is still left running in the background: the foreground notification becomes its notification, and the service does not exit (the process is kept alive by it); when it is closed it exits through [onKeptPage]
        val kept = keeper.page.value
        if (kept != null) {
            synchronized(notifyLock) {
                startForeground(ID_KEPT, keptNotification(kept))
                getSystemService(NotificationManager::class.java).cancel(id(ID_PROGRESS, run))
            }
            foreground = null
            taskState._busy.value = false
            return
        }
        if (workflowStarts.get() > 0) {
            foreground = null
            taskState._busy.value = false
            keepForeground()
            return
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        // Take the ID first and then release: a new task arriving after release brings a newer ID, so the stopSelf here will not stop it
        val id = lastStartId
        taskState._busy.value = false
        stopSelf(id)
        return
    }
    // Switch to "preparing" first: the released task may have just taken over the foreground, and the notification must not still say queued
    started.forEach { it.dequeue() }
    if (foreground === run) center.running().firstOrNull()?.let { next ->
        foreground = next
        startInForeground(next, progressNotification(next, next.state.value))
    }
    synchronized(notifyLock) { getSystemService(NotificationManager::class.java).cancel(id(ID_PROGRESS, run)) }
    started.forEach {
        launch(it, store)
        refreshNotifications(it)
    }
    center.queued().forEachIndexed { i, q -> q.queue(i + 1) }
    center.running().forEach(::refreshNotifications)
    ready.forEach(::startFollowUp)
}

/**
 * The kept page changed: if it is still kept, send (or replace) its standing notification (when no task is running it is the foreground notification); if it was closed, withdraw the notification,
 * and if there is no task then, leave the foreground and stop the service.
 */
internal fun TaskService.onKeptPage(page: com.ganguydhrubo.aira.cap.web.KeptPage?) {
    val nm = getSystemService(NotificationManager::class.java)
    synchronized(notifyLock) {
        val idle = center.runs().isEmpty()
        if (page != null) {
            if (idle && foreground == null) startForeground(ID_KEPT, keptNotification(page)) else nm.notify(ID_KEPT, keptNotification(page))
            return
        }
        nm.cancel(ID_KEPT)
        if (!idle || taskState._busy.value || workflowStarts.get() > 0) return
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }
}

/** The standing notification of the page kept in the background: the site, how long is left before it closes automatically (countdown), with the buttons "Close page" and "Open conversation". */
internal fun TaskService.keptNotification(page: com.ganguydhrubo.aira.cap.web.KeptPage): Notification {
    val close = PendingIntent.getService(
        this, REQUEST_CLOSE_KEPT, Intent(this, TaskService::class.java).setAction(ACTION_CLOSE_KEPT_PAGE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    return Notification.Builder(this, CHANNEL_PROGRESS)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(tr(R.string.kept_notif_title))
        .setContentText(page.host)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        // The time field counts down to the moment of the automatic close (the notification text never goes stale)
        .setWhen(page.closesAt).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
        .setContentIntent(openApp(page.conversationId))
        .addAction(Notification.Action.Builder(null, tr(R.string.kept_close), close).build())
        .addAction(Notification.Action.Builder(null, tr(R.string.kept_open_chat), openApp(page.conversationId)).build())
        .build()
}

/**
 * In the context given to the model, whether the page of the turn that kept a page is still open right now: one recorded as "kept" but no longer there (Aira exited midway) counts as closed.
 */
internal fun TaskService.withKeptState(t: Turn): Turn =
    if (t.keptPage != null && t.keptPageClosed == null && keeper.page.value?.runId != t.runId) t.copy(keptPageClosed = KeptPageClose.AppExit.wire) else t

/** Record a turn when the task ends, and later messages can bring it along for reference. A disk write failure does not affect the task result. */
internal fun TaskService.recordTurn(store: ConversationStore, run: TaskRun, end: TaskState, runId: String?, files: List<SharedFile> = emptyList(),
    audios: List<com.ganguydhrubo.aira.core.chat.GeneratedAudio> = emptyList(),
    photos: List<com.ganguydhrubo.aira.core.chat.GeneratedPhoto> = emptyList(),
    videos: List<com.ganguydhrubo.aira.core.chat.GeneratedVideo> = emptyList(),
    steers: List<String> = emptyList(), groups: List<String> = emptyList(), interrupted: List<String> = emptyList(),
    finished: List<String> = emptyList()) {
    val goal = run.triggerCondition ?: run.goal
    val turn = when (end) {
        // Ones not verified (chat, an answer with no checkable value) are recorded as succeeded like verified ones; only ones verified but not confirmed are recorded as unverified
        is TaskState.Succeeded -> if (end.doubtful) Turn(goal, end.answer, "unverified", end.note, unconfirmed = end.unconfirmed, verified = false)
            else Turn(goal, end.answer, "succeeded", verified = end.verified.takeIf { end.reviewed })
        is TaskState.Failed -> Turn(goal, end.reason, "failed")
        TaskState.Cancelled -> Turn(goal, Conversation.CANCELLED_OUTCOME, "cancelled", outcomeSystemType = "task_cancelled")
        else -> return
    }.copy(runId = runId, remoteTaskId = run.mcpExternalId, steers = steers, groups = groups, interruptedReplies = interrupted, finishedReplies = finished,
        audios = audios, photos = photos, videos = videos)
        // This turn kept a page: record the site (with the reason for ones already closed), and the conversation page uses it to show below that turn
        .let { t -> keeper.recordFor(runId)?.let { (host, closed) -> t.copy(keptPage = host, keptPageClosed = closed) } ?: t }
    runCatching { store.append(run.conversationId, turn, files) }.onFailure { Log.w(TAG, "could not save conversation turn", it) }
}

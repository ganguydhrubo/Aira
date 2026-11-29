package com.ganguydhrubo.aira.task

import android.widget.Toast
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.run.Channel
import com.ganguydhrubo.aira.core.run.ChannelPeer
import com.ganguydhrubo.aira.core.run.Delivery
import com.ganguydhrubo.aira.core.run.Outbox
import com.ganguydhrubo.aira.core.run.RunOrigin
import com.ganguydhrubo.aira.core.run.RunProvenance
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.settings.AiraPause
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

// Task service: when the user has paused Aira, block new tasks and stop the tasks in hand

/**
 * The user paused Aira ([AiraPause]): start no new task and take none from the queue.
 * Each entry point already checked once before sending the request; this is the second gate at the service door, blocking those where the user paused after the check but before the service.
 */
internal fun TaskService.pausedBlocks(): Boolean = AiraPause.get(this).paused()

/**
 * Start requests blocked at the door during a pause: settle each one's source and do not leave it to run automatically after resume.
 * A schedule's occurrence is recorded as "skipped because of pause"; one from the computer is reported as failed; a workflow step is recorded as failed (it stays awaiting confirmation, and the user decides after resume);
 * queued items are removed from the persistent queue; a channel message is acknowledged first, then a best-effort reply "paused" is sent; one started from the UI gets a short notice.
 */
internal fun TaskService.finishPausedStart(
    provenance: RunProvenance,
    triggerKey: String?,
    mcpExternalId: String?,
    workflowAttemptId: String?,
    channelPeer: ChannelPeer?,
    channelMessageId: String?,
    followUp: QueuedFollowUp?,
) {
    val app = application as AiraApp
    triggerKey?.let { TriggerRuntime.skippedPaused(this, it) }
    mcpExternalId?.let {
        app.remoteTasks.ended(it, TaskState.Failed(com.ganguydhrubo.aira.core.run.PauseFlag.REMOTE_MESSAGE, FailKind.Environment), emptyList())
    }
    workflowAttemptId?.let(app::workflowPaused)
    followUp?.let { center.followUps.remove(it.id) }
    val peer = channelPeer ?: followUp?.channelPeer
    val messageId = channelMessageId ?: followUp?.channelMessageId
    if (peer != null && messageId != null) {
        val channel = runCatching { channelFor(peer) }.getOrNull()
        if (channel != null) scope.launch(start = CoroutineStart.UNDISPATCHED) {
            channel.acknowledge(messageId)
            replyPaused(outbox, channel, peer, messageId)
        }
    }
    if (provenance.origin == RunOrigin.Ui && followUp == null) {
        Toast.makeText(this, tr(R.string.pause_blocked_task), Toast.LENGTH_LONG).show()
    }
    // The foreground-start contract must be honoured; when no task is in the foreground, withdraw it at once, so the "preparing" notification does not flash and disappear
    if (foreground != null || taskState._busy.value) keepForeground()
    else {
        startInForeground(null, preparingNotification())
        stopForeground(android.app.Service.STOP_FOREGROUND_REMOVE)
    }
}

/**
 * The user just paused: stop all running and queued tasks, and also remove the next item in the persistent queue (no hidden queue is left, and nothing starts by itself after resume).
 * Queued ones are recorded directly as cancelled; running ones go through normal cancel, and at wrap-up each settles its schedule, computer, workflow and channel.
 */
internal fun TaskService.stopForPause() {
    center.followUps.clear()
    for (run in center.runs()) {
        if (center.cancelIfQueued(run)) cancelQueued(run) else run.cancel()
    }
}

/**
 * A new message from a channel during the pause (the caller has already acknowledged it): reply with best effort "Aira is paused, this was not started". Sent through the reliable delivery ledger,
 * the same message is replied to only once; if it cannot be sent, so be it, and it must not block the acknowledgement or make the channel hand it over again.
 */
internal suspend fun replyPaused(outbox: Outbox, channel: Channel, peer: ChannelPeer, messageId: String) {
    try {
        outbox.deliver(channel, peer, Delivery.Notice("paused:${peer.channelId}:$messageId", peer.threadId, tr(R.string.pause_channel_reply)))
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
    }
}

package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.i18n.tr
import android.app.ActivityManager
import android.os.Build
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.core.agent.Conversation
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.run.ChannelPeer
import com.ganguydhrubo.aira.core.run.Channel
import com.ganguydhrubo.aira.core.run.Delivery
import com.ganguydhrubo.aira.core.run.SendOutcome
import com.ganguydhrubo.aira.settings.FeatureFlags
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import com.ganguydhrubo.aira.task.TaskService.Companion.nextResultId
import com.ganguydhrubo.aira.task.TaskService.Companion.notifyDelivery
import com.ganguydhrubo.aira.task.TaskService.Companion.ID_RESULT
import com.ganguydhrubo.aira.task.TaskService.Companion.start

// Task service: concurrency slots, follow-up queueing and channel receipts
internal fun TaskService.localDeliveryChannel(scheduled: Boolean) = LocalChannel { _, delivery ->
    if (delivery is Delivery.Ask) {
        center.byConversation(delivery.threadId)?.let(::refreshNotifications)
        SendOutcome.Delivered
    } else {
        val run = center.byConversation(delivery.threadId)
        val resultId = if (delivery is Delivery.Result && run?.parallel == false) ID_RESULT else nextResultId()
        val own = delivery !is Delivery.Result ||
            ownResultNotice(delivery, run?.key, run?.state?.value ?: TaskState.Idle, (application as AiraApp).deskReportsEnding)
        notifyDelivery(this, delivery, resultId, scheduled, ownResult = own)
    }
}

/**
 * Whether a task sends its own "Task complete" notification when it finishes: when run [runKey] ends with [end] and a foreground is following it right now and will say this outcome
 * ([deskReportsEnding]), it does not send, and the foreground's one is the only voice; ones delivered late after the process was gone ([Delivery.Result.restored]),
 * and ones where it cannot be found which run it was, send their own as in all other cases.
 */
internal fun ownResultNotice(
    delivery: Delivery.Result,
    runKey: String?,
    end: TaskState,
    deskReportsEnding: (runKey: String, end: TaskState) -> Boolean,
): Boolean = delivery.restored || runKey == null || !deskReportsEnding(runKey, end)

internal fun TaskService.limit(): ParallelLimit {
    if (!parallel) return ParallelLimit(1, null)
    val lowRam = getSystemService(ActivityManager::class.java).isLowRamDevice
    return ParallelCapability.detect(Build.VERSION.SDK_INT, lowRam, FeatureFlags.get(this).parallelMax(), taskState.secondDisplayFailed)
        .also { taskState._parallelLimit.value = it }
}

/** The smallest slot not used by anyone in the registry; call it only inside the registry's lock. */
internal fun TaskService.freeSlot(): Int {
    val used = center.runs().map { it.slot }.toSet()
    return generateSequence(0) { it + 1 }.first { it !in used }
}

/** If this conversation is idle, start on the spot; if it still has a task, keep it in the persistent queue and hand it out when that task ends ([onRunEnded]). The check and the keeping are under the same lock. */
internal fun TaskService.deferMessage(threadId: String, text: String, messageId: String) {
    // When paused do not leave it for the next one: it must not run by itself after resume
    if (pausedBlocks()) return
    val item = QueuedFollowUp(messageId, threadId, text, System.currentTimeMillis(), QueuedSource.Fallback)
    if (center.deferOrStart(threadId, text, messageId, QueuedSource.Fallback)) startFollowUp(item)
    else keepForeground()
}

/** The user explicitly chose "queue": if this conversation still has a task, write it into the persistent queue; if it has just become idle, start on the spot. */
internal fun TaskService.queueFollowUp(threadId: String, text: String, messageId: String, source: QueuedSource) {
    // When paused do not enqueue: if enqueued, it would run by itself after resume. The item the caller wrote is also removed
    if (pausedBlocks()) {
        center.followUps.remove(messageId)
        finishPausedStart(com.ganguydhrubo.aira.core.run.RunProvenance(), null, null, null, null, null, followUp = null)
        return
    }
    val item = QueuedFollowUp(messageId, threadId, text, System.currentTimeMillis(), source)
    if (center.deferOrStart(threadId, text, messageId, source)) {
        // This conversation has just become idle: do not enqueue first, go straight to startNew; if another task arrives in between, tryStart puts it back into the queue atomically
        startFollowUp(item)
    } else {
        keepForeground()
    }
}

/** Take the next one of this conversation; take only one, and startNew registers or puts it back. */
internal fun TaskService.drainReady(conversationId: String?) {
    if (pausedBlocks() || teachingBlocks()) return
    center.takeReady(conversationId).forEach(::startFollowUp)
}

/** Start a queued item; first confirm it has been written to disk, and if it cannot start put it back into the queue, and do not stay in the claim state. */
internal fun TaskService.startFollowUp(item: QueuedFollowUp) {
    if (!center.persistFollowUp(item)) return
    runCatching {
        startNew(item.text, item.conversationId, provenance = item.provenance, followUp = item,
            channelPeer = item.channelPeer, channelMessageId = item.channelMessageId)
    }.onFailure { center.followUps.add(item) }
}

internal fun TaskService.channelFor(peer: ChannelPeer, scheduled: Boolean = false): Channel = when (peer.channelId) {
    LocalChannel.ID -> if (scheduled) scheduledLocalChannel else localChannel
    else -> error("unknown channel ${peer.channelId}")
}

internal fun TaskService.acknowledgeChannel(peer: ChannelPeer?, messageId: String?) {
    if (peer != null && messageId != null) channelFor(peer).acknowledge(messageId)
}

/**
 * Each newly registered task is acknowledged only once, and run stages are not forwarded. It goes at once into the reliable delivery ledger and takes its place in the send order,
 * and the network send happens in the background; a duplicate message does not create a task, so it is not acknowledged again.
 */
internal fun TaskService.acceptChannel(run: TaskRun) {
    val peer = run.channelPeer ?: return
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
        outbox.deliver(channelFor(peer), peer,
            Delivery.Notice("accepted:${run.key}", peer.threadId, tr(R.string.channel_task_accepted)))
    }
}

/** A queued task is cancelled (already removed from the line): it never started, so record it directly as cancelled; the next one behind it is taken in turn. */
internal fun TaskService.cancelQueued(run: TaskRun) {
    run.handoffUnconsumed(cancelled = true)
    run.mcpExternalId?.let { (application as com.ganguydhrubo.aira.AiraApp).remoteTasks.ended(it, TaskState.Cancelled, run.steers.value, run.runId.value, run.sharedFiles.value) }
    run.workflowAttemptId?.let { attempt ->
        (application as com.ganguydhrubo.aira.AiraApp).workflowInterrupted(attempt)
    }
    run.triggerWindowKey?.let { key ->
        TriggerRuntime.actionFailed(this, key, Conversation.CANCELLED_OUTCOME)
    }
    run.end(TaskState.Cancelled)
    recordTurn(ConversationStore.shared(this), run, TaskState.Cancelled, null, audios = run.audios.value, videos = run.videos.value)
    run.mcpExternalId = null
    publishRuns()
    center.queued().forEachIndexed { i, q -> q.queue(i + 1) }
    drainReady(run.conversationId)
}

package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.agent.AgentLoop
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.InputReceipt
import com.ganguydhrubo.aira.core.run.RunInbox
import java.util.UUID

/**
 * Sending, receiving, destination and withdrawal of messages inserted while a task is running. The steer logic of the old TaskRun moved here as a whole.
 * The transient TaskRun fields it needs to read ([loop]/[stopPressed]/[mcpExternalId]) are injected through lambdas and read the current value.
 */
internal class SteerCoordinator(
    private val service: TaskService,
    private val conversationId: String,
    private val state: TaskRunState,
    private val inbox: RunInbox,
    private val loop: () -> AgentLoop?,
    private val stopPressed: () -> Boolean,
    private val mcpExternalId: () -> String?,
) {
    /** The reply cut off by a steer waits here, and is attached to the first message of this batch of steers when it is handed to the model. */
    private val steerJoin = SteerJoin()

    /**
     * A new verbatim message in the same conversation while a task is running is handed to the next model step; during the preparation stage it is also queued in the Inbox first.
     * [messageId] is the number the UI gave this message, and the UI uses it to mark its destination (see [SteerNote]).
     */
    fun steer(text: String, messageId: String = UUID.randomUUID().toString()) {
        synchronized(service.taskState.shownLock) {
            state._steers.value = state._steers.value + SteerNote(messageId, text, SteerState.Pending)
            // As soon as the inbox accepts it, tell the user: the model's current request has been withdrawn and the next step thinks with this message (changed to joined when it is handed to the model)
            if (inbox.steer(messageId, text) == InputReceipt.Accepted) markSteers(setOf(messageId), SteerState.Received, from = SteerState.Pending)
            else {
                if (stopPressed()) markSteers(setOf(messageId), SteerState.Cancelled)
                else {
                    markSteers(setOf(messageId), SteerState.Next)
                    service.deferMessage(conversationId, text, messageId)
                }
            }
        }
    }

    /** A remote append belongs only to the current task; it is mutually exclusive with state publishing, and the inbox then atomically checks whether the task has already ended/been cancelled. */
    fun steerRemote(text: String): String? = synchronized(state.publishLock) delivery@{
        if (state.ended || stopPressed() || mcpExternalId() == null || state._state.value !is TaskState.Running) return@delivery null
        if (loop()?.state?.value?.let { it !is TaskState.Running } == true) return@delivery null
        val id = UUID.randomUUID().toString()
        synchronized(service.taskState.shownLock) {
            // Record the message first, then wake the model; the consume event may follow right away, and Joined must not be changed back to Received.
            state._steers.value = state._steers.value + SteerNote(id, text, SteerState.Received, remote = true)
            if (inbox.steerCurrent(id, text) != InputReceipt.Accepted) {
                state._steers.value = state._steers.value.filterNot { it.id == id }
                return@delivery null
            }
            id
        }
    }

    /** Withdraw a message inserted on the phone that the model has not taken yet; returns false if it was already taken, the task has finished, or it was appended from the computer (the inbox refuses), and the destination is unchanged. */
    fun withdrawSteer(messageId: String): Boolean = synchronized(service.taskState.shownLock) {
        if (!inbox.withdrawSteer(messageId)) return@synchronized false
        markSteers(setOf(messageId), SteerState.Withdrawn)
        true
    }

    /** A steer from the phone can turn into the next task; a remote steer can only be used for the current task, and any not consumed are voided, without changing the source or permissions. */
    fun handoffUnconsumed(cancelled: Boolean = stopPressed()) {
        val left = inbox.handoffUnconsumed()
        val (discard, next) = left.partition { cancelled || it.currentTaskOnly }
        markSteers(discard.map { it.messageId }.toSet(), SteerState.Cancelled)
        markSteers(next.map { it.messageId }.toSet(), SteerState.Next)
        next.forEach { service.deferMessage(conversationId, it.text, it.messageId) }
    }

    fun joinedSteers(): List<String> = joined().map { it.text }

    /** One-to-one with [joinedSteers]: the part of the reply each steer cut off, or an empty string if it cut off nothing. */
    fun joinedInterrupted(): List<String> = joined().map { it.interrupted.orEmpty() }

    /** One-to-one with [joinedSteers]: the part of the reply already finished before each steer was handed to the model, or an empty string if none. */
    fun joinedFinished(): List<String> = joined().map { it.finished.orEmpty() }

    private fun joined() = state._steers.value.filter { it.state == SteerState.Joined }

    private fun joinSteer(id: String) {
        synchronized(service.taskState.shownLock) { state._steers.value = steerJoin.joined(state._steers.value, id) }
    }

    /** Change these [ids] to [to]; when [from] is given only change those still in that state (receiving and handing to the model may arrive in either order, and it never changes backwards). */
    private fun markSteers(ids: Set<String>, to: SteerState, from: SteerState? = null) {
        if (ids.isEmpty()) return
        synchronized(service.taskState.shownLock) {
            state._steers.value = state._steers.value.map { if (it.id in ids && (from == null || it.state == from)) it.copy(state = to) else it }
        }
    }

    // For TaskRun's liveEvents delegate (steer-related events)
    fun onInterrupted(detail: String) { steerJoin.interrupted(detail) }
    fun onFinished(detail: String) { steerJoin.finished(detail) }
    fun onSteerReceived(detail: String) { joinSteer(detail) }
}

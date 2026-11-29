package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.action.ConfirmChoice
import com.ganguydhrubo.aira.core.agent.AgentLoop
import com.ganguydhrubo.aira.core.agent.GateReason
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.run.ChildAgentRunner
import com.ganguydhrubo.aira.core.run.Delivery
import com.ganguydhrubo.aira.core.run.InputReceipt
import com.ganguydhrubo.aira.core.run.RunInbox
import com.ganguydhrubo.aira.core.run.RunInput
import com.ganguydhrubo.aira.core.run.RunId
import com.ganguydhrubo.aira.task.ConfirmationNotifier
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.i18n.trPlural
import com.ganguydhrubo.aira.takeover.Takeover
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Lifecycle control and user interaction of one task (cancel, takeover, Q&A, confirmation, wrap-up). The matching functions of the old TaskRun moved here as a whole.
 * The transient TaskRun fields it needs to read/write are injected through lambdas.
 */
internal class TaskRunControl(
    private val service: TaskService,
    private val conversationId: String,
    private val scope: CoroutineScope,
    private val state: TaskRunState,
    private val inbox: RunInbox,
    private val loop: () -> AgentLoop?,
    private val gate: () -> TaskGate?,
    private val takeover: () -> Takeover?,
    private val children: () -> ChildAgentRunner?,
    private val job: () -> Job?,
    private val cancelRequested: () -> Boolean,
    private val setCancelRequested: (Boolean) -> Unit,
    private val shownRef: () -> Boolean,
    private val publish: (TaskState) -> Unit,
    private val key: String,
    private val setStopPressed: (Boolean) -> Unit,
) {
    fun cancel() {
        setStopPressed(true)
        children()?.cancelAll(RunId(key))
        val running = loop()
        val t = takeover()
        when {
            t != null -> scope.launch { t.cancel() }
            running != null -> inbox.cancel()
            else -> {
                // A cancel tapped just after being released from the queue and before the coroutine is attached: cancel as soon as it is attached
                setCancelRequested(true)
                job()?.cancel()
            }
        }
    }

    fun resume() {
        val g = gate() ?: return
        val wasOnPage = g.userOnPagePending
        g.resume()
        // The kind of pause where the user operates on the page: the loop may not have reached the gate yet (still thinking), so show it again by its state right now and no longer say paused
        if (wasOnPage) loop()?.state?.value?.takeIf { it is TaskState.Running }?.let(publish)
    }

    fun takeOver(waitKey: Int?) { takeover()?.let { t -> scope.launch { t.handOver(waitKey) } } }
    fun handBack(waitKey: Int?) { takeover()?.let { t -> scope.launch { t.handBack(waitKey) } } }
    fun finishedMyself(waitKey: Int?) { takeover()?.let { t -> scope.launch { t.finishedMyself(waitKey) } } }
    fun skip(waitKey: Int?) { takeover()?.let { t -> scope.launch { t.skip(waitKey) } } }
    fun putAside(waitKey: Int?) { takeover()?.let { t -> scope.launch { t.putAside(waitKey) } } }

    /** Answer a question; when it is no longer waiting (answered after the timeout, or already answered) call [tooLate] to tell the user this answer was not used. */
    fun answer(text: String, tooLate: () -> Unit) {
        if (loop() == null) return
        if (state._state.value is TaskState.WaitingInput) scope.launch {
            if (inbox.send(RunInput.Answer(text)) != InputReceipt.Accepted) tooLate()
        }
        else tooLate()
    }

    /** The channel has already checked the question ID; it is still answered through the same inbox, so as not to bypass the run lifecycle. */
    suspend fun answerFromChannel(text: String, askId: String): Boolean =
        inbox.send(RunInput.Answer(text, askId)) == InputReceipt.Accepted

    /** A new instruction replaces an ordinary question not yet answered; the old task wraps up as cancelled, and the queued new instruction then runs. */
    fun cancelAsk(askId: String): Boolean = loop()?.cancelInput(askId) == true

    val activeAsk: Delivery.Ask? get() = loop()?.activeAsk

    /** The buttons of notifications and cards both carry the declaration [key] they belong to; a tap on an old notification or card that has been replaced does not count. */
    fun confirm(choice: ConfirmChoice, key: Int?) {
        val running = loop()
        val waiting = state._state.value as? TaskState.WaitingConfirmation
        if (running != null && waiting != null && key == ConfirmationNotifier.requestKey(waiting)) {
            scope.launch { inbox.send(RunInput.Confirm(choice)) }
        }
    }

    /**
     * The task's terminal state: written only after [execute] wraps up, not through [publish]. Whether or not the displayed one is itself, first record this run's ID
     * under its own conversation ([TaskService.endedRunIds]), which the UI takes by conversation when it receives the ended state; when displayed it also writes [TaskService.endedRunId].
     */
    fun end(end: TaskState) = synchronized(service.taskState.shownLock) {
        service.taskState._endedRunIds.value = service.taskState._endedRunIds.value + (conversationId to state._runId.value)
        if (shownRef()) service.taskState._endedRunId.value = state._runId.value
        state.setState(end)
    }

    /** Queued because it is over the parallel limit; [dequeue] when released to start running. */
    fun queue(position: Int) { state.setState(TaskState.Held(GateReason.queued(trPlural(R.plurals.queue_ahead, position)))) }
    fun dequeue() { state.setState(TaskState.Running(0, TaskService.PREPARING)) }

    /** The note at the top of the web takeover UI: the words of the takeover reason, and for payment it also carries the item, amount and address. */
    fun takeoverMessage(state: TaskState): String? {
        val w = state as? TaskState.WaitingTakeover ?: return null
        return listOfNotNull(
            w.message.takeIf { it.isNotBlank() },
            w.item?.let { tr(R.string.payment_item, it) },
            w.amount?.let { tr(R.string.payment_amount, it) },
            w.address?.let { tr(R.string.payment_address, it) },
        ).joinToString("\n").ifEmpty { null }
    }
}

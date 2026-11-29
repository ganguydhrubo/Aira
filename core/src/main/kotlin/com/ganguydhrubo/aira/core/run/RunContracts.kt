package com.ganguydhrubo.aira.core.run

import com.ganguydhrubo.aira.core.action.ConfirmChoice
import com.ganguydhrubo.aira.core.agent.Turn

@JvmInline value class RunId(val value: String) {
    init { require(value.isNotBlank()) }
    override fun toString(): String = value
}

/** The immutable opening information of one run. Later steps will add capabilities, resource budgets and an approval snapshot. */
data class RunSpec(
    val id: RunId,
    val goal: String,
    val threadId: String,
    val priorTurns: List<Turn> = emptyList(),
    val provenance: RunProvenance = RunProvenance(),
    /** null means the default capabilities; a child Run may be given a strict subset. */
    val capabilities: Set<String>? = null,
    /** A condition-check Run may only read; web navigation is the exception, as preparation to get something to read. */
    val readOnly: Boolean = false,
    val parent: RunId? = null,
    val stepBudget: Int? = null,
    /** Reported-token budget shared by the main loop, side calls and child tasks; null means no limit. */
    val tokenBudget: Long? = null,
    /** For child tasks dispatched in parallel in the same batch, the host allocates stateful resources to each separately. */
    val parallelChild: Boolean = false,
) {
    init {
        require(goal.isNotBlank() && threadId.isNotBlank())
        require(tokenBudget == null || tokenBudget > 0)
    }
}

/** Input sent to the run from this conversation. Cancel goes through the control channel and does not wait in the interjection queue. */
sealed interface RunInput {
    /**
     * An interjection is a supplement: cancel the model request still waiting and ask again after the existing history (everything done is kept); a tool being executed finishes as usual and its result is recorded,
     * and waits that lose nothing when cancelled end early (see [waitOrSteer]).
     */
    data class Steer(val messageId: String, val text: String) : RunInput
    /** Takes the same path as [Steer] (the name of the old entry point). */
    data class Redirect(val messageId: String, val text: String) : RunInput
    data class Answer(val text: String, val askId: String? = null) : RunInput
    data class Confirm(val choice: ConfirmChoice, val askId: String? = null) : RunInput
    data class HandBack(val result: com.ganguydhrubo.aira.core.tool.HandBack, val askId: String? = null) : RunInput
    data object Cancel : RunInput
}

enum class InputReceipt { Accepted, NoPendingInteraction, NextTask, Closed }

sealed interface RunPhase {
    data object Queued : RunPhase
    data object Preparing : RunPhase
    data object Running : RunPhase
    data class WaitingUser(val askId: String? = null) : RunPhase
    data class Parked(val askId: String) : RunPhase
    data class Paused(val reason: String) : RunPhase
    data object Finishing : RunPhase
    data object Aftercare : RunPhase
    data object Ended : RunPhase
    data object Interrupted : RunPhase
}

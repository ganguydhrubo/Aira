package com.ganguydhrubo.aira.settings

import com.ganguydhrubo.aira.core.action.ApprovalSettings
import com.ganguydhrubo.aira.core.safety.gate.ConfirmationGate

/**
 * A task's own approval setting: whether it is autonomous is taken from the global setting at start, then follows "Autonomous mode" in developer options ([set]).
 * In ask mode only payments are asked about first; in autonomous mode even payments are not asked.
 */
class RunApproval(startAutonomous: Boolean) : ApprovalSettings {
    /** Autonomous at start: this task has no confirmation gate and is not given request_confirmation; turning autonomous off midway applies to the next task. */
    val startedAutonomous: Boolean = startAutonomous
    @Volatile private var auto = startAutonomous

    override fun autonomous(): Boolean = auto

    fun set(autonomous: Boolean) {
        auto = autonomous
    }

    /** The payment confirmation gate used by this task (and its subtasks): it exists only if the task started in ask mode, and each task gets a fresh one. */
    fun gate(): ConfirmationGate? = if (startedAutonomous) null else ConfirmationGate()
}

/**
 * Ask / autonomous is one global switch, stored in [ApprovalStore.autonomous], default ask. Each task takes its own copy at start ([start]);
 * when the switch changes ([setAutonomous]): it is saved for later tasks, and running tasks follow too (from ask to autonomous, payments are no longer asked from the next step).
 */
class ApprovalControl(private val store: ApprovalStore) {
    private val runs = mutableSetOf<RunApproval>()

    /**
     * Tasks with [alwaysAsk] true ignore the switch: they always start in ask mode and do not follow switch changes. Two kinds:
     * - Tasks handed over by a computer via MCP: the payment step is never done in these tasks (approval decisions always refuse requests not started on the phone), and the remote side has no way to let it through.
     * - Tasks with a notification reminder in the conversation (see [com.ganguydhrubo.aira.core.agent.NoticeTurn]): the conversation carries text written by someone else, so payments still ask the user first.
     */
    @Synchronized fun start(alwaysAsk: Boolean = false): RunApproval =
        if (alwaysAsk) RunApproval(false) else RunApproval(store.autonomous.value).also { runs += it }

    @Synchronized fun end(run: RunApproval) {
        runs -= run
    }

    @Synchronized fun setAutonomous(on: Boolean) {
        store.setAutonomous(on)
        runs.forEach { it.set(on) }
    }
}

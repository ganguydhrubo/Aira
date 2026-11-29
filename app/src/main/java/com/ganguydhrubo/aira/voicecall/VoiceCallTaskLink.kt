package com.ganguydhrubo.aira.voicecall

import com.ganguydhrubo.aira.core.agent.Turn as ChatTurn
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskPhase

/** When a task card on the call page is tapped, which run's "run process" to open; when none can be given, fall back to opening that task's session. */
object VoiceCallTaskLink {
    /**
     * [liveRun] is the run this task is running right now, and [savedTurns] are the turns saved in its session.
     * A queued task has not started running, and what the session stores is the previous run, which is not passed off as it; an active task takes only the run that is running;
     * a wrapped-up one takes the running run (just finished and not yet taken down), otherwise the most recently recorded run in the session.
     */
    fun runFor(phase: DeskTaskPhase, liveRun: String?, savedTurns: () -> List<ChatTurn>): String? = when (phase) {
        DeskTaskPhase.Queued -> null
        DeskTaskPhase.Running, DeskTaskPhase.NeedsYou -> liveRun
        DeskTaskPhase.Done, DeskTaskPhase.Failed, DeskTaskPhase.Cancelled ->
            liveRun ?: savedTurns().lastOrNull { it.runId != null }?.runId
    }
}

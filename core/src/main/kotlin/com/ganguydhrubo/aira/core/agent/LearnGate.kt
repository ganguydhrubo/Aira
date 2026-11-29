package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.screen.user.UserScreenMessage

/**
 * Whether a run can be learned from as "done": drafting personal skills and App knowledge, recording experience routes and counting successes,
 * and promoting trial skills and App knowledge to official, all ask only here.
 *
 * It looks at the outcome judged after the answer was handed over ([OutcomeJudge]), not at the final check: the answer was handed over ([TaskState.Succeeded]), the outcome is [RunOutcome.Done],
 * there is no value that still did not match after being sent back once; for ones where the check ran ([TaskState.Succeeded.reviewed]) the verification must also pass -- one that ran but did not pass still blocks, and one that did not run does not block.
 */
object LearnGate {
    fun done(end: TaskState, outcome: RunOutcome): Boolean =
        end is TaskState.Succeeded && outcome == RunOutcome.Done && end.unconfirmed.isEmpty() && !end.doubtful

    /**
     * Whether this run is recorded as an experience route: the route switch is on, it got done ([done]), and there is a run id (routes are taken from the saved events).
     * Goals that carry the user's screen are not recorded: the meaning is on the screen, and a route recorded by text will not match next time.
     */
    fun shouldSaveRoute(routesOn: Boolean, end: TaskState, outcome: RunOutcome, runId: String?, goal: String): Boolean =
        routesOn && done(end, outcome) && runId != null && !UserScreenMessage.has(goal)
}

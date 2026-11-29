package com.ganguydhrubo.aira.core.proactive

import com.ganguydhrubo.aira.core.general.NOTICES_READ
import com.ganguydhrubo.aira.core.learn.memory.TaskMemory
import com.ganguydhrubo.aira.core.learn.memory.TaskMemoryRecorder
import com.ganguydhrubo.aira.core.run.record.RunEvent

/**
 * Whether a run has read notifications, and if so what the cross-session summary keeps. Pure functions.
 *
 * "Read" means the original text of notifications reached the model: this run called notices_read, or this conversation has a notification reminder turn
 * ([com.ganguydhrubo.aira.core.agent.NoticeTurn], the original text of the reminder is in the context). Merely carrying the "from notifications" part of the summary
 * ([ObservedContext]) at the start does not count - otherwise almost every task would count outside the conservative level and the summary would be as good as off.
 */
object NoticeRuns {
    /** [noticeTurnInContext]: this conversation has a notification reminder turn. */
    fun readNotices(events: List<RunEvent>, noticeTurnInContext: Boolean): Boolean =
        noticeTurnInContext || events.any { it is RunEvent.Activity && it.label == NOTICES_READ }

    /**
     * What the cross-session summary of this run (the entry written by [TaskMemoryRecorder.record]) should be stored as: for runs that read notifications, the conclusion keeps only the outcome word,
     * not the text of the answer or reason - the answer mostly restates the notification content, and later tasks can search the summary, at which point it can no longer be seen that it came from notifications.
     * The goal (the user's own words) and the steps are kept as they are: the step of reading notifications records no target and produces no original text that was read.
     */
    fun summary(task: TaskMemory, events: List<RunEvent>, noticeTurnInContext: Boolean): TaskMemory =
        if (readNotices(events, noticeTurnInContext)) task.copy(conclusion = TaskMemoryRecorder.outcome(events)) else task
}

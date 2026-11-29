package com.ganguydhrubo.aira.task

/**
 * The relock duty left after a task unlocked the phone. At unlock the home screen's accessibility interaction count is noted as a baseline;
 * the duty stays attached until the system confirms it has locked again, and a relock that is refused or does not take effect can be retried.
 * It relocks only after all tasks have ended and the home screen interaction is back at the baseline (the user did not carry on using it); if there is new interaction during the wait, wait for a period of idle first,
 * and when the idle period ends, take the count at that time as the new baseline and decide again.
 */
internal class TaskRelock {
    private var baseline: Long? = null

    @Synchronized fun hasPending() = baseline != null

    /** A task-driven unlock is complete: [interactions] is the home screen interaction count right now. When the duty is already attached the baseline is not moved. */
    @Synchronized fun unlocked(interactions: Long) { if (baseline == null) baseline = interactions }

    /** The system confirms it is locked: the duty is settled. */
    @Synchronized fun confirmed() { baseline = null }

    /** The idle wait ends: if there was no new interaction during it ([start] == [current]) take the count right now as the new baseline; if it changed, do not. */
    @Synchronized fun acceptIdle(start: Long, current: Long): Boolean {
        if (baseline == null || start != current) return false
        baseline = current
        return true
    }

    @Synchronized fun decide(runsRemain: Boolean, locked: Boolean, interactions: Long, canLock: Boolean): Decision {
        val recorded = baseline ?: return Decision.NONE
        if (runsRemain) return Decision.WAIT
        if (locked) { baseline = null; return Decision.NONE }
        return when {
            !canLock -> Decision.WARN
            interactions != recorded -> Decision.WAIT_IDLE
            else -> Decision.LOCK
        }
    }

    enum class Decision { NONE, WAIT, WAIT_IDLE, WARN, LOCK }
}

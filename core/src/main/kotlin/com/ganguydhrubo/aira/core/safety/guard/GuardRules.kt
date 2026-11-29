package com.ganguydhrubo.aira.core.safety.guard

/**
 * Decision rules of the operation guard. Every rule looks at the same kinds of facts: what action was done and on which target (together the action signature [actionSignature]),
 * the actual effect of the action (effect), and which state the screen reached afterwards; [OperationGuards] keeps counts of these facts, and here the counts are only turned into the level to give. Pure functions.
 *
 * When the run walks into a dead end it first nudges: it says where it is stuck and gives three ways out (take a clearly different path, ask the user, hand over what it already has and say what is missing).
 * Only the last rung of each ladder stops the task; it is just the final safety net, far above the nudges; the slow-looping ones are set by the step budget of this task (see [lateStop]):
 *
 * | Signal | Nudge | Stop (safety net) |
 * |---|---|---|
 * | Same action + same target repeated (within the last [LOOP_WINDOW]) | 3, 6 | 12 |
 * | Same as above, for diagnostic screen-viewing tools (counted per tool) | 6, 9 | 15 |
 * | The action has no effect (effect is no_effect, or the screen is unchanged after acting), in a row | 3, 6, 9 | 12 |
 * | The page was read again while unchanged, with nothing new read | 5, 8 | 12 |
 * | Consecutive failures (ways out are attached from the 4th) | 2, 4 | 8 |
 * | Unrecoverable failures | 1 | 3 |
 * | Back to the same state (not repeated while looping; the looping rule speaks) | 3, 6 | 1/4 of the step budget (at least 10) |
 * | Looping between two or three states (whole rounds) | 3, 4 | 1/5 of the step budget (at least 6) |
 * | N actions in a row that reached no new state | 8, 16 | 1/2 of the step budget (at least 24) |
 *
 * When the step budget is unknown, [DEFAULT_BUDGET] is used.
 */
internal object GuardRules {
    /** Which rung of the ladder the count reached: [threshold] is the threshold of this rung. */
    data class Rung(val threshold: Int, val severity: Severity)

    /** How many of the most recent actions are looked at for repeated actions. */
    const val LOOP_WINDOW = 16

    /** The number of steps used when the step budget of the task is unknown. */
    const val DEFAULT_BUDGET = 60

    /** Ladder for repeated actions: nudge, nudge again, stop. Diagnostic screen viewing often repeats naturally, so its thresholds are higher. */
    fun repeatLadder(diagnostic: Boolean): List<Int> = if (diagnostic) listOf(6, 9, 15) else listOf(3, 6, 12)

    /** Ladder for actions with no effect. */
    val NO_EFFECT_LADDER = listOf(3, 6, 9, 12)

    /** Ladder for re-reading while the page is unchanged. */
    val REREAD_LADDER = listOf(5, 8, 12)

    /** Ladder for consecutive failures; unrecoverable failures use [UNRECOVERABLE_LADDER] separately. */
    val FAILURE_LADDER = listOf(2, 4, 8)
    val UNRECOVERABLE_LADDER = listOf(1, 3)

    /** From this consecutive failure on, the nudge attaches the ways out. */
    const val FAILURE_WAYS_OUT = 4

    /** The most states looked at in one loop. */
    const val MAX_CYCLE = 3

    /** Ladder for returning to the same state ([budget] is the step budget of the task). */
    fun sameStateLadder(budget: Int?) = listOf(3, 6, lateStop(budget, 4, 10))

    /** Ladder for looping (whole rounds). */
    fun cycleLadder(budget: Int?) = listOf(3, 4, lateStop(budget, 5, 6))

    /** Ladder for the number of consecutive actions that reached no new state. */
    fun noNewStateLadder(budget: Int?) = listOf(8, 16, lateStop(budget, 2, 24))

    /** Threshold of the safety net: 1/[divisor] of the step budget, at least [floor] (it must be far above the nudges). */
    fun lateStop(budget: Int?, divisor: Int, floor: Int): Int = maxOf(floor, (budget ?: DEFAULT_BUDGET) / divisor)

    /**
     * Which rung the count [count] reached on the ladder [ladder] (ascending, the last rung stops). Null when it has not reached the first rung, or this rung was already nudged ([warnedAt] is the threshold already nudged up to);
     * at the top rung with [canStop] it stops, otherwise it nudges.
     */
    fun climb(count: Int, ladder: List<Int>, warnedAt: Int, canStop: Boolean): Rung? {
        val threshold = ladder.lastOrNull { count >= it } ?: return null
        if (threshold <= warnedAt) return null
        return Rung(threshold, if (threshold == ladder.last() && canStop) Severity.Stop else Severity.Warn)
    }

    /** Looping at the end between [period] different states: [length] is the length of the tail that fits this loop, [rounds] is how many whole rounds were made. */
    data class Cycle(val period: Int, val length: Int) {
        val rounds: Int get() = length / period
    }

    /**
     * Whether the end of the states reached in order (adjacent ones differ) loops between 2 to [MAX_CYCLE] states: A B A B is 2 rounds of a 2-state loop,
     * A B C A B C is 2 rounds of a 3-state loop. Null when nothing repeats by at least one step; when several loop lengths fit, the longest run is taken.
     */
    fun cycle(trail: List<Long>): Cycle? {
        var best: Cycle? = null
        for (p in 2..MAX_CYCLE) {
            if (trail.size < p + 1) continue
            if (trail.takeLast(p).toSet().size != p) continue
            var len = p
            var i = trail.size - 1
            while (i - p >= 0 && trail[i] == trail[i - p]) { len++; i-- }
            if (len > p && (best == null || len > best.length)) best = Cycle(p, len)
        }
        return best
    }

    /** The level to give for [consecutive] consecutive failures, [unrecoverable] of them unrecoverable; null when below the first level. */
    fun failures(consecutive: Int, unrecoverable: Int): Severity? = when {
        consecutive >= FAILURE_LADDER.last() || unrecoverable >= UNRECOVERABLE_LADDER.last() -> Severity.Stop
        consecutive >= FAILURE_LADDER.first() || unrecoverable >= UNRECOVERABLE_LADDER.first() -> Severity.Warn
        else -> null
    }
}

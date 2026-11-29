package com.ganguydhrubo.aira.core.learn.teach

import com.ganguydhrubo.aira.core.learn.skills.PersonalSkill

/**
 * The process was killed after organising finished and the draft was saved, but before the session was written to disk:
 * on recovery the draft awaiting confirmation for the same trace is found again by `learned_from`, and not generated again.
 */
object TeachPending {
    fun find(drafts: Map<String, PersonalSkill>, traceId: String): Pair<String, PersonalSkill>? {
        val marker = TeachSkill.PREFIX + traceId
        return drafts.entries.firstOrNull { it.value.learnedFrom == marker }?.toPair()
    }
}

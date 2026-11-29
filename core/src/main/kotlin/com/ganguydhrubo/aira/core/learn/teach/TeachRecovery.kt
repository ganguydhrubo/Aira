package com.ganguydhrubo.aira.core.learn.teach

/**
 * How to carry on using a session on disk after the process restarts.
 *
 * Collecting and paused cannot continue collecting after a restart, so they become stopped.
 * A session that was already summarising but whose draft was not saved goes back to summarising to be organised once more: only while summarising may the draft and failure reason be written,
 * and staying at summarised would leave this demonstration stuck at "could not be written into a draft", and even a draft that was written would not be shown.
 */
object TeachRecovery {
    fun afterLoad(session: TeachSession): TeachSession = when {
        session.phase == TeachPhase.Recording || session.phase == TeachPhase.Paused ->
            session.copy(phase = TeachPhase.Interrupted)
        session.phase == TeachPhase.Reviewing && session.draftId == null ->
            session.copy(phase = TeachPhase.Drafting)
        else -> session
    }
}

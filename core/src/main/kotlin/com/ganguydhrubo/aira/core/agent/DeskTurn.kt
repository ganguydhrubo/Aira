package com.ganguydhrubo.aira.core.agent

/**
 * A turn the front desk writes into the conversation (when chat and calls go through the front desk): words the front desk replied itself, not a result run by a background task.
 * - [STATUS]: the user said a sentence and the front desk replied with one (it may have dispatched a job along the way, and the dispatched task is recorded in [Turn.deskTasks]);
 * - [REPORT_STATUS]: a background task changed, and the front desk says one report line (no words from the user).
 * Both are normal replies and not "not finished"; when handed to the model they are described as words the front desk replied (see [Conversation.context]).
 */
object DeskTurn {
    const val STATUS = "desk"
    const val REPORT_STATUS = "desk_report"

    /** The prefix of [Turn.runId] for the front desk turn on the chat page: used only to recognise this turn (the one on the UI matches the stored one), with no corresponding run record. */
    const val RUN_PREFIX = "desk:"

    fun isDesk(t: Turn): Boolean = t.status == STATUS || t.status == REPORT_STATUS

    /** The reason recorded when the front desk turn did not manage to reply and did not manage to dispatch ([Turn.note]); null for one that replied normally. */
    fun failure(t: Turn): String? = t.note?.takeIf { t.status == STATUS }
}

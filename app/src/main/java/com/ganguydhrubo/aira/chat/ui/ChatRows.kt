package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.cap.phone.setup.PhoneSetupPrompt
import com.ganguydhrubo.aira.cap.web.KeptPage
import com.ganguydhrubo.aira.task.SteerNote
import com.ganguydhrubo.aira.task.SteerState

/**
 * Which turn the "Go to settings" row follows: one that matches a run number follows that turn; if it does not match (the number is not yet synced into the conversation, or that run
 * opened no run record) it returns -1 and hangs at the end as before. Returns null, so nothing is shown, when it is not for the current conversation, was not triggered, or there is no turn to hang it on.
 */
internal fun phoneSetupRow(need: PhoneSetupPrompt.Need?, conversationId: String?, exchanges: List<Exchange>): Int? {
    if (need == null || exchanges.isEmpty()) return null
    if (need.conversationId != null && need.conversationId != conversationId) return null
    val match = need.runId?.let { rid -> exchanges.indexOfFirst { it.runId == rid } } ?: -1
    return if (match >= 0) match else -1
}

/**
 * The row keys the current UI state will generate, in LazyColumn order. Both auto-scroll to the end and "jump to the message of a turn" use this one copy,
 * so each does not count again on its own. The conditions correspond one to one with ChatScreen.exchange and its auxiliary rows; the status row at the end takes a LazyList item even when it temporarily has no visible content.
 */
internal fun chatItemKeys(
    exchanges: List<Exchange>,
    kept: KeptPage?,
    phoneSetupRow: Int?,
    hasBlocked: Boolean,
    calls: CallMarks = CallMarks.None,
    needs: List<String> = emptyList(),
): List<String> = buildList {
    if (exchanges.isEmpty() && !hasBlocked && calls.isEmpty()) add("empty")
    exchanges.forEachIndexed { index, ex ->
        calls.before(index).forEach { add(it.key) }
        if (timeMarkAt(exchanges, index, calls) != null) add(timeMarkKey(index))
        // The foreground row: the user bubble, and the foreground words (a row is taken even with no words)
        if (ex.deskReply != null) {
            if (ex.goal.isNotEmpty()) add("u$index")
            add("r$index")
            return@forEachIndexed
        }
        if (ex.goal.isNotEmpty()) add("u$index")
        val active = ex.status.isActive()
        val answering = ex.status == ExchangeStatus.Working && !ex.draft.isNullOrBlank()
        val showSteps = active && !answering
        // When no steps are running (finished, or writing the summary), interjections collapse into small text right below the user message
        if (!showSteps) {
            ex.steers.filterNot { it.state == SteerState.Withdrawn }.forEach { note -> add("m$index-${note.id}") }
        }
        if (showSteps) add("s$index")
        if (!ex.draft.isNullOrBlank()) add("d$index")
        add("r$index")
        if (KeptRow.of(ex, kept) != null) add("k$index")
        if (ex.files.isNotEmpty()) add("f$index")
        if (ex.runId != null && (ex.memoryNotes.isNotEmpty() || ex.skillNotes.isNotEmpty())) add("m$index")
        if (phoneSetupRow == index) add("ps$index")
    }
    calls.tail.forEach { add(it.key) }
    needs.forEach { add(needCardKey(it)) }
    if (phoneSetupRow == -1 && exchanges.isNotEmpty()) add("phone-setup")
    if (hasBlocked) add("blocked")
}

/**
 * How many rows the current UI state will generate in the LazyColumn. Auto-scroll to the end must compute its target from this current state, and must not read the previous frame
 * LazyListLayoutInfo.totalItemsCount: a side effect after sending may run before the new rows are measured, and the old row count would leave the new turn outside the viewport.
 */
internal fun chatItemCount(
    exchanges: List<Exchange>,
    kept: KeptPage?,
    phoneSetupRow: Int?,
    hasBlocked: Boolean,
    calls: CallMarks = CallMarks.None,
    needs: List<String> = emptyList(),
): Int = chatItemKeys(exchanges, kept, phoneSetupRow, hasBlocked, calls, needs).size

/** The row key of the question card at the end of the conversation when the task [taskId] dispatched by the foreground needs you. */
internal fun needCardKey(taskId: String) = "need-$taskId"

/** When two adjacent turns are at least this far apart, a time row is drawn between them. */
internal const val TIME_MARK_GAP_MS = 5 * 60_000L

/** The key of the time row above turn [index]. */
internal fun timeMarkKey(index: Int) = "t$index"

/** The time of this turn: a restored turn uses the saved time, and a newly started one uses its start time; null if neither exists. */
internal val Exchange.timeMs: Long? get() = atMs ?: startedAt.takeIf { it > 0L }

/**
 * The time for the time row above turn [index]: the first turn draws it if it has a time, and later ones draw it only when they are at least [TIME_MARK_GAP_MS] after the previous turn that has a time;
 * null when a call row sits right before this turn (the call row carries its own time), or when this turn has no time.
 */
internal fun timeMarkAt(exchanges: List<Exchange>, index: Int, calls: CallMarks): Long? {
    if (calls.before(index).isNotEmpty()) return null
    val at = exchanges.getOrNull(index)?.timeMs ?: return null
    val previous = (index - 1 downTo 0).firstNotNullOfOrNull { exchanges[it].timeMs }
    return at.takeIf { previous == null || at - previous > TIME_MARK_GAP_MS }
}

/** The key of the target message in [chatItemKeys]; null when the turn or message is no longer there. */
internal fun chatTargetKey(exchanges: List<Exchange>, target: ChatTarget): String? {
    if (target is ChatTarget.Call) return callStartKey(target.callId)
    val turn = target.turnIndex
    val ex = exchanges.getOrNull(turn) ?: return null
    return when (target) {
        is ChatTarget.Message -> {
            val note = target.steerIndex?.let { visibleSteer(ex, it) }
            val showSteps = ex.status.isActive() && !(ex.status == ExchangeStatus.Working && !ex.draft.isNullOrBlank())
            // While working an interjection is a step within the steps (no separate row), and only after it is collapsed to small text (finished/writing summary) is there a separate row to jump to
            if (target.steerIndex != null && note != null && !showSteps) "m$turn-${note.id}" else turnStartKey(turn, ex)
        }
        is ChatTarget.Reply -> turnStartKey(turn, ex)
        is ChatTarget.Files -> if (ex.files.isNotEmpty()) "f$turn" else turnStartKey(turn, ex)
        is ChatTarget.Status -> "r$turn"
        is ChatTarget.Call -> callStartKey(target.callId)
    }
}

/** A withdrawn interjection is not shown on the chat page, and must be skipped when looking by position. */
private fun visibleSteer(ex: Exchange, index: Int): SteerNote? =
    ex.steers.filterNot { it.state == SteerState.Withdrawn }.getOrNull(index)

/** The start of this turn: if there is a user bubble jump to the bubble, otherwise fall back to the result card. */
private fun turnStartKey(turnIndex: Int, ex: Exchange): String =
    if (ex.goal.isNotEmpty()) "u$turnIndex" else "r$turnIndex"

private val ChatTarget.turnIndex: Int
    get() = when (this) {
        is ChatTarget.Message -> this.turnIndex
        is ChatTarget.Reply -> this.turnIndex
        is ChatTarget.Files -> this.turnIndex
        is ChatTarget.Status -> this.turnIndex
        is ChatTarget.Call -> -1
    }

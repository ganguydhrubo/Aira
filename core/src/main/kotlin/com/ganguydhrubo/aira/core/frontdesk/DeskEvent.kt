package com.ganguydhrubo.aira.core.frontdesk

import com.ganguydhrubo.aira.core.agent.TaskState

/** A change in a background task that the front desk should know about; [taskId] is this task's id. */
sealed interface DeskEvent {
    val taskId: String

    /** Started (including when its turn in the queue comes). */
    data class Started(override val taskId: String) : DeskEvent
    /** Waiting behind others; [position] starts at 1 and says how many are ahead. */
    data class Queued(override val taskId: String, val position: Int) : DeskEvent
    /** A one-sentence line on what it is doing, with details stripped and shortened. */
    data class Progress(override val taskId: String, val line: String) : DeskEvent
    /** The task is asking the user a question; when [options] is not empty they are the choices. */
    data class NeedsAnswer(override val taskId: String, val prompt: String, val options: List<String>?) : DeskEvent
    /** The user must do something on the phone (confirm, take over, meet a precondition). */
    data class NeedsAction(override val taskId: String, val kind: ActionKind) : DeskEvent
    /** The background has finished and given an answer; [answer] is the full original text (the model and the read-aloud path each cut it again to [DESK_RESULT_MAX_CHARS] characters). */
    data class Succeeded(override val taskId: String, val answer: String) : DeskEvent
    data class Failed(override val taskId: String, val reason: String) : DeskEvent
    data class Cancelled(override val taskId: String) : DeskEvent
}

/** The kinds of thing the user must do: consent to an irreversible action once, take over the phone, make a precondition true. */
enum class ActionKind { Confirm, Takeover, Prerequisite }

object DeskEvents {
    /**
     * Turns a task state change from [previous] to [next] into one front desk event; null if nothing changed or this change does not need to be known by the front desk.
     * [previous] null means this task is seen for the first time. Queueing is not judged from the state: only the initiator knows the position, so the initiator supplies [DeskEvent.Queued].
     */
    fun classify(taskId: String, previous: TaskState?, next: TaskState): DeskEvent? {
        if (previous == next) return null
        return when (next) {
            TaskState.Idle -> null
            is TaskState.Running -> when {
                previous == null || previous == TaskState.Idle || (previous is TaskState.Held && previous.reason.queued) ->
                    DeskEvent.Started(taskId)
                previous is TaskState.Running -> progressLine(previous.narration, next.narration)?.let { DeskEvent.Progress(taskId, it) }
                else -> null
            }
            is TaskState.WaitingInput -> DeskEvent.NeedsAnswer(taskId, next.prompt, next.options)
            is TaskState.WaitingConfirmation -> DeskEvent.NeedsAction(taskId, ActionKind.Confirm)
            is TaskState.WaitingTakeover -> DeskEvent.NeedsAction(taskId, ActionKind.Takeover)
            is TaskState.Held -> if (next.reason.needsYou) DeskEvent.NeedsAction(taskId, ActionKind.Prerequisite) else null
            is TaskState.Succeeded -> DeskEvent.Succeeded(taskId, next.answer)
            is TaskState.Failed -> DeskEvent.Failed(taskId, next.reason)
            TaskState.Cancelled -> DeskEvent.Cancelled(taskId)
        }
    }

    /** Counts as new progress only when the progress note has text after cleaning and differs from the previous one after cleaning (a difference only in coordinates or details in quotes does not count as a change). */
    private fun progressLine(before: String?, after: String?): String? {
        val line = deskLine(after) ?: return null
        return line.takeIf { it != deskLine(before) }
    }
}

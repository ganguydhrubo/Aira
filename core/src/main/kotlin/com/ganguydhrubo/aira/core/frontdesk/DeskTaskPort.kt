package com.ganguydhrubo.aira.core.frontdesk

import com.ganguydhrubo.aira.core.agent.TaskState
import kotlinx.coroutines.flow.StateFlow

/** The things the front desk can do to a background task; a task id is that task's child conversation id. */
interface DeskTaskPort {
    /** Dispatch a new task: [words] is the user's original words, [note] is the note the front desk added (the two are handed to the background separately), attached under [parentConversation]. */
    fun dispatch(words: String, note: String, parentConversation: String): DispatchOutcome

    /**
     * Dispatch a new task that carries files (a message the user sent from the input box with attachments): first open the child conversation (attached under [parentConversation]),
     * [prepare] puts the files into the child conversation's workspace and gives the original words handed to the background (the user's words followed by file lines); if it returns null (the files were not placed)
     * or fails, the child conversation is deleted and nothing is dispatched. No note: this message does not go through the front desk model. A port that does not support files returns Failed.
     */
    suspend fun dispatchWithFiles(parentConversation: String, prepare: suspend (child: String) -> String?): DispatchOutcome =
        DispatchOutcome.Failed("files_unsupported")

    /** The state of this task; null when the id is not recognised. */
    fun state(taskId: String): StateFlow<TaskState>?

    /**
     * Whether run [runKey] is the run of the task this port is following; if so, gives the task id. Runs opened later in a task's child conversation
     * do not count; null when the port does not distinguish runs.
     */
    fun followedTaskOf(runKey: String): String? = null

    /** Position in the start queue while still in it (from 1); null when already started or not recognised. */
    fun queuePosition(taskId: String): Int?

    /** Add a sentence from the user to a running task; returns false when not accepted. */
    fun steer(taskId: String, words: String): Boolean

    /** Answer the question the task is asking; returns false when the task is not waiting for an answer. */
    fun answer(taskId: String, words: String): Boolean

    /** Cancel a task; returns false when it already finished or is not recognised. */
    fun cancel(taskId: String): Boolean
}

/** The result of dispatching: started, queued behind others ([position] from 1), or not dispatched. */
sealed interface DispatchOutcome {
    data class Started(val taskId: String) : DispatchOutcome
    data class Queued(val taskId: String, val position: Int) : DispatchOutcome
    data class Failed(val reason: String) : DispatchOutcome
}

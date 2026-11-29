package com.ganguydhrubo.aira.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext

/** What deleting a conversation takes with it: whether there are running or queued tasks (they will be stopped), and how many scheduled tasks are tied to it (they are kept). */
data class DeleteImpact(val runningTask: Boolean, val schedules: Int)

/** Progress of a bulk delete: [total] items in all, [done] already handled, of which [failed] could not be deleted. */
data class DeleteBatch(val total: Int, val done: Int, val failed: Int) {
    /** Everything is handled (whether or not it succeeded). */
    val finished: Boolean get() = done >= total
}

/**
 * Deletes a conversation: stops its running and queued tasks and waits for them to finish (the turn saved on finishing is also within the scope of the delete),
 * then deletes the conversation record, and then cleans up its workspace (attachments, screens sent by the user, files written by tasks).
 * Scheduled tasks have their own management page and are not deleted with the history; the next trigger leaves a result again under the original conversation id.
 * Run records (used for run statistics) are global and are not deleted.
 */
class ConversationDeleter(
    private val store: ConversationStore,
    /** Conversations with a task running or queued. */
    private val active: StateFlow<List<String>>,
    /** Stops all running and queued tasks of this conversation. */
    private val cancelTasks: (conversationId: String) -> Unit,
    /** The ids of the scheduled tasks tied to this conversation; used only for the prompt before deleting, and the plans themselves are kept. */
    private val schedulesOf: (conversationId: String) -> List<String>,
    /** Deletes the workspace of this conversation. */
    private val deleteWorkspace: suspend (conversationId: String) -> Unit,
    /** After stopping tasks, wait at most this long for them to finish; after that, delete anyway. */
    private val stopWaitMs: Long = 15_000,
    /** Where scheduled tasks and conversation records are read and written. */
    private val io: CoroutineContext = Dispatchers.IO,
    private val forgetRemoteTasks: (String) -> Unit = {},
    private val isSharedWorkspace: (String) -> Boolean = { store.projectId(it) != null },
    private val onDeleted: suspend (String) -> Unit = {},
) {
    fun impact(conversationId: String): DeleteImpact =
        DeleteImpact(conversationId in active.value, runCatching { schedulesOf(conversationId).size }.getOrDefault(0))

    suspend fun delete(conversationId: String) {
        if (conversationId in active.value) {
            cancelTasks(conversationId)
            withTimeoutOrNull(stopWaitMs) { active.first { conversationId !in it } }
        }
        val sharedWorkspace = withContext(io) {
            val shared = isSharedWorkspace(conversationId)
            forgetRemoteTasks(conversationId)
            store.delete(conversationId)
            shared
        }
        // Only clean up standalone attachments after history is removed; shared project workspaces stay intact.
        if (!sharedWorkspace) {
            try { deleteWorkspace(conversationId) } catch (e: CancellationException) { throw e } catch (e: Exception) { }
        }
        try { onDeleted(conversationId) } catch (e: CancellationException) { throw e } catch (e: Exception) { }
    }
}

package com.ganguydhrubo.aira.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext

/** What deleting a project takes with it: how many conversations, how many running or queued tasks, and how many scheduled tasks are tied to those conversations (scheduled plans are kept). */
data class ProjectDeleteImpact(val conversations: Int, val runningTasks: Int, val schedules: Int)

/**
 * Deletes a project: stops the running or queued tasks of all conversations in the project and waits for them to finish, deletes the conversation history and the project definition inside it,
 * then deletes the project shared workspace (`p-<projectId>`) and cleans up the matching import records. Scheduled plans are kept.
 */
class ProjectDeleter(
    private val projects: ProjectStore,
    private val conversations: ConversationStore,
    private val active: StateFlow<List<String>>,
    private val cancelTasks: (conversationId: String) -> Unit,
    private val schedulesOf: (conversationId: String) -> List<String>,
    private val deleteProjectWorkspace: suspend (projectId: String) -> Unit,
    private val stopWaitMs: Long = 15_000,
    private val io: CoroutineContext = Dispatchers.IO,
    private val forgetRemoteTasks: (String) -> Unit = {},
    private val onDeleted: suspend (projectId: String, conversationIds: List<String>) -> Unit = { _, _ -> },
) {
    fun impact(projectId: String): ProjectDeleteImpact {
        val memberIds = memberConversationIds(projectId)
        val memberSet = memberIds.toSet()
        val runningCount = active.value.count { it in memberSet }
        val scheduleCount = memberIds.sumOf { id -> runCatching { schedulesOf(id).size }.getOrDefault(0) }
        return ProjectDeleteImpact(memberIds.size, runningCount, scheduleCount)
    }

    suspend fun delete(projectId: String) {
        val memberIds = withContext(io) { memberConversationIds(projectId) }
        val memberSet = memberIds.toSet()
        val activeMembers = active.value.filter { it in memberSet }
        if (activeMembers.isNotEmpty()) {
            activeMembers.forEach(cancelTasks)
            withTimeoutOrNull(stopWaitMs) { active.first { current -> current.none { it in memberSet } } }
        }
        val deletedIds = withContext(io) {
            // After the tasks are stopped, collect the members again (new sidecar files may have been written meanwhile), then delete the records and the project definition
            val allMembers = (memberIds + memberConversationIds(projectId)).distinct()
            for (id in allMembers) {
                forgetRemoteTasks(id)
                conversations.delete(id)
            }
            projects.delete(projectId)
            allMembers
        }
        try { deleteProjectWorkspace(projectId) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        try { onDeleted(projectId, deletedIds) } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    /**
     * Conversations in the project: those with a first turn saved and a sidecar file pointing at this project, plus those with a task running or queued whose first turn is not saved yet.
     * When a new conversation sends its first sentence it writes the `.project` sidecar first, and the first turn is written into the conversation file only when the task finishes, so [ConversationStore.list] does not have it yet;
     * if it were missed, deleting the project would not stop its task, and on finishing it would write the conversation back.
     */
    fun memberConversationIds(projectId: String): List<String> =
        (conversations.list(includeArchived = true).filter { it.projectId == projectId }.map { it.id } +
            active.value.filter { conversations.projectId(it) == projectId }).distinct()
}

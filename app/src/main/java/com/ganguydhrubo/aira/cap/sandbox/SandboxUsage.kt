package com.ganguydhrubo.aira.cap.sandbox

import com.ganguydhrubo.aira.chat.ConversationSummary
import com.ganguydhrubo.aira.chat.Project
import java.nio.file.Files

/**
 * How much one workspace (conversation or project) takes: [dirName] is its directory name under `work/`; [conversationId], [projectId], [title]
 * identify the conversation or project it belongs to (null when both have been deleted and it cannot be recognised); when [busy] is true a task is running or queued and it cannot be cleared.
 */
data class WorkspaceUsage(
    val dirName: String,
    val conversationId: String?,
    val title: String?,
    val bytes: Long,
    val busy: Boolean,
    val projectId: String? = null,
)

/** Space taken by files and the compute environment: the runtime, skills, and each workspace (the large ones first). */
data class SandboxUsage(val runtime: Long, val skills: Long, val workspaces: List<WorkspaceUsage>) {
    val workspacesTotal: Long get() = workspaces.sumOf { it.bytes }
    val total: Long get() = runtime + skills + workspacesTotal
}

/**
 * Reads and clears the workspaces of each conversation/project. Size is counted by ordinary files in the directory tree, not following links (a command in the workspace can create links, and wherever they point is not counted);
 * clearing goes through the file gate by handle, not following links, holds the exclusive permit of the tree lock ([SandboxDirs.exclusiveWrite]), and is mutually exclusive with commands and other writes;
 * when the conversation or project it belongs to has a task running or queued it is not cleared ([active]), so as not to delete files a task is using. The runtime and skills come with the app and are not cleared here.
 */
class SandboxUsageReader(
    private val dirs: SandboxDirs,
    /** The stored conversations (id, title and project it belongs to). */
    private val conversations: () -> List<ConversationSummary>,
    /** Conversations that have a task running or queued. */
    private val active: () -> Collection<String>,
    /** The list of stored projects (id and name). */
    private val projects: () -> List<Project> = { emptyList() },
    private val resolveWorkspace: ((String) -> WorkspaceKey)? = null,
) {
    /** Reads the disk once; a workspace may have many files, so call it on a background thread. */
    fun read(): SandboxUsage {
        val projList = projects()
        val projIds = projList.map { it.id }.toSet()
        val projByDir = projList.associateBy { dirs.workspace(WorkspaceKey.Project(it.id)).name }
        val convList = conversations()
        val convByDir = convList
            .filter { it.projectId == null || it.projectId !in projIds }
            .associateBy { dirs.workspace(WorkspaceKey.Conversation(it.id)).name }
        val busy = busyDirs(convList, projIds)
        val workspaces = dirs.work.listFiles().orEmpty().filter { !Files.isSymbolicLink(it.toPath()) && it.isDirectory }.map { dir ->
            val p = projByDir[dir.name]
            if (p != null) {
                WorkspaceUsage(dir.name, conversationId = null, p.name, AndroidSandbox.treeBytes(dir.toPath()), dir.name in busy, projectId = p.id)
            } else {
                val c = convByDir[dir.name]
                WorkspaceUsage(dir.name, c?.id, c?.title, AndroidSandbox.treeBytes(dir.toPath()), dir.name in busy)
            }
        }.sortedByDescending { it.bytes }
        return SandboxUsage(AndroidSandbox.treeBytes(dirs.rootfs.toPath()), AndroidSandbox.treeBytes(dirs.skills.toPath()), workspaces)
    }

    /** Clears the workspace named [dirName] under `work/`; when a task is running it is not cleared and returns false. */
    suspend fun clear(dirName: String): Boolean = dirs.exclusiveWrite {
        // Waiting for the tree permit and switching to IO may both suspend: check after getting it, and do not use the busy snapshot from before the wait.
        if (dirName in busyDirs()) return@exclusiveWrite false
        dirs.deleteWorkDir(dirName)
        true
    }

    /** Clears all workspaces that are not in use; returns the number left because a task is running. */
    suspend fun clearAll(): Int = dirs.exclusiveWrite {
        val names = dirs.work.listFiles().orEmpty().map { it.name }
        var busy = 0
        for (name in names) {
            // The earlier workspaces may take long to delete: check again before deleting each workspace.
            if (name in busyDirs()) busy++
            else runCatching { dirs.deleteWorkDir(name) }
        }
        busy
    }

    private fun busyDirs(
        convList: List<ConversationSummary> = conversations(),
        projIds: Set<String> = projects().map { it.id }.toSet(),
    ): Set<String> {
        val resolver = resolveWorkspace
        if (resolver != null) {
            return active().map { dirs.workspace(resolver(it)).name }.toSet()
        }
        val projectOfConv = convList.associate { it.id to it.projectId }
        return active().map { convId ->
            val key = projectOfConv[convId]?.takeIf { it in projIds }?.let(WorkspaceKey::Project)
                ?: WorkspaceKey.Conversation(convId)
            dirs.workspace(key).name
        }.toSet()
    }
}

package com.ganguydhrubo.aira.cap.sandbox

import android.content.Context
import com.ganguydhrubo.aira.core.workspace.WorkspaceFileGate
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import com.ganguydhrubo.aira.core.workspace.SandboxTree
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The sandbox's directories on the host: the root filesystem, workspaces, skills and /proc stand-ins under `files/sandbox/`; PRoot's temporary directory is in the cache;
 * executables are only in [nativeDir] (from Android 10 files in the data directory cannot be execve'd).
 */
class SandboxDirs internal constructor(
    val root: File, val tmp: File, val nativeDir: File,
    /** Reads and writes of these directories on the host side (which the sandbox can touch) all go through it; on the phone it is [AndroidFdSys.gate], and JVM tests pass the path-based one. */
    val gate: WorkspaceFileGate,
    /** Writing into this tree first takes its permit; on the phone it is the one per process ([SandboxOwner]), and tests supply their own. No default: a private one cannot lock out others. */
    val tree: SandboxTree,
) {
    constructor(context: Context) : this(
        File(context.filesDir, "sandbox"), File(context.cacheDir, "proot-tmp"), File(context.applicationInfo.nativeLibraryDir),
        AndroidFdSys.gate, SandboxOwner.of(context).sandboxTree,
    )

    val rootfs: File get() = File(root, "rootfs")
    val work: File get() = File(root, "work")
    val skills: File get() = File(root, "skills")
    val procStandIns: File get() = File(root, "proc")
    /** The MCP package cache shared by all workspaces and writable by the sandbox (installed npm/pypi packages, not user data). */
    val mcpCache: File get() = File(root, "mcp-cache")

    /** One directory per workspace: `p-<ID>` for a project, `c-<ID>` or `h-<hash>` for a conversation (never clashing with `p-`). */
    fun workspace(key: WorkspaceKey): File = File(work, dirName(key))

    fun lib(name: String): File = File(nativeDir, name)

    /**
     * Deleting or replacing the whole directories that commands in the sandbox can write (workspaces, runtime) all goes through here: done on an IO thread holding the exclusive permit of [tree],
     * starts only after running commands and other writes have all ended, and until it is done new commands and imports also wait, so nobody writes in while it is deleting.
     * The cost: however long deleting a big directory takes, the sandbox commands of all conversations wait that long. The situation may change while waiting for the permit (for example the conversation gets a task again),
     * so the conditions to check are looked at in [block] after the permit is taken.
     */
    suspend fun <T> exclusiveWrite(block: suspend () -> T): T = tree.exclusive { withContext(Dispatchers.IO) { block() } }

    /** Deletes the whole workspace for [key] (deleted by handle, links not followed, see [exclusiveWrite]). */
    suspend fun deleteWorkspace(key: WorkspaceKey) = deleteWorkDir(workspace(key).name)

    /**
     * Deletes the workspace named [dirName] under `work/`. When there is none to begin with (nothing was ever written into it) it returns at once without taking the exclusive permit:
     * taking the exclusive permit means taking back all leases ([SandboxTree.lease]), and terminals open in other conversations and running stdio MCP servers would all be stopped, while here there is nothing to delete.
     * This check is outside the permit: writes that already hold a shared permit but have not yet created the directory (commands, imported attachments, saving the screen) no longer wait for it to finish,
     * and the workspace it creates stays, listed under "Used space" in settings as "deleted conversations", where it can be cleared.
     */
    suspend fun deleteWorkDir(dirName: String) {
        if (withContext(Dispatchers.IO) { !Files.exists(File(work, dirName).toPath(), LinkOption.NOFOLLOW_LINKS) }) return
        exclusiveWrite { gate.deleteTree(work, dirName) }
    }

    /**
     * Creates all the directories to be bound before binding: when a source directory does not exist PRoot writes a warning to standard error,
     * and standard error is merged into the command output, so the model would see it. The skill directory is just an empty directory when it has not been synced yet.
     */
    fun ensureBindSources(workspace: File) {
        for (d in listOf(workspace, skills, tmp, mcpCache)) d.mkdirs()
    }

    private fun dirName(key: WorkspaceKey): String = when (key) {
        is WorkspaceKey.Project -> "p-${key.id}"
        is WorkspaceKey.Conversation -> conversationDirName(key.id)
    }

    private fun conversationDirName(id: String): String =
        if (SAFE_ID.matches(id)) "c-$id"
        else "h-" + MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

    private companion object {
        val SAFE_ID = Regex("^[A-Za-z0-9_-]{1,100}$")
    }
}

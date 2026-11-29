package com.ganguydhrubo.aira.core.cap.sandbox

import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import com.ganguydhrubo.aira.core.learn.knowledge.ScriptEntry
import com.ganguydhrubo.aira.core.workspace.SandboxError
import com.ganguydhrubo.aira.core.workspace.WorkspaceFileGate
import com.ganguydhrubo.aira.core.workspace.SandboxTree
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

/** When a sandbox command asks for phone tools, hands back this task's action execution entry. */
fun interface PhoneCommandHandler {
    suspend fun call(tool: String, args: JsonObject): JsonObject
}

sealed interface SandboxStatus {
    data class Unsupported(val reason: String) : SandboxStatus
    data object NotInstalled : SandboxStatus
    data class Installing(val percent: Int, val step: String) : SandboxStatus
    data class Ready(val network: Boolean) : SandboxStatus
    data class Broken(val reason: String) : SandboxStatus
}

/** The only entry through which the agent touches the Linux sandbox; paths are all paths inside the sandbox ([SandboxPaths]). */
interface SandboxPort {
    val folderFiles: FolderFiles? get() = null

    /** The tree lock of the sandbox directory: everything written into the workspace is written inside its permit. */
    val tree: SandboxTree

    fun status(): SandboxStatus

    /** Whether the user allows the sandbox to go online (known even when the runtime is not yet ready); by default the one in the readiness state. */
    fun networkAllowed(): Boolean = (status() as? SandboxStatus.Ready)?.network == true

    /** [cwd]: a path relative to `/workspace`, null means `/workspace` itself. */
    suspend fun run(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long, onProgress: (String) -> Unit): CommandResult

    /**
     * Starts a long-running command (stdio MCP server), with stdin/stdout/stderr connected directly to the process. Not supported by default;
     * the implementation must keep the process inside the sandbox and not let it reach the app's private directory. [environment] is explicitly added environment
     * (secrets enter the process through here, not argv), merged by the implementation by an allowlist, and the host/app environment is not inherited.
     */
    suspend fun openProcess(workspace: String, argv: List<String>, cwd: String? = null, environment: Map<String, String> = emptyMap()): SandboxProcess =
        throw SandboxError("sandbox_stdio_unsupported", "This device cannot run stdio MCP servers.", recoverable = true)

    /**
     * A terminal the user opens themselves: starts a shell with a pseudo-terminal in [workspace]. It belongs to no task, does not go through the model,
     * and writes no run record; like [run] it runs under the network setting at the time. Not supported by default.
     */
    suspend fun openShell(workspace: String, cols: Int = 80, rows: Int = 24): SandboxShell =
        throw SandboxError("sandbox_shell_unsupported", "This device cannot open a terminal.", recoverable = true)

    /** When the current task provides the phone tool entry, commands can call it through the bridge; old implementations may still implement only [run]. */
    suspend fun runWithPhone(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long,
        onProgress: (String) -> Unit, phone: PhoneCommandHandler?): CommandResult =
        run(workspace, argv, cwd, timeoutMs, onProgress)

    /** The host file for a sandbox path; null if out of bounds (symbolic links pointing outside included) or when [forWrite] and it is not under the workspace. Used only for judging; reads and writes go through [files]. */
    fun hostPath(workspace: String, sandboxPath: String, forWrite: Boolean): File?

    /** The host side reads and writes files in the sandbox directory all through this gate: open once, verify on the handle, then read and write on that handle. */
    val files: WorkspaceFileGate

    /** The normalised sandbox path -> (host root directory, relative path under the root), handed to [files]; the skill directory is read-only, null if out of bounds. Creates the workspace directory if it does not exist. */
    fun hostRoot(workspace: String, normalized: String, forWrite: Boolean): Pair<File, String>?

    /** Saves to the phone's "Download/Aira" and returns "Download/Aira/<name>". */
    suspend fun share(file: File, name: String): String

    fun freeBytes(): Long
    fun workspaceBytes(workspace: String): Long

    /**
     * Saves the complete output to /workspace/.aira/out-<n>.txt and returns the sandbox path. Created through [files] (when .aira was replaced by a link or similar it throws and writes nothing).
     */
    fun saveOutput(workspace: String, text: String): String

    /** [skillPath]: a skill directory under `/opt/aira/skills` (relative path); reads the manifest bundled with the app, empty if none. */
    fun scriptManifest(skillPath: String): List<ScriptEntry>

    /**
     * When the runtime is not ready yet (first launch unpacking, or not yet started): starts preparing and waits for it, at most [timeoutMs]; returns the state after waiting.
     * Returns as soon as possible on unsupported devices or when preparation fails. The default implementation does not wait.
     */
    suspend fun awaitReady(timeoutMs: Long): SandboxStatus = status()

    /** Checks `/opt/aira/skills` against the bundled copy: extra, missing and modified ones are all synced again. A failure is only recorded, not thrown. */
    suspend fun prepare() {}

    /** The [file] under [skillPath] is byte-for-byte the same as the bundled copy; if different it syncs once more and checks again, false if still different. */
    suspend fun verifyScript(skillPath: String, file: String): Boolean = true
}

/** The long-running process returned by [SandboxPort.openProcess]; on close the whole process tree ends. */
interface SandboxProcess : Closeable {
    val stdin: OutputStream
    val stdout: InputStream
    val stderr: InputStream
}

/**
 * A session of the user terminal: [input] is written to the shell's stdin, [output] is stdout and stderr merged.
 * On close the whole process tree ends; [revoked] becomes true when the tree lock is taken back by reset/cleanup.
 */
interface SandboxShell : Closeable {
    val input: OutputStream
    val output: InputStream

    /** The exit code when the shell exits; if killed by a signal it is 128 + the signal. */
    val exited: Deferred<Int>

    /** True after it is taken back by the exclusive permit of [SandboxTree] (reset, clearing the workspace). */
    val revoked: StateFlow<Boolean>

    /** Resizes the window; does nothing when the implementation does not support it. */
    fun resize(cols: Int, rows: Int) {}
}

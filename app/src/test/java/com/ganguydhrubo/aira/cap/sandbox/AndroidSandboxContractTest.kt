package com.ganguydhrubo.aira.cap.sandbox

import com.ganguydhrubo.aira.core.workspace.SandboxTree
import com.ganguydhrubo.aira.core.cap.sandbox.SandboxPathContract
import com.ganguydhrubo.aira.core.cap.sandbox.SandboxPort
import com.ganguydhrubo.aira.core.cap.sandbox.SandboxStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The path rules of AndroidSandbox run on the JVM: the directory is replaced by a temporary directory, and no process is started. */
class AndroidSandboxContractTest : SandboxPathContract() {
    private val tmp: File = Files.createTempDirectory("android-sandbox").toFile()
    private fun dirs() = SandboxDirs(File(tmp, "files/sandbox"), File(tmp, "cache/proot-tmp"), File(tmp, "lib"), JVM_GATE, SandboxTree())
    override fun sandbox(): SandboxPort = AndroidSandbox(dirs(), { SandboxStatus.Ready(false) }, { emptyList() })
    override fun outsideDir(): File = File(tmp, "outside").apply { mkdirs() }

    // Reading files, searching files and checking upload paths do not hold the write-tree permit: if they incidentally created the workspace directory, the final rmdir would hit ENOTEMPTY when a reset is halfway through deleting
    @Test fun lookingUpPathsNeverCreatesTheWorkspace() {
        val sb = AndroidSandbox(dirs(), { SandboxStatus.Ready(false) }, { emptyList() })
        assertNotNull(sb.hostRoot("fresh", "/workspace/a.txt", forWrite = false))
        sb.uploadCheck("fresh", "/workspace/a.txt")
        assertFalse(dirs().workspace(WorkspaceKey.Conversation("fresh")).exists())
        assertFalse(dirs().work.exists())
    }
}

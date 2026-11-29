package com.ganguydhrubo.aira.cap.sandbox

import androidx.annotation.VisibleForTesting
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.cap.sandbox.RootfsExtractor
import com.ganguydhrubo.aira.core.workspace.SandboxError
import com.ganguydhrubo.aira.core.workspace.SandboxPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

/**
 * Syncs the skill scripts bundled with the app (the manifest + the files the manifest lists) to `files/sandbox/skills/`, which is `/opt/aira/skills` in the sandbox.
 * This directory is writable in the sandbox (PRoot's binding is writable), so every time it is checked against what is actually on disk: it is left alone only if identical to the bundled copy;
 * extra, missing or modified files, or non-ordinary files such as links appearing, are all written as a new copy alongside first and then swapped in as a whole.
 *
 * Parallel tasks: syncing is serialised by [lock]; at the moment the directory is swapped, a script being launched in another task may not find its file and report an error (returned honestly),
 * and an interpreter already running has read the script in, and is unaffected. Before run_bundled_script runs, a byte-for-byte check is done once more ([matches]).
 */
object SkillsSync {
    private val lock = Mutex()
    private val packaged by lazy { GuideCatalog.loadBundled().scriptFiles() }

    /** For real-device tests only: temporarily adds a test skill. Production code does not set it. */
    @VisibleForTesting
    @Volatile var extraForTests: Map<String, ByteArray> = emptyMap()

    val bundled: Map<String, ByteArray> get() = if (extraForTests.isEmpty()) packaged else packaged + extraForTests

    /**
     * Mutually exclusive with install and reset through [SandboxTree] (this step inside install runs inside the permit install holds); [proceed] looks once more after the permit is obtained:
     * if the runtime was reset while waiting for the permit (no longer ready) nothing is written, so a skill directory is not created in a directory that was just emptied.
     */
    suspend fun sync(dirs: SandboxDirs, files: Map<String, ByteArray> = bundled, proceed: () -> Boolean = { true }) = dirs.tree.shared { lock.withLock {
        withContext(Dispatchers.IO) {
            if (!proceed()) return@withContext
            if (onDisk(dirs)?.let(::hashOf) == hashOf(files)) return@withContext
            val staging = File(dirs.root, "skills.new")
            RootfsExtractor.deleteTree(staging)
            staging.mkdirs()
            for ((rel, bytes) in files) {
                // The path comes from the bundled manifest; it is still resolved by the rules, so it cannot write outside the directory
                val f = SandboxPaths.resolveHost(staging, rel) ?: continue
                f.parentFile?.mkdirs()
                f.writeBytes(bytes)
            }
            // The skill directory is writable in the sandbox: deleting the whole tree must go by handle, and a directory swapped for a link midway is not followed into
            dirs.gate.deleteTree(dirs.root, dirs.skills.name)
            check(staging.renameTo(dirs.skills)) { "could not move synced skills into place" }
            // The old version judged by a marker file, no longer used
            File(dirs.root, "skills.sha256").delete()
        }
    } }

    /** [rel] on disk (read through the gate, not following links) is byte-for-byte the same as the bundled [expected]. */
    internal fun matches(dirs: SandboxDirs, rel: String, expected: ByteArray): Boolean = try {
        dirs.gate.openRead(dirs.skills, rel).use { g -> g.size == expected.size.toLong() && g.read(0, expected.size).contentEquals(expected) }
    } catch (e: SandboxError) {
        false
    } catch (e: IOException) {
        false
    }

    /** All files in the directory (relative path -> content); null when there are links, special files, ones too large or unreadable (always treated as a mismatch). Listing the directory is only to find names, and content is read through the gate. */
    private fun onDisk(dirs: SandboxDirs): Map<String, ByteArray>? {
        val base = dirs.skills.toPath()
        if (!Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS)) return null
        val out = HashMap<String, ByteArray>()
        var total = 0L
        return try {
            Files.walk(base).use { paths ->
                for (p in paths) {
                    if (p == base || Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) continue
                    if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) return null
                    val rel = base.relativize(p).joinToString("/")
                    out[rel] = dirs.gate.openRead(dirs.skills, rel).use { g ->
                        total += g.size
                        if (total > MAX_ON_DISK) return null
                        g.read(0, g.size.toInt())
                    }
                }
            }
            out
        } catch (e: SandboxError) {
            null
        } catch (e: IOException) {
            null
        } catch (e: java.io.UncheckedIOException) {
            null
        }
    }

    /** Bundled skill scripts are far smaller than this; a big file stuffed into the sandbox is not read into memory but treated as a mismatch and synced again. */
    private const val MAX_ON_DISK = 64L shl 20

    internal fun hashOf(files: Map<String, ByteArray>): String {
        val md = MessageDigest.getInstance("SHA-256")
        for ((rel, bytes) in files.toSortedMap()) {
            md.update(rel.toByteArray(Charsets.UTF_8)); md.update(0)
            md.update(bytes.size.toString().toByteArray()); md.update(0)
            md.update(bytes)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}

package com.ganguydhrubo.aira.voice.ondevice

import android.os.StatFs
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** The state of one voice pack on the device, which the card on the settings page shows. */
enum class VoicePackStatus {
    NotInstalled,
    Installed,

    /** The current version's directory is there, but files are missing or the sizes do not match; it must be downloaded again. */
    Corrupt,

    /** Only an old version is installed: it can still be used as usual ([VoicePackStore.installedAny]), the card hints that a new version exists, and the user decides whether to update. */
    UpdateAvailable,
}

/**
 * Where voice packs are kept on the device: `<root>/<pack id>/<version>/<file name>`, where root is `filesDir/voice-models` (backups do not include this directory).
 * Downloads and imports first write into `<root>/.staging/<pack id>-<version>/`, and after everything passes [commit] makes it take effect with one rename, and then the old version is deleted;
 * a failure midway only drops staging, and an installed version is not affected.
 *
 * On loading only file sizes are checked and hashes are not recomputed (hundreds of MB would be too slow); hashes are verified when a download or import completes.
 * [freeSpace] can be replaced only for tests, and by default [StatFs] is used to get the free space of the partition root is on.
 *
 * Concurrency: [stagingDir], [commit], [abandon], [delete] and [cleanup] are mutually exclusive within the same process (a process-level lock, however many instances were built),
 * and are all blocking file operations, called on a background thread. The directory given by [stagingDir] is recorded as "in use" until [commit] or [abandon];
 * [cleanup] does not touch a staging in use. When the process is killed the registration is cleared with it, and the next start's [cleanup] cleans the leftovers.
 * So downloads and imports (Task 7) must build, commit or abandon staging through this class, and must not make directories under `.staging` themselves.
 *
 * Deletion does not follow symbolic links: the link itself is deleted, and what the link points to is untouched; things not under root are not deleted either.
 */
class VoicePackStore(
    private val root: File,
    private val freeSpace: (File) -> Long = { StatFs(it.path).availableBytes },
) {
    private val staging get() = File(root, STAGING)

    /** Returns the current version when it is fully installed (every file is there and the sizes match the manifest), otherwise null. */
    fun installed(entry: VoicePackEntry): InstalledVoicePack? {
        val dir = versionDir(entry.id, entry.version)
        return if (complete(entry, dir)) InstalledVoicePack(entry, dir) else null
    }

    /**
     * The usable copy: the current version if it is fully installed; otherwise the newest of the installed old versions.
     * The sizes of old versions are not in the manifest, so only whether the files (by the current manifest's file names) are all there is looked at.
     */
    fun installedAny(entry: VoicePackEntry): InstalledVoicePack? =
        installed(entry) ?: olderVersions(entry).firstOrNull { (_, dir) -> filesPresent(entry, dir) }
            ?.let { (_, dir) -> InstalledVoicePack(entry, dir) }

    fun status(entry: VoicePackEntry): VoicePackStatus = when {
        installed(entry) != null -> VoicePackStatus.Installed
        versionDir(entry.id, entry.version).exists() -> VoicePackStatus.Corrupt
        installedAny(entry) != null -> VoicePackStatus.UpdateAvailable
        else -> VoicePackStatus.NotInstalled
    }

    /** This pack's staging directory for this version, a newly built empty directory every time (leftovers from the last unfinished download are cleaned), registered as in use. */
    fun stagingDir(entry: VoicePackEntry): File = synchronized(lock) {
        val dir = stagingFor(entry)
        deleteInside(dir)
        if (!dir.mkdirs()) throw IOException("cannot create $dir")
        active += dir.canonicalPath
        dir
    }

    /** The path [stagingDir] would give; it only works out the path, building no directory and registering nothing. Used when a download needs to assemble each file's target path in advance. */
    fun stagingPath(entry: VoicePackEntry): File = stagingFor(entry)

    /** Download or import failed or was cancelled: deletes this pack's staging for this version and revokes the in-use registration. */
    fun abandon(entry: VoicePackEntry) = synchronized(lock) {
        val dir = stagingFor(entry)
        active -= dir.canonicalPath
        deleteInside(dir)
    }

    /**
     * Renames the downloaded [stagingDir] to `<id>/<version>/` to take effect, and then deletes the other versions of this pack.
     * When files in staging are incomplete or the sizes are wrong it throws [IOException] and touches nothing; a failed rename also throws [IOException], and the original version is kept.
     *
     * When the same version is downloaded again, the installed copy is first moved to `<id>/<version>.previous`, and deleted after the new one is renamed successfully. It is moved inside the pack directory rather than
     * inside staging: at whatever step the process is killed, the next [cleanup] can find a usable copy (if the new one did not get in, the old one is moved back).
     */
    fun commit(entry: VoicePackEntry, stagingDir: File): InstalledVoicePack = synchronized(lock) {
        if (!complete(entry, stagingDir)) throw IOException("voice pack ${entry.id} staging is incomplete")
        val target = versionDir(entry.id, entry.version)
        target.parentFile?.mkdirs()
        val previous = asideFor(target)
        deleteInside(previous)
        if (target.exists() && !target.renameTo(previous)) throw IOException("cannot move aside $target")
        if (!stagingDir.renameTo(target)) {
            if (previous.exists()) previous.renameTo(target)
            throw IOException("cannot move $stagingDir to $target")
        }
        active -= stagingDir.canonicalPath
        target.parentFile?.listFiles()?.filter { it != target }?.forEach { deleteInside(it) }
        InstalledVoicePack(entry, target)
    }

    /** Deletes all versions of this pack. */
    fun delete(id: String) = synchronized(lock) {
        deleteInside(File(root, safeId(id)))
    }

    /**
     * Called once at app start (background thread): cleans unused staging leftovers, packs no longer in the manifest, and every pack's versions other than "the usable copy".
     * First it moves back the `<version>.previous` left when [commit] was killed midway (if a new one already exists in its place it is not used).
     * When there is no usable copy at all the current version directory is kept (the state shows "damaged", with a hint to download again), and the rest are deleted.
     */
    fun cleanup(catalog: VoicePackCatalog) = synchronized(lock) {
        if (!root.isDirectory) return@synchronized
        staging.listFiles()?.filter { it.canonicalPath !in active }?.forEach { deleteInside(it) }
        if (staging.list()?.isEmpty() == true) staging.delete()
        root.listFiles()?.forEach { idDir ->
            if (idDir.name == STAGING) return@forEach
            val entry = catalog.entry(idDir.name)
            if (entry == null || isLink(idDir) || !idDir.isDirectory) {
                deleteInside(idDir)
                return@forEach
            }
            restoreAside(idDir)
            val keep = installedAny(entry)?.dir ?: versionDir(entry.id, entry.version)
            idDir.listFiles()?.filter { it != keep }?.forEach { deleteInside(it) }
        }
    }

    /** The free bytes of the partition root is on; before downloads and imports at least the pack size plus [SPACE_MARGIN] is required. */
    fun freeBytes(): Long {
        root.mkdirs()
        return freeSpace(root)
    }

    private fun stagingFor(entry: VoicePackEntry) = File(staging, "${safeId(entry.id)}-${entry.version}")

    private fun versionDir(id: String, version: Int) = File(File(root, safeId(id)), version.toString())

    private fun asideFor(target: File) = File(target.parentFile, target.name + ASIDE)

    /** The original place of `<version>.previous` is gone (killed after commit moved the old one away): move it back. */
    private fun restoreAside(idDir: File) {
        idDir.listFiles()?.filter { it.name.endsWith(ASIDE) && !isLink(it) }?.forEach { aside ->
            val target = File(idDir, aside.name.removeSuffix(ASIDE))
            if (!target.exists() && !isLink(target)) aside.renameTo(target)
        }
    }

    /** Version directories older than the current version, newest first. Names that are not pure digits, such as `.previous`, do not count. */
    private fun olderVersions(entry: VoicePackEntry): List<Pair<Int, File>> =
        File(root, safeId(entry.id)).listFiles().orEmpty()
            .mapNotNull { dir -> dir.name.toIntOrNull()?.takeIf { it < entry.version && dir.isDirectory }?.let { it to dir } }
            .sortedByDescending { it.first }

    private fun complete(entry: VoicePackEntry, dir: File): Boolean =
        dir.isDirectory && entry.files.all { f -> File(dir, f.name).let { it.isFile && it.length() == f.size } }

    private fun filesPresent(entry: VoicePackEntry, dir: File): Boolean =
        dir.isDirectory && entry.files.all { File(dir, it.name).isFile }

    private fun isLink(f: File) = Files.isSymbolicLink(f.toPath())

    /**
     * Deletes [f]: if it is a symbolic link only the link itself is deleted; if it is not under root it is not touched; a directory is deleted level by level without following links
     * (`File.deleteRecursively` would follow a link to a directory and delete inside it).
     */
    private fun deleteInside(f: File) {
        val path = f.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        if (Files.isSymbolicLink(path)) {
            Files.deleteIfExists(path)
            return
        }
        val base = root.canonicalPath + File.separator
        if (!f.canonicalPath.startsWith(base)) return
        // walkFileTree does not follow links by default: a link is handed to visitFile as an ordinary entry, and what is deleted is the link itself
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                Files.deleteIfExists(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    /** A pack id used as a directory name: the rule is the same as [VoicePackCatalog.isSafeName], and it also must not have the same name as the staging directory. */
    private fun safeId(id: String): String {
        require(VoicePackCatalog.isSafeName(id) && id != STAGING) { "invalid voice pack id '$id'" }
        return id
    }

    companion object {
        /** The margin by which remaining space must exceed the pack size. */
        const val SPACE_MARGIN = 50L * 1024 * 1024
        private const val STAGING = ".staging"
        private const val ASIDE = ".previous"

        /** Process-level: instances built separately by app start cleanup and by downloads are also mutually exclusive. */
        private val lock = Any()

        /** The in-use staging directories (canonical paths), registered by [stagingDir] and revoked by [commit]/[abandon]. Read and written only inside [lock]. */
        private val active = HashSet<String>()
    }
}

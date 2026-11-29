package com.ganguydhrubo.aira.voice.ondevice

import android.content.Context
import android.net.ConnectivityManager
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.about.ApkIntegrity
import com.ganguydhrubo.aira.about.MirrorSettings
import com.ganguydhrubo.aira.about.UpdateMirrors
import com.ganguydhrubo.aira.core.net.NetProxy
import com.ganguydhrubo.aira.download.DownloadFile
import com.ganguydhrubo.aira.download.DownloadProgress
import com.ganguydhrubo.aira.download.DownloadUrls
import com.ganguydhrubo.aira.download.VerifiedDownload
import com.ganguydhrubo.aira.voice.model.VoiceCatalogStore
import com.ganguydhrubo.aira.voice.model.VoiceModelEnvironment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext

/**
 * Download, manual import and deletion of voice packs, called by the voice pack card on the settings page (it has no UI of its own).
 *
 * - **Only one operation per pack at a time**: download and import are mutually exclusive, a second request is not queued, and `download` returns false and `import` returns [ImportResult.Busy];
 *   [busy] can be given to the UI to judge. Deletion does not count as a second request: it first cancels a running download, waits until the task has completely ended (or until an import in progress finishes), and then deletes.
 * - Both download and import build staging through [VoicePackStore], and after everything passes [VoicePackStore.commit] makes it take effect at once, and then the model is written into the voice catalog
 *   ([VoiceCatalogStore.installVoicePack]). On failure or cancellation [VoicePackStore.abandon] is called and no staging is left; if the commit fails the old version is still used and the catalog is unchanged.
 *   `commit` may also throw when deleting the old version after the new version has taken effect by rename; then [VoicePackStore.installed] is looked at again: if it is installed it counts as success
 *   (the leftover old version is cleaned by `cleanup` at the next start).
 * - Download starts only when the user taps ([download] is not called automatically from anywhere else); it goes through the app proxy and is not bound to Wi-Fi. Before starting the UI first calls [preflight].
 * - Hashing and file reading and writing are all on [io].
 */
class VoicePackInstaller(
    private val catalog: VoicePackCatalog,
    private val store: VoicePackStore,
    private val download: VerifiedDownload,
    private val mirrors: () -> MirrorSettings,
    /** Whether the current network is metered; in the product it is `ConnectivityManager.isActiveNetworkMetered()`. */
    private val metered: () -> Boolean,
    private val voiceCatalog: VoiceCatalogStore,
    private val engines: OnDeviceEngines,
    private val backends: OnDeviceBackends = OnDeviceBackends(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** The result of the check before download; the order is device not supported -> not enough space -> metered, confirmation needed. */
    sealed interface Preflight {
        data object Ready : Preflight
        /** A metered network: first tell the user that [bytes] bytes will be downloaded, and [download] after confirmation. */
        data class ConfirmMetered(val bytes: Long) : Preflight
        data class NoSpace(val needed: Long, val free: Long) : Preflight
        data object UnsupportedDevice : Preflight
    }

    /** One input of an import: one file the user chose (a single model file, or a whole-pack zip). [name] is the display name, and [open] reads from the start each time it is called. */
    data class ImportInput(val name: String, val open: () -> InputStream)

    sealed interface ImportResult {
        data object Installed : ImportResult
        /** The files chosen do not contain these files from the manifest. */
        data class Missing(val files: List<String>) : ImportResult
        /** This file's size or SHA-256 does not match the manifest. */
        data class Mismatch(val file: String) : ImportResult
        /** This pack is being downloaded or imported. */
        data object Busy : ImportResult
        data class NoSpace(val needed: Long, val free: Long) : ImportResult
        data object UnsupportedDevice : ImportResult
        /** Cannot be read (the file cannot be opened, the zip is bad) or cannot be written. */
        data class Failed(val error: Throwable) : ImportResult
    }

    /** One lock per pack: held from the start of a download until the task has completely ended, throughout an import, and during deletion. */
    private val locks = ConcurrentHashMap<String, Mutex>()

    private fun lock(entry: VoicePackEntry) = locks.getOrPut(entry.id) { Mutex() }

    /** This pack has a download or import in progress. */
    fun busy(entry: VoicePackEntry): Boolean = lock(entry).isLocked

    /**
     * The download sources of a file, in order: the user's mirror (when on, in the order the user arranged) + Release address, the official Release address, the upstream fixed-commit address.
     * Each goes through [DownloadUrls.requireTrusted]; one that does not qualify (for example the user filled in a mirror that is not HTTPS) is simply not used.
     */
    fun sources(entry: VoicePackEntry, file: VoicePackFile): List<String> {
        val settings = mirrors()
        val release = catalog.releaseUrl(entry, file)
        val upstream = catalog.upstreamUrl(entry, file)
        val candidates = UpdateMirrors.candidates(release, settings).map { it to release } + (upstream to upstream)
        return candidates.filter { (url, official) ->
            try {
                DownloadUrls.requireTrusted(url, official, settings.mirrors, null)
                true
            } catch (_: IllegalArgumentException) {
                false
            }
        }.map { it.first }.distinct()
    }

    /** "Copy download addresses": the official Release address of each file, one per line. */
    fun downloadUrls(entry: VoicePackEntry): String = entry.files.joinToString("\n") { catalog.releaseUrl(entry, it) }

    fun preflight(entry: VoicePackEntry): Preflight {
        if (!supported(entry)) return Preflight.UnsupportedDevice
        space(entry)?.let { (needed, free) -> return Preflight.NoSpace(needed, free) }
        if (metered()) return Preflight.ConfirmMetered(entry.totalBytes)
        return Preflight.Ready
    }

    /**
     * Starts the download (the user taps "Download", after [preflight]). When this pack already has a download or import in progress it does nothing and returns false;
     * it also returns false when there is no usable source at all. See [progress] for progress.
     *
     * On the calling thread it only takes this pack's lock and works out the addresses (the first time it reads the mirror settings), and does not touch staging: building staging (which deletes leftovers from last time) is done in the download task,
     * on a background thread. The lock is held until the task has completely ended; abandoning staging and releasing the lock hang on the task's own end ([VerifiedDownload.start]'s onEnd),
     * and do not rely on a separately launched coroutine, so nothing is missed even if the scope is cancelled.
     */
    fun download(entry: VoicePackEntry): Boolean {
        val lock = lock(entry)
        if (!lock.tryLock()) return false
        var started = false
        try {
            val sources = entry.files.map { sources(entry, it) }
            if (sources.any { it.isEmpty() }) return false
            val staging = store.stagingPath(entry)
            val files = entry.files.mapIndexed { i, f ->
                DownloadFile(File(staging, f.name), sources[i], verify = { verify(it, f) }, size = f.size)
            }
            started = download.start(
                key(entry), files,
                prepare = {
                    // An empty new directory, registered as in use; only this one locked operation will touch it
                    check(store.stagingDir(entry) == staging) { "unexpected staging dir" }
                },
                onEnd = {
                    // On success the staging has already been renamed away and this step does nothing; on failure or cancellation staging is cleaned and the registration revoked.
                    try {
                        store.abandon(entry)
                    } finally {
                        lock.unlock()
                    }
                },
            ) { install(entry, staging) }
        } finally {
            // Did not start (no source, key taken, start threw): staging has not been built yet, and only the lock is released
            if (!started) lock.unlock()
        }
        return started
    }

    fun progress(entry: VoicePackEntry): StateFlow<DownloadProgress> = download.progress(key(entry))

    /** Cancels the download; staging is cleaned after the task has completely stopped, and then [busy] goes back to false. */
    fun cancel(entry: VoicePackEntry) = download.cancel(key(entry))

    /**
     * Import from files the user chose: [inputs] may be several separate files or a zip (entries may carry one `<pack id>/` directory level), and a mix is fine.
     * File names are matched by manifest name, and the Release attachment name `<pack id>--<file name>` is also recognised; files not in the manifest are ignored.
     * Zip entries are recognised only in two forms, "file name" or "`<pack id>/`file name"; `..`, absolute paths and other subdirectories are all skipped, and what is written is only the manifest file names inside staging.
     * Each file is written up to the manifest size at most, and more than that stops and reports [ImportResult.Mismatch] (guards against zip bombs). It is committed only when all sizes and SHA-256 match.
     */
    suspend fun import(entry: VoicePackEntry, inputs: List<ImportInput>): ImportResult {
        val lock = lock(entry)
        if (!lock.tryLock()) return ImportResult.Busy
        try {
            if (!supported(entry)) return ImportResult.UnsupportedDevice
            return withContext(io) {
                space(entry)?.let { (needed, free) -> return@withContext ImportResult.NoSpace(needed, free) }
                try {
                    val staging = store.stagingDir(entry)
                    importInto(entry, staging, inputs)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Cannot be opened (file gone, no permission), the zip is bad, the entry name encoding is wrong, cannot be written
                    ImportResult.Failed(e)
                } finally {
                    // On success the staging has already been renamed away, and nothing is done here
                    runCatching { store.abandon(entry) }
                }
            }
        } finally {
            lock.unlock()
        }
    }

    /**
     * Deletes this pack: a download in progress is cancelled first and waited until it has completely stopped, and an import in progress is waited until it finishes; then the loaded model is released, files deleted, and it is removed from the voice catalog
     * (when it was the chosen one, voice input goes back to "Automatic"). If deleting files errors it is still removed from the catalog, and the error is thrown outward afterwards.
     */
    suspend fun delete(entry: VoicePackEntry) {
        download.cancel(key(entry))
        val lock = lock(entry)
        lock.lock()
        try {
            download.join(key(entry))
            engines.release(entry.id)
            withContext(io) {
                try {
                    store.abandon(entry)
                    store.delete(entry.id)
                } finally {
                    voiceCatalog.removeVoicePack(entry.id)
                }
            }
        } finally {
            lock.unlock()
        }
    }

    private suspend fun importInto(entry: VoicePackEntry, staging: File, inputs: List<ImportInput>): ImportResult {
        val manifest = entry.files.associateBy { it.name }
        val written = HashSet<String>()
        val mismatched = HashSet<String>()

        /** Writes a stream into the manifest's [file]; one that already has a matching copy is skipped. */
        fun accept(file: VoicePackFile, input: InputStream) {
            if (file.name in written) return
            val target = File(staging, file.name)
            if (copyVerified(input, target, file)) {
                written += file.name
                mismatched -= file.name
            } else {
                target.delete()
                mismatched += file.name
            }
        }

        for (input in inputs) {
            coroutineContext.ensureActive()
            val direct = packFileName(input.name, entry.id, allowDir = false)?.let(manifest::get)
            if (direct != null) {
                input.open().use { accept(direct, it) }
                continue
            }
            if (!isZip(input)) continue
            ZipInputStream(input.open().buffered()).use { zip ->
                while (true) {
                    coroutineContext.ensureActive()
                    val item = zip.nextEntry ?: break
                    if (item.isDirectory) continue
                    val file = packFileName(item.name, entry.id, allowDir = true)?.let(manifest::get) ?: continue
                    accept(file, zip)
                }
            }
        }
        entry.files.firstOrNull { it.name in mismatched }?.let { return ImportResult.Mismatch(it.name) }
        val missing = entry.files.map { it.name }.filter { it !in written }
        if (missing.isNotEmpty()) return ImportResult.Missing(missing)
        install(entry, staging)
        return ImportResult.Installed
    }

    /**
     * Commits staging and writes it into the voice catalog, then releases the models already loaded for this pack (when the version changed the old model is not left in memory, and the new one is loaded on next use).
     * When commit throws and staging is already gone (the rename took effect) and the new version is fully installed, it means the later deletion of the old version erred, and it counts as success;
     * otherwise it is thrown outward, and the old version and catalog are untouched. When the same version is downloaded again and the rename fails, the old copy is moved back to its place, and `installed` is also not empty,
     * so looking only at `installed` is not enough, and whether staging is still there must be looked at.
     */
    private fun install(entry: VoicePackEntry, staging: File) {
        try {
            store.commit(entry, staging)
        } catch (e: IOException) {
            if (staging.exists() || store.installed(entry) == null) throw e
        }
        voiceCatalog.installVoicePack(entry)
        engines.release(entry.id)
    }

    /** The stream's content is written into [target], stopping after at most the manifest size plus one byte; returns true when both size and SHA-256 match. */
    private fun copyVerified(input: InputStream, target: File, file: VoicePackFile): Boolean {
        val sha = MessageDigest.getInstance("SHA-256")
        var total = 0L
        target.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val room = (file.size - total + 1).coerceAtMost(buf.size.toLong()).toInt()
                val n = input.read(buf, 0, room)
                if (n < 0) break
                total += n
                if (total > file.size) return false
                out.write(buf, 0, n)
                sha.update(buf, 0, n)
            }
        }
        return total == file.size && sha.digest().joinToString("") { "%02x".format(it) }.equals(file.sha256, ignoreCase = true)
    }

    private fun isZip(input: ImportInput): Boolean = input.open().use { s ->
        val head = ByteArray(4)
        var read = 0
        while (read < 4) {
            val n = s.read(head, read, 4 - read)
            if (n < 0) break
            read += n
        }
        read == 4 && head.contentEquals(ZIP_MAGIC)
    }

    private fun verify(file: File, manifest: VoicePackFile) = ApkIntegrity.verify(file, manifest.size, "sha256:" + manifest.sha256)

    private fun supported(entry: VoicePackEntry): Boolean =
        backends.find(entry.backend)?.let { it.supports(entry.family) && it.abiSupported() } == true

    /** Returns (needed, available) when space is not enough. */
    private fun space(entry: VoicePackEntry): Pair<Long, Long>? {
        val needed = entry.totalBytes + VoicePackStore.SPACE_MARGIN
        val free = store.freeBytes()
        return if (free < needed) needed to free else null
    }

    companion object {
        private val ZIP_MAGIC = byteArrayOf(0x50, 0x4b, 0x03, 0x04)

        fun key(entry: VoicePackEntry) = "voice-pack:${entry.id}"

        /**
         * Which file name in the manifest the user's name corresponds to: one level of `<pack id>/` directory is removed ([allowDir], only for zip entries) or the Release attachment's
         * `<pack id>--` prefix. Other paths (`..`, absolute paths, deeper directories, backslashes) all return null.
         */
        internal fun packFileName(name: String, id: String, allowDir: Boolean): String? {
            val parts = name.split('/')
            val base = when {
                parts.size == 1 -> parts[0]
                allowDir && parts.size == 2 && parts[0] == id -> parts[1]
                else -> return null
            }
            val plain = base.removePrefix("$id--")
            return plain.takeIf { VoicePackCatalog.isSafeName(it) }
        }

        /**
         * Called at app start, after [VoicePackStore.cleanup] (background thread): registers packs whose files are installed (any version will do) but that have no model in the voice catalog.
         * This happens when the process is killed after the commit made the new version take effect by rename and before writing it into the voice catalog; without this the pack is installed but cannot be chosen. Registered ones are not touched or written.
         */
        fun restoreInstalled(catalog: VoicePackCatalog, store: VoicePackStore, voiceCatalog: VoiceCatalogStore) {
            voiceCatalog.restoreVoicePacks(catalog.packs.filter { store.installedAny(it) != null })
        }

        @Volatile
        private var shared: VoicePackInstaller? = null

        /** The one shared copy in the app (sharing the same [VoicePackStore], manifest and voice catalog with [VoiceModelEnvironment]). */
        fun get(context: Context): VoicePackInstaller = shared ?: synchronized(this) {
            shared ?: create(context.applicationContext).also { shared = it }
        }

        private fun create(context: Context): VoicePackInstaller {
            val env = VoiceModelEnvironment.get(context)
            val app = context as AiraApp
            val connectivity = context.getSystemService(ConnectivityManager::class.java)
            return VoicePackInstaller(
                catalog = env.voicePackCatalog!!(),
                store = env.voicePacks!!,
                // Go through the app proxy (SOCKS included), not bound to Wi-Fi: a download starts only when the user taps
                download = VerifiedDownload(NetProxy.shared.client(OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS))),
                mirrors = app.updateMirrors::snapshot,
                // When network information cannot be obtained it is treated as metered, and it is better to ask once more
                metered = { connectivity?.isActiveNetworkMetered ?: true },
                voiceCatalog = env.catalog,
                engines = OnDeviceEngines.shared,
            )
        }
    }
}

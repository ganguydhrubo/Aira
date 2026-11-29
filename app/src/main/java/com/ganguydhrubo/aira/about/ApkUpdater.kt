package com.ganguydhrubo.aira.about

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Network
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import com.ganguydhrubo.aira.core.net.NetProxy
import okhttp3.OkHttpClient
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class DownloadPhase { Idle, Downloading, Paused, Ready, Failed }

data class ApkDownloadState(
    val phase: DownloadPhase = DownloadPhase.Idle,
    val bytes: Long = 0,
    val total: Long = -1,
) {
    val percent: Int? get() = if (total > 0) ((bytes.toDouble() / total) * 100).toInt().coerceIn(0, 100) else null
}

/**
 * Manual direct downloads are handed to the system; the task id is saved so the download can still be queried, cancelled or installed after a process restart. Methods are called on the IO thread.
 * The file lives in this app's private external directory (other apps cannot read or write it), only one at a time; it is cleared on version change, deletion and after install.
 * Automatic downloads and manual downloads through a proxy are run by Aira inside its own process, so they can bind to Wi-Fi or use the app proxy ([ProxiedApkDownload]).
 */
class ApkUpdater(
    private val context: Context,
    private val net: NetProxy = NetProxy.shared,
    /** The current mirror settings; read once when the download starts, so changing the switch or order mid-download does not affect this one. */
    private val mirrorSettings: () -> MirrorSettings = { MirrorSettings.OFF },
) {
    private val manager = context.getSystemService(DownloadManager::class.java)
    private val prefs = context.getSharedPreferences("apk-update", Context.MODE_PRIVATE)
    private val directory: File get() = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        ?: error("external files unavailable"), "updates")
    private val file: File? get() = prefs.getString("file", null)?.let { File(directory, it) }
    /** This one is downloaded by Aira itself. */
    private val viaApp: Boolean get() = prefs.getBoolean("viaApp", false)

    @Synchronized
    fun state(release: ReleaseInfo): ApkDownloadState =
        if (prefs.getString("url", null) != release.apkUrl) ApkDownloadState() else recorded()

    /** The current state of the recorded download task; a task the system cannot find counts as failed. */
    private fun recorded(): ApkDownloadState {
        if (viaApp) return file?.let(proxied::state) ?: ApkDownloadState(DownloadPhase.Failed)
        val id = prefs.getLong("id", -1)
        manager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
            if (cursor.moveToFirst()) {
                fun number(column: String) = cursor.getLong(cursor.getColumnIndexOrThrow(column))
                val phase = when (number(DownloadManager.COLUMN_STATUS).toInt()) {
                    DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING -> DownloadPhase.Downloading
                    DownloadManager.STATUS_PAUSED -> DownloadPhase.Paused
                    DownloadManager.STATUS_SUCCESSFUL -> if (file?.isFile == true) DownloadPhase.Ready else DownloadPhase.Failed
                    else -> DownloadPhase.Failed
                }
                return ApkDownloadState(phase, number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR), number(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            }
        }
        return ApkDownloadState(DownloadPhase.Failed)
    }

    @Synchronized
    /** Automatic downloads are given the current Wi-Fi; manual downloads keep the system default network. */
    fun download(release: ReleaseInfo, wifi: Network? = null) {
        val official = requireNotNull(release.apkUrl)
        ApkIntegrity.requireOfficialUrl(official)
        val settings = mirrorSettings()
        val sources = UpdateMirrors.candidates(official, settings)
        sources.forEach { ApkIntegrity.requireTrustedDownloadUrl(it, official, settings.mirrors) }
        val proxy = net.proxyFor(Uri.parse(official).host.orEmpty())
        // The download's "identity" is always the official address: if the mirror switch or order changes, an already downloaded copy of the same package need not be downloaded again.
        // "Paused" does not count as in progress: the system downloader sometimes sticks on paused and does not resume, so tapping download again cancels and restarts, giving the user a manual way to continue.
        if (prefs.getString("url", null) == official && state(release).phase in
            listOf(DownloadPhase.Downloading, DownloadPhase.Ready)) return
        cancel()
        val folder = directory
        check(folder.mkdirs() || folder.isDirectory)
        // Old files left over when the process was killed or the record was lost are also cleared, so the directory keeps only this one.
        folder.listFiles()?.forEach { it.delete() }
        // The background cleanup of remove may run later than the next download, so the old task's file name must not be reused.
        val target = File(folder, "update-${UUID.randomUUID()}.apk")
        // There may be more than one mirror and they must be tried one by one within one task; the system downloader cannot do that, so when mirrors are on Aira downloads it itself.
        if (wifi != null || proxy != null || sources.size > 1) {
            check(prefs.edit().putBoolean("viaApp", true).putString("url", official).putString("file", target.name).commit()) { "could not save download" }
            proxied.start(sources, target, wifi) {
                verifyApk(it, release)
            }
            return
        }
        val url = official
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle("Aira ${release.version}")
            .setMimeType("application/vnd.android.package-archive")
            // Show a notification only while downloading: tapping a completed-download notification would bypass the verification below and open the package directly, so none is kept.
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationUri(Uri.fromFile(target))
        val id = manager.enqueue(request)
        if (!prefs.edit().putLong("id", id).putString("url", url).putString("file", target.name).commit()) {
            manager.remove(id)
            error("could not save download")
        }
    }

    @Synchronized
    fun cancel() {
        if (viaApp) proxied.cancel()
        val id = prefs.getLong("id", -1)
        if (id != -1L) manager.remove(id)
        val target = file
        check(target == null || !target.exists() || target.delete())
        check(prefs.edit().clear().commit())
    }

    /** Once installed (or a newer version is installed), the downloaded package is useless: clear it at startup. Ones downloading, paused or failed are left for the About page to handle. */
    @Synchronized
    fun dropInstalled() {
        val target = file ?: return
        if (recorded().phase != DownloadPhase.Ready) return
        val archive = archiveInfo(target, 0)
        if (archive != null && archive.longVersionCode > installedInfo(0).longVersionCode) return
        cancel()
    }

    /**
     * Accepts only a complete asset that is this app, a higher version and the same signature; if it fails, the file is deleted and [ApkRejected] is thrown.
     * The system installer will still verify the signature later and ask the user to confirm.
     */
    @Synchronized
    fun installIntent(release: ReleaseInfo): Intent {
        check(state(release).phase == DownloadPhase.Ready)
        ApkIntegrity.requireOfficialUrl(requireNotNull(release.apkUrl))
        val target = requireNotNull(file)
        try {
            verifyApk(target, release)
        } catch (e: ApkRejected) {
            cancel()
            throw e
        }
        val uri = if (viaApp) FileProvider.getUriForFile(context, "${context.packageName}.updatefiles", target)
            else manager.getUriForDownloadedFile(prefs.getLong("id", -1)) ?: error("missing APK")
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun verifyApk(target: File, release: ReleaseInfo) {
        ApkIntegrity.verify(target, release.apkSize, release.apkDigest)
        val archive = archiveInfo(target, SIGNING_FLAGS) ?: throw ApkRejected(ApkRejected.Reason.Corrupt)
        val installed = installedInfo(SIGNING_FLAGS)
        if (archive.packageName != context.packageName || archive.longVersionCode <= installed.longVersionCode) {
            throw ApkRejected(ApkRejected.Reason.NotNewer)
        }
        ApkIntegrity.requireReleaseVersion(archive.versionName, release.version)
        ApkIntegrity.requireSameSigner(installed.signers(), archive.signers(), archive.signerHistory())
    }

    @Suppress("DEPRECATION")
    private fun archiveInfo(target: File, flags: Int): PackageInfo? =
        context.packageManager.getPackageArchiveInfo(target.path, flags)

    @Suppress("DEPRECATION")
    private fun installedInfo(flags: Int): PackageInfo = context.packageManager.getPackageInfo(context.packageName, flags)

    /** The current signing certificate; some systems do not give signingInfo when reading a package, so fall back to the old signatures field. */
    @Suppress("DEPRECATION")
    private fun PackageInfo.signers(): Set<String> =
        (signingInfo?.apkContentsSigners ?: signatures).orEmpty().map { ApkIntegrity.sha256(it.toByteArray()) }.toSet()

    /** A package with rotated signing carries the history certificates; with several signers there is no history. */
    private fun PackageInfo.signerHistory(): Set<String> {
        val info = signingInfo ?: return emptySet()
        if (info.hasMultipleSigners()) return emptySet()
        return info.signingCertificateHistory.orEmpty().map { ApkIntegrity.sha256(it.toByteArray()) }.toSet()
    }

    private companion object {
        /** Only one update is downloaded at a time within the process. */
        val proxied by lazy {
            ProxiedApkDownload(NetProxy.shared.client(OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS)))
        }

        @Suppress("DEPRECATION")
        const val SIGNING_FLAGS = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
    }
}

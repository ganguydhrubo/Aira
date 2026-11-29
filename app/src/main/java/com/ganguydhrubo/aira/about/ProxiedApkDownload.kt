package com.ganguydhrubo.aira.about

import android.net.Network
import com.ganguydhrubo.aira.download.DownloadFile
import com.ganguydhrubo.aira.download.VerifiedDownload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import javax.net.SocketFactory

/**
 * In-app update download, used for automatic downloads bound to Wi-Fi and manual downloads that use the app proxy.
 * A thin wrapper over [VerifiedDownload] with one fixed task key: it writes to `<target>.part` first, and renames to the target file once complete,
 * so "the target file exists" means the download is done. There is only one in the process (one download at a time, `start` cancels the previous one);
 * a download not finished when the process is killed counts as failed, and the user can simply retry. Other downloads such as voice packs use other keys and do not cancel each other.
 */
class ProxiedApkDownload(
    private val http: OkHttpClient,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val downloads = VerifiedDownload(http, scope)
    @Volatile private var target: File? = null

    /**
     * Download in the order of [sources], switching to the next one when one fails; each source's download is first passed through [verify] (size, digest),
     * and failing it also counts as that source failing. If all fail, no target file is left in the process, the state goes back to Failed, and the user can retry.
     */
    @Synchronized
    fun start(
        sources: List<String>,
        file: File,
        wifi: Network? = null,
        verify: (File) -> Unit = {},
    ) {
        require(sources.isNotEmpty()) { "no download source" }
        cancel()
        target = file
        // Use Wi-Fi's own DNS and socket; after it disconnects, connections fail and do not switch to mobile data to continue downloading.
        val client = wifi?.let { network ->
            wifiBoundClient(http, network.socketFactory, object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = network.getAllByName(hostname).toList()
            })
        }
        // The update package is always downloaded again: the earlier approach overwrote or deleted a file of the same name, unlike voice packs, which skip ones already verified.
        file.delete()
        downloads.start(KEY, listOf(DownloadFile(file, sources, verify)), client)
    }

    /** The state of [file] for this copy: downloading, done, or failed (not downloading and no complete file). */
    @Synchronized
    fun state(file: File): ApkDownloadState {
        val progress = downloads.progress(KEY).value
        return when {
            progress.phase == DownloadPhase.Downloading && target == file ->
                ApkDownloadState(DownloadPhase.Downloading, progress.doneBytes, progress.totalBytes)
            file.isFile -> ApkDownloadState(DownloadPhase.Ready, file.length(), file.length())
            else -> ApkDownloadState(DownloadPhase.Failed)
        }
    }

    @Synchronized
    fun cancel() {
        // Also cut the connection, without waiting for this chunk to finish reading
        downloads.cancel(KEY)
        target?.let { File(it.path + PART).delete() }
    }

    companion object {
        private const val PART = ".part"
        private const val KEY = "app-update"

        /** Pick the proxy by target on every route (including redirects), and forbid SOCKS from bypassing the Wi-Fi socket factory. */
        internal fun wifiBoundClient(http: OkHttpClient, sockets: SocketFactory, dns: Dns): OkHttpClient {
            val delegate = http.proxySelector
            val selector = object : ProxySelector() {
                override fun select(uri: URI): List<Proxy> {
                    val proxies = http.proxy?.let { listOf(it) } ?: delegate.select(uri)
                    if (proxies.any { it.type() == Proxy.Type.SOCKS }) {
                        // IOException is retried by OkHttp during route selection, so fail without retrying.
                        throw IllegalStateException("SOCKS proxy cannot be bound to Wi-Fi")
                    }
                    return proxies
                }

                override fun connectFailed(uri: URI, address: SocketAddress, error: IOException) {
                    delegate.connectFailed(uri, address, error)
                }
            }
            return http.newBuilder().proxy(null).proxySelector(selector).socketFactory(sockets).dns(dns)
                .connectionPool(ConnectionPool()).build()
        }

        /** Download [url] to [file]: report progress as it goes (downloaded, total; -1 if the total is unknown); throw if not 2xx or not fully downloaded, leaving no target file. */
        suspend fun fetch(http: OkHttpClient, url: String, file: File, onCall: (Call) -> Unit = {}, progress: (Long, Long) -> Unit) =
            VerifiedDownload.fetch(http, url, file, onCall, progress)
    }
}

package com.ganguydhrubo.aira.core.device.adb

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** The wireless debugging port connected last time (app private storage). */
interface PortCache {
    fun load(): Int?
    fun save(port: Int)
}

/**
 * How many candidates each source gave in one search for the connection port (not including the ports themselves, for diagnostics).
 * When [scanned] is true this device was scanned: [scanOpen] ports are open, [scanAdb] of them look like adbd; [manual] is the port the user filled in this time.
 */
data class ConnectCandidates(
    val property: Int,
    val mdns: Int,
    val cache: Int,
    val connected: Boolean,
    val scanned: Boolean = false,
    val scanOpen: Int = 0,
    val scanAdb: Int = 0,
    val manual: Boolean = false,
)

/**
 * Finds the connection port of this device's wireless debugging and connects. Tries in order and stops at the first that connects: the port connected last time, the system property (used only if readable), each one mDNS found,
 * scanning this device's ports ([scan], only when all the above failed), and the port the user filled in on the guide page ([manual]).
 * mDNS alone is not enough: adbd registers the service only once when wireless debugging is turned on, and the registration is lost after the mDNS daemon restarts, and some networks block multicast;
 * mDNS may also find old ports that are no longer valid, so as many as it finds are tried. A cached port that is no longer valid is refused very fast, so it goes first.
 * When the user filled in a port, scanning is skipped (the port was asked for because scanning found nothing), and that port is tried directly.
 * Being refused over TLS (UNAUTHORIZED, TLS_FAILED) does not always mean the key is wrong: some systems let another service take the first TLS handshake on the same port,
 * refusing every certificate, and the next connection then reaches adbd. So the same port is tried once more after [tlsRetryDelayMs], and if that still fails the other candidates are tried;
 * only when all were tried without connecting and some port refused us like this is UNAUTHORIZED reported (pair again). Even when a port refused us the device's ports are still scanned (skipping those already tried):
 * what the cache, property and mDNS gave may be old ports, with some service still answering but not accepting the current key, while adbd has moved to another port.
 * Scanning has a time limit, and UNAUTHORIZED is reported only when nothing else is found.
 */
class AdbConnectPort(
    private val property: () -> Int?,
    private val finder: AdbServiceFinder,
    private val cache: PortCache,
    private val mdnsTimeoutMs: Long = 3_000,
    /** Reports once per connection end (connected or failed) how many candidates each source had. */
    private val report: (ConnectCandidates) -> Unit = {},
    private val scan: LocalPortScan? = null,
    /** The port the user filled in this time; null if none. */
    private val manual: () -> Int? = { null },
    /** Reports once when scanning this device's ports starts and ends (the UI shows "searching on this device..."). */
    private val scanning: (Boolean) -> Unit = {},
    private val localHost: String = LOCALHOST,
    private val tlsRetryDelayMs: Long = 300,
) {
    /** Tries the candidates one by one with [open] and returns the first that connects; when none connects it throws the UNAUTHORIZED of a port that refused us, otherwise it throws the last error. */
    suspend fun <T> connect(open: (host: String, port: Int) -> T): T {
        val tried = HashSet<AdbEndpoint>()
        val triedPorts = HashSet<Int>()
        var last: AdbConnectionException? = null
        var rejected: AdbConnectionException? = null
        val manualPort = manual()?.takeIf { it in 1..65535 }
        var scanResult: ScanResult? = null
        fun local(vararg ports: Int?) = ports.filterNotNull().map { AdbEndpoint(localHost, it) }
        val sources: List<suspend () -> List<AdbEndpoint>> = listOf(
            { local(cache.load()) },
            { local(property()) },
            { finder.findPorts(AdbServiceTypes.CONNECT, mdnsTimeoutMs).map { AdbEndpoint(localHost, it) } },
            {
                if (scan == null || manualPort != null) emptyList() else {
                    scanning(true)
                    try {
                        scan.scan(triedPorts).also { scanResult = it }.endpoints
                    } finally {
                        scanning(false)
                    }
                }
            },
            { local(manualPort) },
        )
        val counts = IntArray(sources.size)
        var connected = false
        try {
            for ((i, source) in sources.withIndex()) {
                // A source that cannot be read (property blocked, mDNS cannot start) counts as none, not a failure
                val endpoints = try {
                    source()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
                counts[i] = endpoints.size
                for (ep in endpoints) {
                    if (ep.port !in 1..65535 || !tried.add(ep)) continue
                    triedPorts += ep.port
                    var retried = false
                    while (true) {
                        try {
                            return open(ep.host, ep.port).also { cache.save(ep.port); connected = true }
                        } catch (e: AdbConnectionException) {
                            // An address policy failure does not mean this port is temporarily unavailable: it must not switch port and go on, still less retry automatically later.
                            if (e.reason == AdbConnectionException.Reason.NOT_LOCAL) throw e
                            val tls = e.reason == AdbConnectionException.Reason.UNAUTHORIZED ||
                                e.reason == AdbConnectionException.Reason.TLS_FAILED
                            if (tls && !retried) {
                                retried = true
                                delay(tlsRetryDelayMs)
                                continue
                            }
                            if (e.reason == AdbConnectionException.Reason.UNAUTHORIZED) rejected = e
                            last = e
                            break
                        }
                    }
                }
            }
            throw rejected ?: last ?: AdbConnectionException(AdbConnectionException.Reason.CONNECT_FAILED, "no wireless debugging port found")
        } finally {
            val s = scanResult
            report(
                ConnectCandidates(
                    property = counts[1], mdns = counts[2], cache = counts[0], connected = connected,
                    scanned = s != null, scanOpen = s?.open ?: 0, scanAdb = s?.adb ?: 0, manual = manualPort != null,
                ),
            )
        }
    }

    companion object {
        const val LOCALHOST = "127.0.0.1"
    }
}

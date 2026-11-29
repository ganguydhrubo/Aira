package com.ganguydhrubo.aira.core.remote

import com.ganguydhrubo.aira.core.device.DeviceAccess
import java.net.InetAddress
import java.net.InetSocketAddress

/** The little activity shown on the settings page: how many clients connected recently, and when the last request was. */
data class RemoteActivity(val recentClients: Int = 0, val lastRequestAtMs: Long? = null)

/**
 * The combined entry of the computer connection: shared HTTP listening and authentication, with the ordinary task API and MCP attached side by side to the same [RemoteTaskService].
 * It listens only on [port]; when [allowAllInterfaces] is false it binds only the local loopback 127.0.0.1 (the computer connection over USB, tests), and when true it binds all network interfaces,
 * but accepts only connections whose two ends are both private addresses (LAN, private mesh), and a connection from the public network is dropped on the spot.
 * [token] is accepted on connections from anywhere; [loopbackToken] is accepted only on connections from the local loopback (a computer coming in through `adb forward` arrives as loopback).
 */
class RemoteHost(
    tasks: RemoteTasks,
    private val token: () -> String?,
    private val port: Int,
    private val allowAllInterfaces: Boolean,
    serverVersion: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onError: (Throwable) -> Unit = {},
    loopbackToken: () -> String? = { null },
    device: DeviceAccess? = null,
    history: RemoteHistory? = null,
    records: RunExportSource? = null,
    private val endpoints: RemoteEndpoints = RemoteEndpoints(tasks, serverVersion, clock, device, history, records),
) {
    private val access = RemoteAccess(token, clock, loopbackToken = loopbackToken)
    val activity get() = endpoints.activity
    private var server: MiniHttpServer? = null

    val boundPort: Int get() = server?.port ?: -1

    fun handle(req: HttpRequest): HttpResponse = access.handle(req, endpoints::handle)

    /** Start listening; throws an exception if binding fails (the port is taken and so on). */
    fun start() {
        val s = MiniHttpServer(bindAddress(allowAllInterfaces, port), ::handle, accept = { local, remote ->
            RemoteAccess.privateAddress(local) && RemoteAccess.privateAddress(remote)
        }, onError = onError)
        s.start()
        server = s
    }

    fun stop() {
        server?.stop()
        server = null
    }

    companion object {
        const val RECENT_MS = 10 * 60_000L

        /**
         * The address to listen on: all interfaces, or only the IPv4 loopback 127.0.0.1. The loopback is hard-coded to IPv4: on Android `InetAddress.getLoopbackAddress()` may give ::1,
         * while `adb forward` connects to 127.0.0.1.
         */
        fun bindAddress(allowAllInterfaces: Boolean, port: Int): InetSocketAddress =
            if (allowAllInterfaces) InetSocketAddress(port) else InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port)
    }
}

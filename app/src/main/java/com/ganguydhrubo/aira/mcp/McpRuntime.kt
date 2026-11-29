package com.ganguydhrubo.aira.mcp

import com.ganguydhrubo.aira.core.mcp.McpRpc
import android.content.Context
import android.content.Intent
import android.util.Log
import com.ganguydhrubo.aira.BuildConfig
import com.ganguydhrubo.aira.core.remote.RemoteAccess
import com.ganguydhrubo.aira.core.remote.RemoteActivity
import com.ganguydhrubo.aira.core.remote.RemoteHost
import com.ganguydhrubo.aira.core.remote.RemoteEndpoints
import com.ganguydhrubo.aira.core.remote.RelayClient
import com.ganguydhrubo.aira.core.remote.RelayGateway
import com.ganguydhrubo.aira.settings.RelaySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.ganguydhrubo.aira.core.mcp.McpUsb
import com.ganguydhrubo.aira.core.device.shell.HelperHandoff
import com.ganguydhrubo.aira.device.AndroidDeviceAccess
import com.ganguydhrubo.aira.core.remote.RemoteTasks
import com.ganguydhrubo.aira.core.remote.RunExportSource
import com.ganguydhrubo.aira.record.RunStore
import com.ganguydhrubo.aira.task.RemoteRunExport
import com.ganguydhrubo.aira.task.RemoteTaskHub
import com.ganguydhrubo.aira.settings.McpSettings
import com.ganguydhrubo.aira.settings.McpUsbSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

/** How the computer connection looks right now: off, which port it is listening on, or failed to open (port taken and so on). */
sealed interface McpServerState {
    data object Off : McpServerState
    data class Listening(val port: Int) : McpServerState
    data class Failed(val message: String) : McpServerState
}

/**
 * The switches and service of the computer connection (MCP): one per process. For the listening scope of the LAN kind ([settings]) and the USB kind ([usb]) see [McpModes],
 * and the remote gateway ([relaySettings]) uses an independent outbound channel. When any one is on, the [McpService] foreground service is started,
 * and each one's own switch decides local listening and the outbound connection; when all are off it stops. Tasks of the three ways share [tasks] and the same protocol entry.
 */
class McpRuntime(
    private val context: Context, val settings: McpSettings, val usb: McpUsbSettings, private val tasks: RemoteTasks,
    val device: AndroidDeviceAccess,
    val relaySettings: RelaySettings,
    private val history: com.ganguydhrubo.aira.core.remote.RemoteHistory? = null,
    calls: com.ganguydhrubo.aira.core.calls.PhoneCallPort? = null,
    companion: com.ganguydhrubo.aira.core.remote.RemoteCompanion? = null,
) {
    private val _state = MutableStateFlow<McpServerState>(McpServerState.Off)
    val state: StateFlow<McpServerState> = _state.asStateFlow()
    @Volatile private var host: RemoteHost? = null
    private var hostListen = McpModes.Listen.Off
    private val records: RunExportSource? = (tasks as? RemoteTaskHub)?.let { hub -> RemoteRunExport(hub) { RunStore(context) } }
    private val endpoints = RemoteEndpoints(tasks, BuildConfig.VERSION_NAME, device = device.access, history = history, records = records, calls = calls, companion = companion,
        paused = com.ganguydhrubo.aira.settings.AiraPause.get(context))
    private val relayAccess = RemoteAccess(token = { if (relaySettings.config.value.enabled) settings.token() else null })
    // Requests coming through the gateway can see screen capabilities only when "Allow waking and unlocking through the gateway" is turned on separately; the permission for remote screen-on and unlock on the phone must still be on as well.
    private val relay = RelayClient(CoroutineScope(SupervisorJob() + Dispatchers.IO), { req ->
        relayAccess.handle(req) { endpoints.handle(it, deviceAccess = relaySettings.config.value.deviceAccess, historyAccess = false) }
    })
    private val relayNetwork = RelayNetwork(context, relay::networkChanged)
    val relayState get() = relay.state
    private val active get() = listen() != McpModes.Listen.Off || relaySettings.config.value.enabled

    /** The clients that connected recently and the last request; empty when not listening. */
    val activity: RemoteActivity get() = if (active) endpoints.activity.value else RemoteActivity()

    /** Pairing saves only credentials, and the user must separately turn on remote access. */
    suspend fun pairRelay(gateway: String, code: String) {
        check(!relaySettings.config.value.paired) { "Unpair the previous gateway first" }
        val remote = RelayGateway(RelayGateway.parse(gateway), RelayGateway.http())
        val paired = remote.pair(code)
        try { relaySettings.save(paired) }
        catch (e: Exception) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { runCatching { remote.unpair(paired.deviceToken) } }
            throw e
        }
    }

    fun setRelayDeviceAccess(on: Boolean) = relaySettings.setDeviceAccess(on)

    fun setRelayEnabled(on: Boolean) {
        if (!on) { relayNetwork.stop(); relay.stop() }
        try { relaySettings.setEnabled(on) } finally { if (!on) apply() }
        if (on) apply()
    }

    suspend fun unpairRelay() {
        setRelayEnabled(false)
        relaySettings.pairing()?.let { RelayGateway(RelayGateway.parse(it.gateway), RelayGateway.http()).unpair(it.deviceToken) }
        relaySettings.clear()
    }

    fun listen(): McpModes.Listen = McpModes.listen(settings.enabled.value, usb.enabled.value)

    /** The switch of the LAN kind on the settings page. */
    fun setEnabled(on: Boolean) {
        settings.setEnabled(on)
        apply()
    }

    /** The switch of the USB kind on the settings page (the computer turning it on/off through adb goes through the action of [McpService], the same set). */
    fun setUsbEnabled(on: Boolean) {
        if (on) usb.enable() else usb.disable()
        apply()
    }

    /** Change the listening port: save it and rewrite the script run on the computer by the new port; if any connection is on, restart the service to rebind on the new port and resend the connection info. */
    fun setPort(port: Int) {
        settings.setPort(port)
        writeUsbScript()
        apply()
    }

    /** A switch changed: if any one is still on, make the service listen again by the new switches; if all are off, stop the service. */
    private fun apply() {
        if (active) ensureRunning() else {
            context.stopService(Intent(context, McpService::class.java))
            _state.value = McpServerState.Off
        }
    }

    /**
     * If any one is on, bring the service up (if it is already running, have it re-check against the switches). Starting a foreground service from the background may be refused by the system, in which case it is recorded as not opened,
     * and it is started again the next time Aira's UI is opened.
     */
    fun ensureRunning() {
        if (!active || com.ganguydhrubo.aira.settings.FeatureFlags.get(context).quitRequested()) return
        runCatching { context.startForegroundService(Intent(context, McpService::class.java)) }
            .onFailure { e ->
                Log.w(TAG, "could not start computer access service", e)
                _state.value = McpServerState.Failed(e.message ?: e::class.simpleName.orEmpty())
            }
    }

    /**
     * Called by [McpService]: sync the local listener and the remote channel. When the listening scope has not changed the service is reused, and when USB is on the connection info is published.
     * Returns false when neither the local listener nor the remote channel is enabled or could be started.
     */
    @Synchronized internal fun sync(): Boolean {
        if (com.ganguydhrubo.aira.settings.FeatureFlags.get(context).quitRequested()) return false
        val want = listen()
        // When the port changes it must also be rebound (RemoteHost binds the exact port, and boundPort is the port actually listened on)
        if (host != null && (hostListen != want || host!!.boundPort != settings.port)) stopListener()
        if (want == McpModes.Listen.Off) _state.value = McpServerState.Off
        val ok = want != McpModes.Listen.Off && (host != null || startServer(want))
        if (ok && usb.enabled.value) runCatching { usb.publish(host!!.boundPort) }.onFailure { Log.w(TAG, "cannot write USB connection info", it) }
        else usb.unpublish()
        val remoteOn = relaySettings.config.value.enabled
        if (remoteOn) {
            val pairing = relaySettings.pairing()
            if (pairing != null) { relayNetwork.start(); relay.start(pairing) }
            else { relayNetwork.stop(); relay.stop(); relaySettings.setEnabled(false) }
        } else { relayNetwork.stop(); relay.stop() }
        return ok || remoteOn && relaySettings.config.value.enabled
    }

    private fun startServer(want: McpModes.Listen): Boolean {
        val network = want == McpModes.Listen.PrivateNetworks
        val h = RemoteHost(tasks, { if (settings.enabled.value) settings.token() else null }, settings.port, allowAllInterfaces = network,
            serverVersion = BuildConfig.VERSION_NAME, onError = { Log.w(TAG, "computer access server error", it) },
            loopbackToken = usb::token, device = device.access, endpoints = endpoints)
        return try {
            h.start()
            host = h
            hostListen = want
            _state.value = McpServerState.Listening(h.boundPort)
            true
        } catch (e: Exception) {
            Log.w(TAG, "could not listen on port ${settings.port}", e)
            _state.value = McpServerState.Failed(e.message ?: e::class.simpleName.orEmpty())
            false
        }
    }

    @Synchronized internal fun stopServer() {
        relayNetwork.stop()
        relay.stop()
        stopListener()
    }

    private fun stopListener() {
        host?.stop()
        host = null
        hostListen = McpModes.Listen.Off
        if (_state.value is McpServerState.Listening) _state.value = McpServerState.Off
    }

    /** The "connect over USB" script run on the computer: carries no secrets, written once when the App starts (skipped if external storage is unavailable). */
    fun writeUsbScript() {
        val dir = context.getExternalFilesDir(null) ?: return
        val f = File(dir, McpUsb.SCRIPT)
        val text = McpUsb.script(
            scriptPath = shortPath(f.absolutePath),
            helperScript = File(dir, HelperHandoff.USB_SCRIPT).absolutePath,
            infoPath = File(dir, McpUsb.INFO_FILE).absolutePath,
            component = "${context.packageName}/${McpService::class.java.name}",
            onAction = McpModes.ACTION_USB_ON, offAction = McpModes.ACTION_USB_OFF, port = settings.port,
        )
        if (runCatching { f.readText() }.getOrNull() == text) return
        val tmp = File(dir, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) {
            f.delete()
            check(tmp.renameTo(f)) { "rename failed" }
        }
    }

    /** The command to run on the computer (this is what the settings page shows). */
    fun usbCommand(): String {
        val path = context.getExternalFilesDir(null)?.let { File(it, McpUsb.SCRIPT).absolutePath }
            ?: "/storage/emulated/0/Android/data/${context.packageName}/files/${McpUsb.SCRIPT}"
        return "adb shell sh " + shortPath(path)
    }

    /** Replace the token: the old one is invalid on the spot. */
    fun regenerateToken(): String = settings.regenerate()

    companion object {
        private const val TAG = "AiraMcp"

        /** The primary user's external storage is also called /sdcard in the shell; the command shown to people uses the short form (the same as the "start from computer" script). */
        private fun shortPath(path: String) = HelperHandoff.usbCommand(path).removePrefix("adb shell sh ")

        /** The address the computer can connect to: the LAN and private-mesh IPv4 addresses of the network interfaces that are up. */
        fun addresses(): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress && RemoteAccess.privateAddress(it) }
                .mapNotNull { it.hostAddress }
                .distinct()
        }.getOrDefault(emptyList())

        fun url(address: String, port: Int) = "http://$address:$port${McpRpc.PATH}"

        /** A configuration snippet for the MCP client on the computer: the address plus the Authorization header. */
        fun clientConfig(url: String, token: String): String = """
            {
              "mcpServers": {
                "aira": {
                  "type": "http",
                  "url": "$url",
                  "headers": { "Authorization": "Bearer $token" }
                }
              }
            }
        """.trimIndent()
    }
}

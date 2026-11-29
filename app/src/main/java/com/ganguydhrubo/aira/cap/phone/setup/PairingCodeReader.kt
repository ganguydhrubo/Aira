package com.ganguydhrubo.aira.cap.phone.setup

import android.content.Context
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.ganguydhrubo.aira.cap.phone.a11y.ScreenAccessibility
import com.ganguydhrubo.aira.cap.phone.a11y.SystemPickers
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellControl
import com.ganguydhrubo.aira.core.device.shell.PairingDiscovery
import com.ganguydhrubo.aira.core.device.shell.PairingScreen
import com.ganguydhrubo.aira.core.device.shell.PhoneSetupFlow
import com.ganguydhrubo.aira.core.device.shell.PairingScreenReading
import com.ganguydhrubo.aira.settings.AiraPause
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * During pairing, uses Aira's accessibility service to read the pairing code on the system pairing window, and pairs directly when it is read, so the user need not enter it in the notification.
 * Runs only while [PairingCoordinator] is open, looks only at system settings windows, and the code read is not written to logs.
 * When accessibility is not on it does nothing, and pairing goes through the notification as usual.
 */
internal object PairingCodeReader {
    /** Window content often appears in several refreshes; wait for it to settle and then read. */
    private const val SETTLE_MS = 300L
    private const val MAX_NODES = 400
    private const val TAG = "AiraPairing"

    suspend fun run(context: Context, control: BuiltinShellControl, coordinator: PairingCoordinator) {
        val settings = SystemPickers.settingsPackage(context.packageManager) ?: run {
            Log.w(TAG, "no system settings app found; not reading the code")
            return
        }
        val tried = mutableSetOf<String>()
        var last: String? = null
        ScreenAccessibility.instance.collectLatest { service ->
            if (service == null) {
                Log.i(TAG, "accessibility not running; the code goes through the notification")
                return@collectLatest
            }
            Log.i(TAG, "reading the pairing window of $settings")
            service.eventsFor(Display.DEFAULT_DISPLAY)
                .filter { it.packageName?.toString() == settings }
                .map { }
                .onStart { emit(Unit) }
                .conflate()
                .collect {
                    delay(SETTLE_MS)
                    val portFound = control.pairingDiscovery.value is PairingDiscovery.Found
                    val status = PhoneSetupFlow.effectiveStatus(control.status.value, coordinator.repairing.value)
                    val readings = readings(service, settings)
                    // Log a line only when what is seen differs from last time; the code itself is not logged, only whether there is one
                    val seen = "${readings.size} window(s), code ${readings.any { it.code != null }}, port ${readings.firstNotNullOfOrNull { it.port }}, port found $portFound, status $status"
                    if (seen != last) {
                        Log.i(TAG, "saw $seen")
                        last = seen
                    }
                    val paused = AiraPause.get(context).paused()
                    val attempt = readings.firstNotNullOfOrNull {
                        PairingScreen.attempt(it, portFound, status, tried, paused = paused)
                    } ?: return@collect
                    Log.i(TAG, "read a code from the screen; pairing")
                    tried += attempt.code
                    coordinator.pair(attempt.code, attempt.port)
                }
        }
    }

    /** Read once per system settings window: the pairing code and the port must be in the same window (the page under the pairing window also has an "IP:port"). */
    private fun readings(service: ScreenAccessibility, settings: String): List<PairingScreenReading> =
        service.windowsOn(Display.DEFAULT_DISPLAY).mapNotNull { w ->
            val root = runCatching { w.root }.getOrNull() ?: return@mapNotNull null
            if (root.packageName?.toString() != settings) return@mapNotNull null
            PairingScreen.read(texts(root))
        }

    private fun texts(root: AccessibilityNodeInfo): List<String> {
        val out = mutableListOf<String>()
        val queue = ArrayDeque(listOf(root))
        var seen = 0
        while (queue.isNotEmpty() && seen++ < MAX_NODES) {
            val n = queue.removeFirst()
            n.text?.toString()?.takeIf { it.isNotBlank() }?.let(out::add)
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
        }
        return out
    }
}

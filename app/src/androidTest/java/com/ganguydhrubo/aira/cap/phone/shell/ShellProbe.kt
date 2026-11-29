package com.ganguydhrubo.aira.cap.phone.shell

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import java.util.concurrent.CopyOnWriteArrayList
import com.ganguydhrubo.aira.shell.ShellProbeActivity

/** A record sent by the probe page. */
data class ProbeEvent(
    val kind: String,
    val display: Int,
    val task: Int,
    val pid: Int,
    val action: Int,
    val x: Int,
    val y: Int,
    val keyCode: Int,
)

/** Receives the broadcasts of [ShellProbeActivity] in the Aira process. Close it after use. */
class ShellProbe(private val context: Context) : AutoCloseable {
    private val events = CopyOnWriteArrayList<ProbeEvent>()
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            events += ProbeEvent(
                kind = i.getStringExtra(KIND).orEmpty(),
                display = i.getIntExtra(DISPLAY, -1),
                task = i.getIntExtra(TASK, -1),
                pid = i.getIntExtra(PID, -1),
                action = i.getIntExtra(ACTION, -1),
                x = i.getIntExtra(X, -1),
                y = i.getIntExtra(Y, -1),
                keyCode = i.getIntExtra(KEY_CODE, -1),
            )
        }
    }

    init {
        val filter = IntentFilter(BROADCAST)
        // Broadcasts sent by the shell process must be receivable from outside
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    fun all(): List<ProbeEvent> = events.toList()

    /** Waits for the latest record satisfying the condition; returns null on timeout. */
    fun await(timeoutMs: Long = 10_000, match: (ProbeEvent) -> Boolean): ProbeEvent? {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            events.lastOrNull(match)?.let { return it }
            if (System.currentTimeMillis() >= end) return null
            Thread.sleep(50)
        }
    }

    fun clear() = events.clear()

    override fun close() {
        runCatching { context.unregisterReceiver(receiver) }
    }

    companion object {
        const val BROADCAST = ShellProbeActivity.BROADCAST
        const val COMPONENT = "com.ganguydhrubo.aira.test/com.ganguydhrubo.aira.shell.ShellProbeActivity"
        const val LINK = "aira-parity://probe"

        const val RESUMED = ShellProbeActivity.RESUMED
        const val FOCUSED = ShellProbeActivity.FOCUSED
        const val TOUCH = ShellProbeActivity.TOUCH
        const val KEY = ShellProbeActivity.KEY

        private const val KIND = ShellProbeActivity.KIND
        private const val DISPLAY = ShellProbeActivity.DISPLAY
        private const val TASK = ShellProbeActivity.TASK
        private const val PID = ShellProbeActivity.PID
        private const val ACTION = ShellProbeActivity.ACTION
        private const val X = ShellProbeActivity.X
        private const val Y = ShellProbeActivity.Y
        private const val KEY_CODE = ShellProbeActivity.KEY_CODE
    }
}

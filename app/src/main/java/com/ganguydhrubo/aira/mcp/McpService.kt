package com.ganguydhrubo.aira.mcp

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.task.TaskService

/**
 * The foreground service while the computer connection is on: only to keep the process alive in the background and the port always open; tasks it receives are still handed to [TaskService] to run.
 * The task service exits by itself when it has no task, so the listener is not placed inside it. The ongoing notification can turn off the computer connection directly (both kinds).
 * It is rebuilt after being reclaimed by the system (START_STICKY); when all switches are off it exits on the spot.
 *
 * Turning the USB mode on and off from the computer over USB debugging also starts this service: in the manifest it is exposed, but requires the caller to hold
 * INTERACT_ACROSS_USERS_FULL. The shell has this permission and an ordinary App cannot get it (it is given only to the system signature and installers, and adb cannot grant it either),
 * so only a start made with the shell identity, like `adb shell am start-foreground-service`, can start it; Aira starting it itself is not restricted.
 * Started as a foreground service: from Android 12 an App in the background generally cannot start a foreground service by itself, but a start initiated by the shell is not subject to this.
 */
class McpService : Service() {
    private val runtime get() = (application as AiraApp).mcp

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        TaskService.ensureChannels(this)
        val quitting = FeatureFlags.get(this).quitRequested()
        val applied = !quitting && runCatching { McpModes.apply(intent?.action, runtime.settings, runtime.usb, runtime.relaySettings) }
            .onFailure { Log.w("AiraMcp", "could not update computer access settings", it) }.isSuccess
        // After startForegroundService it must go to the foreground as soon as possible, even if it is about to exit; when the system does not let it go to the foreground, it exits here and the process does not crash
        val foreground = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification())
            }
        }.onFailure { Log.w("AiraMcp", "computer access service could not enter the foreground", it) }.isSuccess
        val ready = foreground && !FeatureFlags.get(this).quitRequested() && applied && runCatching { runtime.sync() }
            .onFailure { Log.w("AiraMcp", "could not start computer access", it) }.getOrDefault(false)
        if (!ready) {
            runtime.stopServer()
            runtime.usb.unpublish()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runtime.stopServer()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val port = runtime.settings.port
        val body = when {
            runtime.relaySettings.config.value.enabled -> R.string.relay_notif_body
            runtime.settings.enabled.value && runtime.usb.enabled.value -> R.string.mcp_notif_body_both
            runtime.usb.enabled.value -> R.string.mcp_notif_body_usb
            else -> R.string.mcp_notif_body
        }
        val open = TaskService.openApp(this)
        val off = PendingIntent.getService(this, 1, Intent(this, McpService::class.java).setAction(McpModes.ACTION_TURN_OFF),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, TaskService.CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(tr(R.string.mcp_notif_title))
            .setContentText(tr(body, port))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, tr(R.string.mcp_turn_off), off).build())
            .build()
    }

    companion object {
        /** Staggered from the task notifications (slot ids, result id range). */
        private const val NOTIFICATION_ID = 30_001
    }
}

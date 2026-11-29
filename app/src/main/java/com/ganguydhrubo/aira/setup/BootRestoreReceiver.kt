package com.ganguydhrubo.aira.setup

import com.ganguydhrubo.aira.cap.phone.setup.BootRestoreHandler
import com.ganguydhrubo.aira.task.TriggerRuntime
import android.content.Context
import android.content.Intent
import android.app.AlarmManager

/** Entry point for the boot broadcast: the manifest registers this full name; the implementation is in the phone capabilities. */
class BootRestoreReceiver : BootRestoreHandler() {
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_TIME_CHANGED ||
            intent.action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED ||
            intent.action == Intent.ACTION_TIMEZONE_CHANGED) TriggerRuntime.rearm(context)
        // Time zone changed: local-time plans that follow the device time zone are recomputed at once for the new zone (this re-arranges the alarms internally); plans explicitly pinned to another zone are left alone
        if (intent.action == Intent.ACTION_TIMEZONE_CHANGED) TriggerRuntime.syncTimeZone(context)
        // At boot, if the LAN-style computer connection was on, listen again (the USB kind does not survive a reboot: the boot id changed, it is already counted as off here, and the last connection info is cleared too)
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) (context.applicationContext as com.ganguydhrubo.aira.AiraApp).mcp.ensureRunning()
        // If AI calls were set up before: bring up the call runtime, and once the built-in helper reconnects it will automatically redo the step lost after boot
        if (intent.action == Intent.ACTION_BOOT_COMPLETED &&
            com.ganguydhrubo.aira.calls.CallTelecomAccess(context.applicationContext).preparedOnEarlierBoot()
        ) (context.applicationContext as com.ganguydhrubo.aira.AiraApp).calls
    }
}

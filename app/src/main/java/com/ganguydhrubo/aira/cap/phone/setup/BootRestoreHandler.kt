package com.ganguydhrubo.aira.cap.phone.setup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ganguydhrubo.aira.cap.phone.PhoneServices
import kotlinx.coroutines.launch

/**
 * The boot broadcast. It acts only when the user turned on "recover automatically after restart" and Aira still holds the authorisation to change system settings,
 * and does nothing otherwise (the judgement is in [BuiltinShellRecovery.restoreAfterBoot]).
 */
open class BootRestoreHandler : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        val phone = PhoneServices.of(context)
        phone.pairing.scope.launch {
            try {
                runCatching { phone.recovery.restoreAfterBoot() }
            } finally {
                pending.finish()
            }
        }
    }
}

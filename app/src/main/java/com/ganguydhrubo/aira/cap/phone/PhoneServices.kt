package com.ganguydhrubo.aira.cap.phone

import android.content.Context
import com.ganguydhrubo.aira.cap.phone.setup.BuiltinShellManager
import com.ganguydhrubo.aira.cap.phone.setup.BuiltinShellRecovery
import com.ganguydhrubo.aira.cap.phone.setup.PairingCoordinator
import com.ganguydhrubo.aira.cap.phone.setup.PhoneSetupPrompt
import com.ganguydhrubo.aira.cap.phone.shell.BuiltinShellConnection
import com.ganguydhrubo.aira.cap.phone.shell.HelperHub
import com.ganguydhrubo.aira.cap.phone.shell.SharedShell
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellControl
import com.ganguydhrubo.aira.settings.RecoverySettings

/**
 * The phone capability service in the Aira process, built once by the app and given through [Owner]: the built-in helper (handoff landing point, pairing and watchdog,
 * automatic recovery and authorisation), the shell connection shared by tasks and launch recovery, the pairing flow, and the "go to settings" prompt.
 * The helper process (HelperMain, ShellService) runs under shell identity, has no App object, and does not go through here.
 */
class PhoneServices(context: Context) {
    private val app = context.applicationContext

    /** The landing point where the helper hands over the Binder: the helper recognises only one landing point in one process. */
    val hub = HelperHub(app)

    /** Opt-in incoming SMS login and process-wide single-attempt admission. */
    val smsLogin by lazy { com.ganguydhrubo.aira.cap.phone.sms.SmsLoginRuntime(app) }

    /** Pairing, starting the helper through adbd, the watchdog. */
    val shellManager = BuiltinShellManager(app, hub) { recoverySettings.consent.value }

    /** The built-in helper itself (status, pairing, retry, unpairing). */
    val shellControl: BuiltinShellControl get() = shellManager.engine

    /** Settings for automatic recovery and authorisation. */
    val recoverySettings: RecoverySettings by lazy { RecoverySettings(RecoverySettings.prefs(app)) }

    /** Automatic recovery and those authorisation switches. */
    val recovery: BuiltinShellRecovery by lazy { BuiltinShellRecovery(app, shellManager.commandRunner, recoverySettings, shellControl) }

    /** The shell connection shared by tasks and launch recovery. */
    val sharedShell = SharedShell { BuiltinShellConnection(hub) { shellManager.need() } }

    /** The whole of one pairing. */
    val pairing: PairingCoordinator by lazy { PairingCoordinator(app, shellControl) }

    /** The prompt for when a task wants to use the phone but the helper is not running. */
    val setupPrompt = PhoneSetupPrompt(app)

    /** Gives the Application of the one in the process. */
    interface Owner {
        val phone: PhoneServices
    }

    companion object {
        fun of(context: Context): PhoneServices = (context.applicationContext as? Owner)?.phone
            ?: error("the Application (${context.applicationContext.javaClass.name}) must implement PhoneServices.Owner to give the phone's shared services")
    }
}

package com.ganguydhrubo.aira.cap.phone.setup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import com.ganguydhrubo.aira.cap.phone.a11y.ScreenAccessibility
import com.ganguydhrubo.aira.core.device.shell.A11yLossRecord
import com.ganguydhrubo.aira.core.device.shell.A11yObservation
import com.ganguydhrubo.aira.core.device.shell.A11yStartCheck
import com.ganguydhrubo.aira.core.device.shell.AccessibilityList
import com.ganguydhrubo.aira.core.device.shell.AccessibilityRepair
import com.ganguydhrubo.aira.core.device.shell.BootRestore
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellControl
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellStatus
import com.ganguydhrubo.aira.core.device.shell.PermissionCommands
import com.ganguydhrubo.aira.core.device.shell.PermissionResult
import com.ganguydhrubo.aira.core.device.shell.RecoveryCapability
import com.ganguydhrubo.aira.core.device.shell.RecoveryInputs
import com.ganguydhrubo.aira.core.device.shell.RecoveryPermissions
import com.ganguydhrubo.aira.core.device.shell.RecoveryPolicy
import com.ganguydhrubo.aira.core.device.shell.RestoreOutcome
import com.ganguydhrubo.aira.core.device.shell.ShellCommandRunner
import com.ganguydhrubo.aira.core.device.shell.ShellTransport
import com.ganguydhrubo.aira.settings.AiraPause
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.settings.RecoverySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Automatic recovery of the built-in helper and those capabilities. Shell commands run through [runner] (through the helper or the paired connection; not given when neither exists);
 * capabilities and the boot result are recorded in [settings]; [control] is the built-in helper itself. One is built by [com.ganguydhrubo.aira.cap.phone.PhoneServices],
 * and [start] begins watching the connection at app launch.
 */
class BuiltinShellRecovery(
    context: Context,
    private val runner: ShellCommandRunner,
    private val settings: RecoverySettings,
    private val control: BuiltinShellControl,
) {
    private val app = context.applicationContext

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var started = false

    val permissions: RecoveryPermissions by lazy {
        // If the helper is running (however it was started) or has been paired, commands have a way to go
        RecoveryPermissions({ runner.takeIf { control.status.value == BuiltinShellStatus.Running || control.paired } }, settings, app.packageName,
            paused = AiraPause.get(app)::paused)
    }

    /**
     * Turns the accessibility service on automatically when it is not running; the result ([AccessibilityRepair.last]) is shown by one line on the settings page.
     * If the app itself holds the authorisation to change system settings (given by "recover automatically after restart") it writes directly without waiting for the helper; otherwise it goes through the helper.
     */
    val accessibilityRepair = AccessibilityRepair(
        restart = { gap -> if (canWriteSecure()) restartDirectly(gap) else permissions.restartAccessibility(gap) },
        consent = { settings.consent.value },
        direct = ::canWriteSecure,
        allowed = { !FeatureFlags.get(app).quitRequested() },
        paused = AiraPause.get(app)::paused,
    )

    private fun canWriteSecure() =
        app.checkSelfPermission(PermissionCommands.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** The same steps as [RecoveryPermissions.restartAccessibility], only the system setting is written by the app itself: add it if absent, and if present but not bound remove it and add it back. */
    private suspend fun restartDirectly(gapMs: Long): PermissionResult = withContext(Dispatchers.IO) {
        val cr = app.contentResolver
        val me = PermissionCommands.accessibilityService(app.packageName)
        fun read() = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        fun write(list: String) {
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list.ifEmpty { null })
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, if (list.isEmpty()) 0 else 1)
        }
        try {
            val current = read()
            if (AccessibilityList.contains(current, me)) {
                write(AccessibilityList.without(current, me))
                withContext(NonCancellable) {
                    delay(gapMs)
                    // The user paused Aira between removing and adding back: do not add back, since pausing wants accessibility off anyway
                    if (AiraPause.get(app).paused()) return@withContext
                    // If adding back fails, write the original list (with the master switch) back so Aira does not vanish from the list; this time it is still reported as an add-back failure
                    try {
                        write(AccessibilityList.with(read(), me))
                    } catch (e: Exception) {
                        runCatching { write(current.orEmpty()) }
                        throw e
                    }
                }
            } else {
                if (AiraPause.get(app).paused()) return@withContext PermissionResult.Failed("paused")
                write(AccessibilityList.with(current, me))
            }
            if (AiraPause.get(app).paused()) PermissionResult.Failed("paused") else PermissionResult.Done
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PermissionResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Each time the helper becomes running (just paired, restarted after a drop, already paired at app launch, connected by recovery after boot), it fills in the few items that are on by default,
     * not turned off by the user and not yet in effect. These paths all end in the same state, so it is watched only here and not called separately in each place.
     * It also watches the accessibility service: when it is not running and there is a way to write system settings (the app itself holds authorisation or the helper is running) it turns it on automatically.
     */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        // System settings are not touched while Aira is fully exited or paused; these two flows are judged again on recovery
        val active = combine(FeatureFlags.get(app).quitChanges(), AiraPause.get(app).state) { quit, paused -> !quit && !paused }
        scope.launch { permissions.applyWhenRunning(control.status, active) }
        val service = accessibility
        // A look at start: after a force stop the system removes the service from the list, or it is in the list but is slow to bind; recorded for diagnostics
        val initial = service.value
        val seen = settings.accessibilitySeen
        scope.launch {
            val connected = withTimeoutOrNull(A11yStartCheck.CONNECT_WAIT_MS) { service.first { it.connected } } != null
            A11yStartCheck.loss(initial, connected, seen)?.let {
                settings.recordA11yLoss(A11yLossRecord(it, System.currentTimeMillis()))
            }
        }
        scope.launch { service.collect { if (it.connected) settings.accessibilitySeen = true } }
        scope.launch { accessibilityRepair.watch(service, control.status, userUnlocked, active) }
    }

    /**
     * Whether the user has unlocked since boot ([UserManager.isUserUnlocked]): before unlocking the accessibility service cannot bind anyway, so automatic repair holds off;
     * on [Intent.ACTION_USER_UNLOCKED] it is read again so that automatic repair judges again. One per process.
     */
    private val userUnlocked: StateFlow<Boolean> by lazy {
        fun read() = runCatching { app.getSystemService(UserManager::class.java)?.isUserUnlocked }.getOrNull() != false
        callbackFlow {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) { trySend(read()) }
            }
            val filter = IntentFilter(Intent.ACTION_USER_UNLOCKED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else app.registerReceiver(receiver, filter)
            trySend(read()) // Changes between before and after registration
            awaitClose { runCatching { app.unregisterReceiver(receiver) } }
        }.stateIn(scope, SharingStarted.Eagerly, read())
    }

    /** Whether Aira is in the system list (follows system settings changes) and whether the service instance is connected (follows connect and disconnect). One per process. */
    val accessibility: StateFlow<A11yObservation> by lazy { serviceObservations() }

    private fun serviceObservations(): StateFlow<A11yObservation> {
        val cr = app.contentResolver
        val me = PermissionCommands.accessibilityService(app.packageName)
        fun enabled() = AccessibilityList.contains(Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), me)
        val listChanges = callbackFlow {
            val observer = object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) { trySend(Unit) }
            }
            cr.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, observer)
            send(Unit)
            awaitClose { cr.unregisterContentObserver(observer) }
        }
        return combine(listChanges, ScreenAccessibility.instance) { _, service -> A11yObservation(enabled(), service != null) }
            .stateIn(scope, SharingStarted.Eagerly, A11yObservation(enabled(), ScreenAccessibility.instance.value != null))
    }

    /** Unpair: first take back authorisations while the connection is still there, then delete the pairing. */
    suspend fun unpair() {
        val a11yApplied = settings.consent.value.isApplied(RecoveryCapability.Accessibility)
        val result = permissions.revokeAll()
        // When the connection is already gone the accessibility service can at least turn itself off; the battery allowlist and the authorisation to change system settings can only be taken back through a connection
        if (result != PermissionResult.Done && a11yApplied) {
            runCatching { ScreenAccessibility.instance.value?.disableSelf() }
        }
        control.unpair()
    }

    /** After boot, turns wireless debugging on again and restarts the helper by the effective "recover automatically after restart"; returns null when nothing needs doing. */
    suspend fun restoreAfterBoot(): RestoreOutcome? {
        // The user paused Aira: after boot it does not turn on wireless debugging or restart the helper for them
        if (AiraPause.get(app).paused()) return null
        // Never paired (the helper was started by a computer over USB): Aira cannot start the helper itself, and does not touch wireless debugging;
        // when started with root, in Shizuku mode or when Shizuku is already ready, wireless debugging is not touched either
        if (!control.paired || control.rootStart || control.shizukuStart || control.transport == ShellTransport.Shizuku) return null
        val holds = app.checkSelfPermission(PermissionCommands.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
        when (BootRestore.gate(Build.VERSION.SDK_INT, settings.consent.value, holds)) {
            BootRestore.Gate.Skip -> return null
            BootRestore.Gate.PermissionMissing -> return RestoreOutcome.PermissionMissing.also(settings::recordRestore)
            BootRestore.Gate.Act -> Unit
        }
        val cr = app.contentResolver
        // Capability check: a write that is refused (throws/returns false) or reads back as something other than 1 means this phone is treated as unsupported
        val written = DeveloperSettings.turnOnWirelessDebugging(cr) && DeveloperSettings.wirelessDebugging(cr)
        if (!written) return RestoreOutcome.SettingUnavailable.also(settings::recordRestore)

        val outcome = withTimeoutOrNull(BOOT_BUDGET_MS) {
            RecoveryPolicy.recover(
                inputs = {
                    RecoveryInputs(
                        paired = control.paired,
                        // When not on a trusted Wi-Fi the system flips the switch back: reread each round, and stop if it was flipped back
                        wirelessDebugging = DeveloperSettings.wirelessDebugging(cr),
                        status = control.status.value,
                    )
                },
                attempt = { control.retry() },
            )
        }
        val result = if (outcome?.recovered == true) RestoreOutcome.Restored else RestoreOutcome.NotRecovered
        return result.also(settings::recordRestore)
    }

    private companion object {
        /** After the boot broadcast's goAsync there is about a minute; a margin is left. */
        const val BOOT_BUDGET_MS = 50_000L
    }
}

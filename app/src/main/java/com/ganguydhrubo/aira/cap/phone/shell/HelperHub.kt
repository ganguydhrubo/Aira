package com.ganguydhrubo.aira.cap.phone.shell

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.ganguydhrubo.aira.cap.phone.PhoneServices
import com.ganguydhrubo.aira.core.device.shell.HandoffDiagnostics
import com.ganguydhrubo.aira.core.device.shell.HandoffNonces
import com.ganguydhrubo.aira.core.device.shell.HelperHandoff
import com.ganguydhrubo.aira.core.device.shell.HelperRestoreReport
import com.ganguydhrubo.aira.core.device.shell.NonceSlots
import com.ganguydhrubo.aira.core.device.shell.NonceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import android.os.ParcelFileDescriptor
import java.io.IOException
import com.ganguydhrubo.aira.shell.IAiraShell

/**
 * Where the built-in helper's Binder lands inside the Aira process. The helper hands over the Binder through [HandoffProvider] and it is checked and accepted here;
 * one is built by [com.ganguydhrubo.aira.cap.phone.PhoneServices] (the helper recognises only one landing point in one process),
 * and both [BuiltinShellConnection] and the watchdog look at its [shell].
 */
class HelperHub internal constructor(
    context: Context,
    private val directoryStore: com.ganguydhrubo.aira.settings.DeviceDirectoryStore = com.ganguydhrubo.aira.settings.DeviceDirectoryStore.get(context),
    initialShell: IAiraShell? = null,
) {
    private val app = context.applicationContext
    /** The user paused Aira: handoffs are all refused, see [offer], [attachShizuku]. Reads the persisted pause flag, read fresh at every handoff. */
    private val pause = com.ganguydhrubo.aira.settings.AiraPause.get(app)

    private val _shell = MutableStateFlow<IAiraShell?>(initialShell)
    /** The helper interface in hand now; goes back to null when the helper process dies. */
    val shell: StateFlow<IAiraShell?> = _shell.asStateFlow()

    private val _restores = MutableStateFlow<HelperRestoreReport?>(null)
    /** The record, reported by the helper at handoff, of "brought up by it after Aira was killed" (for diagnostics); null if never done. */
    val restores: StateFlow<HelperRestoreReport?> = _restores.asStateFlow()

    private val handoffDiagnostics = HandoffDiagnostics()

    /** Handoff refusal of this start attempt; contains no passcode, Binder, package path or specific UID. */
    val lastHandoffRejection: String? get() = handoffDiagnostics.lastRejection

    /** Connects, through the helper, to this process's WebView debugging socket; throws IOException when the helper is absent, null when the helper refuses or cannot connect. */
    fun openDevtoolsSocket(endpoint: String): ParcelFileDescriptor? {
        val sh = shell.value ?: throw IOException("phone helper is not running")
        return sh.openDevtoolsSocket(endpoint)
    }

    private val deviceFilesLock = Any()
    private val deviceFilesSession = java.util.UUID.randomUUID().toString()
    private val detachScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** Synchronize on every call, including after helper reconnection; never fall back to an old policy. */
    fun syncDeviceFiles(): Boolean = synchronized(deviceFilesLock) {
        val sh = shell.value ?: run { directoryStore.clearSync(); return@synchronized false }
        val snapshot = try { directoryStore.authorizationSnapshot() } catch (_: Exception) {
            directoryStore.clearSync(); return@synchronized false
        }
        syncDeviceFilesLocked(sh, snapshot)
    }

    private fun syncDeviceFilesLocked(sh: IAiraShell, snapshot: com.ganguydhrubo.aira.settings.DeviceDirectoryAuthorizationSnapshot): Boolean {
        return try {
            val result = sh.setDeviceFilePolicy(1, deviceFilesSession, snapshot.revision, snapshot.directories.map { it.path }.toTypedArray(),
                snapshot.directories.map { it.includeSubdirectories }.toBooleanArray())
            val ok = result?.getString("status") == "ok" && result.getInt("protocol") == 1 &&
                result.getString("session") == deviceFilesSession && result.getLong("revision", -1) == snapshot.revision &&
                shell.value === sh && directoryStore.acknowledgeSynced(snapshot.revision)
            if (!ok) directoryStore.clearSync()
            ok
        } catch (_: Exception) { directoryStore.clearSync(); false }
    }

    private inline fun deviceFileCall(block: (IAiraShell) -> Bundle): Bundle = synchronized(deviceFilesLock) {
        val sh = shell.value ?: return@synchronized Bundle().apply { putString("status", "policy_unsynced") }
        val snapshot = try { directoryStore.authorizationSnapshot() } catch (_: Exception) {
            directoryStore.clearSync(); return@synchronized Bundle().apply { putString("status", "policy_unsynced") }
        }
        if (!syncDeviceFilesLocked(sh, snapshot)) return@synchronized Bundle().apply { putString("status", "policy_unsynced") }
        val response = block(sh)
        val revision = try { directoryStore.authorizationSnapshot().revision } catch (_: Exception) { null }
        if (shell.value !== sh || revision != snapshot.revision) {
            response.getParcelable<ParcelFileDescriptor>("fd")?.close()
            directoryStore.clearSync()
            Bundle().apply { putString("status", "policy_changed") }
        } else response
    }

    /** Lists a directory with the helper's shell privileges; fields and errors see IAiraShell.listFiles. */
    fun listFiles(path: String, afterName: String?, limit: Int): Bundle = deviceFileCall { it.listFiles(path, afterName, limit) }

    fun searchFiles(path: String, name: String?, extension: String?, after: Long, before: Long, depth: Int, entries: Int, timeout: Int): Bundle =
        deviceFileCall { it.searchFiles(path, name, extension, after, before, depth, entries, timeout) }

    /** On success the caller must close the returned fd. */
    fun openFile(path: String): Bundle = deviceFileCall { it.openFile(path) }

    /** This process's token handed to the helper: as soon as the Aira process dies the helper learns of it from its death notification and undoes the changes Aira left. */
    private val token = Binder()
    private val nonces: HandoffNonces by lazy { HandoffNonces(PrefsNonceStore(app), SystemClock::elapsedRealtime, System::currentTimeMillis) }

    /** Called before starting a new helper through adbd: this one-time passcode is handed to the helper through the exec stream's standard input. */
    fun issueLaunchNonce(): String {
        handoffDiagnostics.launchStarted()
        return nonces.issueLaunch()
    }

    /** The one-time passcode written into the "start from computer" script (see [HandoffNonces.usbNonce]); the handoff goes through the same [offer]. */
    fun usbNonce(): String = nonces.usbNonce()

    /** The number of times the passcodes were all voided (see [HandoffNonces.resets]): the "start from computer" script is rewritten with it. */
    val nonceResets: StateFlow<Int> get() = nonces.resets

    /** Unpair: all passcodes are voided (a still-living helper will be refused at its next handoff and exit), and the interface in hand is released too. */
    fun forget() {
        nonces.clear()
        handoffDiagnostics.clear()
        synchronized(deviceFilesLock) {
            _shell.value = null
            directoryStore.clearSync()
        }
    }

    /**
     * The helper comes to hand over. Only accepts one that is shell (uid 2000), whose self-reported uid/pid match the caller, that runs this very APK, and whose passcode is right;
     * then calls the Binder once more to confirm it is really in the process that came to hand over, and only then uses up the passcode and issues the next one.
     */
    @Synchronized
    fun offer(extras: Bundle?, callingUid: Int, callingPid: Int): Bundle {
        val binder = extras?.getBinder(HelperHandoff.KEY_BINDER)
        HelperHandoff.check(
            callingUid, callingPid,
            reportedUid = extras?.getInt(HelperHandoff.KEY_UID, -1) ?: -1,
            reportedPid = extras?.getInt(HelperHandoff.KEY_PID, -1) ?: -1,
            helperApk = extras?.getString(HelperHandoff.KEY_APK),
            appApk = app.applicationInfo.sourceDir,
            hasBinder = binder != null,
        )?.let { return reject(callingUid, it) }
        // While paused neither the passcode nor the Binder is touched: the helper exits by itself after being refused, and after resuming the watchdog restarts it over the paired connection
        if (pause.paused()) return reject(callingUid, HelperHandoff.Reject.Paused)
        val gate = nonces
        val nonce = extras?.getString(HelperHandoff.KEY_NONCE)
        // If the passcode is wrong do not touch the Binder the other side gave
        if (!gate.matches(nonce)) return reject(callingUid, HelperHandoff.Reject.BadNonce)
        val shell = IAiraShell.Stub.asInterface(binder!!)
        val ids = runCatching { shell.identity() }.getOrNull()
        if (ids == null || ids.size < 2 || ids[0] != callingUid || ids[1] != callingPid) {
            return reject(callingUid, HelperHandoff.Reject.BinderElsewhere)
        }
        val next = gate.accept(nonce) ?: return reject(callingUid, HelperHandoff.Reject.BadNonce)
        try {
            binder.linkToDeath({ synchronized(deviceFilesLock) { if (_shell.compareAndSet(shell, null)) directoryStore.clearSync() } }, 0)
        } catch (e: Exception) {
            return reject(callingUid, HelperHandoff.Reject.NoBinder)
        }
        // A new helper replaced it: the old one will be ended by the new one afterwards, and its death notification is ignored because it is not the current one
        handoffDiagnostics.clear()
        synchronized(deviceFilesLock) {
            directoryStore.clearSync()
            _shell.value = shell
        }
        if (extras?.containsKey(HelperHandoff.KEY_RESTORED_AT) == true) {
            _restores.value = HelperRestoreReport(
                extras.getLong(HelperHandoff.KEY_RESTORED_AT), extras.getInt(HelperHandoff.KEY_RESTORES), extras.getLong(HelperHandoff.KEY_GAVE_UP_AT),
            )
        }
        Log.i(TAG, "helper pid $callingPid handed off")
        return Bundle().apply {
            putBoolean(HelperHandoff.KEY_ACCEPTED, true)
            putString(HelperHandoff.KEY_NEXT, next)
            putBinder(HelperHandoff.KEY_TOKEN, token)
        }
    }

    /**
     * Attach a helper binder obtained from Shizuku's UserService.
     * Verifies the remote identity runs as shell (2000) or root (0) and links death cleanup.
     */
    @Synchronized
    fun attachShizuku(binder: IBinder): IAiraShell? {
        // Paused was checked before start but the Binder arrived only after the pause: not accepted, and the caller sees null and unbinds
        if (pause.paused()) {
            Log.w(TAG, "shizuku helper refused: Aira is paused")
            return null
        }
        val shell = IAiraShell.Stub.asInterface(binder) ?: return null
        val ids = runCatching { shell.identity() }.getOrNull()
        if (ids == null || ids.size < 2 || (ids[0] != HelperHandoff.SHELL_UID && ids[0] != 0)) {
            Log.w(TAG, "shizuku helper identity rejected: ${ids?.contentToString()}")
            return null
        }
        try {
            binder.linkToDeath(
                {
                    synchronized(deviceFilesLock) {
                        if (_shell.compareAndSet(shell, null)) directoryStore.clearSync()
                    }
                },
                0,
            )
        } catch (_: Exception) {
            return null
        }
        handoffDiagnostics.clear()
        synchronized(deviceFilesLock) {
            directoryStore.clearSync()
            _shell.value = shell
        }
        Log.i(TAG, "shizuku helper pid ${ids[1]} uid ${ids[0]} attached")
        return shell
    }

    /** Detach the Shizuku-backed helper and release any resources it held for Aira. */
    fun detachShizuku(shell: IAiraShell? = null) {
        val target = synchronized(deviceFilesLock) {
            val current = _shell.value
            if (shell == null || current === shell) {
                _shell.value = null
                directoryStore.clearSync()
                current
            } else {
                null
            }
        }
        if (target != null) {
            detachScope.launch { runCatching { target.releaseAll() } }
        }
    }

    private fun reject(callingUid: Int, why: HelperHandoff.Reject): Bundle {
        handoffDiagnostics.reject(why, callingUid)
        Log.w(TAG, "helper handoff rejected: ${handoffDiagnostics.lastRejection}")
        return Bundle().apply {
            putBoolean(HelperHandoff.KEY_ACCEPTED, false)
            putString(HelperHandoff.KEY_REASON, why.name)
        }
    }

    private companion object {
        const val TAG = "AiraHelperHub"
        const val PREFS = "builtin_helper"
    }

    private class PrefsNonceStore(context: Context) : NonceStore {
        private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        override fun load() = NonceSlots(
            prefs.getString("resume", null), prefs.getString("launch", null), prefs.getLong("launchAt", 0),
            prefs.getString("usb", null), prefs.getLong("usbAt", 0),
        )
        // Written synchronously: Aira may be killed right after the helper gets the new passcode, and the new process must recognise it
        override fun save(slots: NonceSlots) {
            prefs.edit().putString("resume", slots.resume).putString("launch", slots.launch).putLong("launchAt", slots.launchAt)
                .putString("usb", slots.usb).putLong("usbAt", slots.usbAt).commit()
        }
    }
}

/**
 * The entry for the built-in helper to hand over the Binder. It must be open to shell so it is exported, and the manifest also requires INTERACT_ACROSS_USERS_FULL
 * (shell has it, ordinary apps do not), so an ordinary app cannot even get the provider; the real gatekeeping is in [HelperHub.offer].
 * The landing point is the app's one ([PhoneServices.of]): the App object is built before the provider, but a handoff call may arrive before or at the same time as Application.onCreate;
 * safety relies on the passcodes in AiraApp.phone and [HelperHub] both being synchronous lazy (whoever comes first builds it, only once), and [HelperHub.offer] itself takes a lock, not relying on onCreate finishing first.
 */
open class HandoffProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != HelperHandoff.METHOD_ATTACH) return null
        val ctx = context ?: return null
        return PhoneServices.of(ctx).hub.offer(extras, Binder.getCallingUid(), Binder.getCallingPid())
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}

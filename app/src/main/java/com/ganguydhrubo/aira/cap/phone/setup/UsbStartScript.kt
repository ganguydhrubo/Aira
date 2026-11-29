package com.ganguydhrubo.aira.cap.phone.setup

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.util.Log
import com.ganguydhrubo.aira.cap.phone.shell.HelperHub
import com.ganguydhrubo.aira.core.device.shell.HelperHandoff
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * The "start from computer" script: a computer runs `adb shell sh <external files directory>/usb-start.sh` through USB debugging, which starts the same helper as wireless debugging,
 * and the handoff also goes through the same [HelperHub.offer] (likewise checking shell identity, passcode and signature).
 * When the helper is not there a script carrying a one-time passcode is written; when the helper is connected it is replaced by a note without a passcode, so no usable passcode is left on disk.
 * The external files directory can be written by the app itself without permission, and shell can read it too; other apps cannot.
 */
class UsbStartScript(context: Context, private val hub: HelperHub) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false

    /** The script's location on the phone; null when external storage is temporarily unavailable. */
    private fun file(): File? = app.getExternalFilesDir(null)?.let { File(it, HelperHandoff.USB_SCRIPT) }

    /** The command to run on the computer (what the guide page shows and copies). */
    fun command(): String =
        HelperHandoff.usbCommand(file()?.absolutePath ?: "/storage/emulated/0/Android/data/${app.packageName}/files/${HelperHandoff.USB_SCRIPT}")

    /** Called at app start: rewrites the script following whether the helper is there and whether the passcode was voided (unpairing). */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        scope.launch { HelperHandoff.usbScriptWrites(hub.shell, hub.nonceResets).collect { write(connected = it) } }
    }

    /** Called when someone wants to use the helper but it is not there and the guide page is opened: write it once more (an unexpired passcode is reused, see [HelperHub.usbNonce]). */
    fun refresh() {
        scope.launch { write(connected = hub.shell.value != null) }
    }

    @Synchronized
    private fun write(connected: Boolean) {
        val f = file() ?: return
        val text = runCatching {
            HelperHandoff.usbFile(
                connected, app.applicationInfo.sourceDir, app.packageName, Process.myUid(), { ownCertPin(app) }, hub::usbNonce, f.absolutePath,
            )
        }.getOrElse {
            Log.w(TAG, "cannot build ${f.name}", it)
            return
        }
        // Write a temporary file and then rename: what the computer is reading never gets cut in half
        runCatching {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) {
                f.delete()
                check(tmp.renameTo(f)) { "rename failed" }
            }
        }.onFailure { Log.w(TAG, "cannot write ${f.name}", it) }
    }

    private companion object {
        const val TAG = "AiraUsbStart"
    }
}

/** The fingerprint of Aira's signing certificate: the helper checks Aira against it before every handoff (shared by both start methods), taken from this app's own install info. */
internal fun ownCertPin(context: Context): String {
    val signers = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        .signingInfo?.apkContentsSigners?.map { it.toByteArray() }
    return HelperHandoff.certPin(signers) ?: error("cannot read own signing certificate")
}

package com.ganguydhrubo.aira.core.device.shell

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The convention shared by both sides when the helper process hands its Binder to Aira: the provider's method names and Bundle keys, the helper's process name, the start command,
 * and the checks Aira's side must pass before accepting.
 */
object HelperHandoff {
    const val SHELL_UID = 2000
    private const val PER_USER_RANGE = 100_000
    private const val FIRST_APP_UID = 10_000
    private const val LAST_APP_UID = 19_999
    const val METHOD_ATTACH = "attach"
    const val HELPER_CLASS = "com.ganguydhrubo.aira.shell.HelperMain"

    // helper -> Aira
    const val KEY_NONCE = "nonce"
    const val KEY_BINDER = "binder"
    const val KEY_UID = "uid"
    const val KEY_PID = "pid"
    const val KEY_APK = "apk"
    /** A record of the helper bringing Aira back up (see [HelperRestoreReport]); not included when it never did. */
    const val KEY_RESTORED_AT = "restoredAt"
    const val KEY_RESTORES = "restores"
    const val KEY_GAVE_UP_AT = "restoreGaveUpAt"

    // Aira -> helper
    const val KEY_ACCEPTED = "accepted"
    const val KEY_NEXT = "next"
    const val KEY_TOKEN = "token"
    const val KEY_REASON = "reason"

    fun authority(packageName: String) = "$packageName.helper"

    /** The helper's process name (app_process's --nice-name); also used to recognise old helper instances. */
    fun processName(packageName: String) = "$packageName:helper"

    /**
     * The command run by adbd's exec: service (adbd runs it with `sh -c`). When the stream closes, adbd kills the whole process group of that sh,
     * so the helper starts a separate session with setsid; sh then waits with `read` until the app closes the stream after receiving the handoff,
     * so that sh does not exit before setsid takes effect and take the helper down with it.
     *
     * The nonce does not go in the command line (processes that are also shell can read /proc/<pid>/cmdline): after the app opens the stream it writes one line, [stdinLine],
     * sh reads it into a variable, then hands it to the helper through a pipe with the built-in echo; the helper's standard input is this pipe, not adb's stream.
     * [certPin] is the fingerprint of Aira's signing certificate; it is not a secret and goes in the arguments.
     */
    fun command(apkPath: String, packageName: String, appUid: Int, certPin: String): String =
        "read n; (echo \"\$n\" | CLASSPATH=${quote(apkPath)} setsid app_process /system/bin " +
            "--nice-name=${quote(processName(packageName))} $HELPER_CLASS ${quote(packageName)} $appUid ${quote(certPin)} " +
            ">/dev/null 2>&1 &); read _"

    fun stdinLine(nonce: String): ByteArray = "$nonce\n".toByteArray(Charsets.UTF_8)

    /**
     * The command handed to `su 2000 -c` when starting the helper through su: first print a line `id -u`, and only when the app reads 2000 (su agreed and also switched to the shell user) does it write the nonce;
     * after that it is the same as [command] (the nonce goes through standard input, and the app closes the stream after receiving the handoff). If su did not agree there is not a single line, and the nonce is not written out.
     */
    fun rootCommand(apkPath: String, packageName: String, appUid: Int, certPin: String): String =
        "id -u; " + command(apkPath, packageName, appUid, certPin)

    /** The file name of the "start from a computer" script, put in the app's external files directory (the computer reads it as the shell user through USB debugging). */
    const val USB_SCRIPT = "usb-start.sh"

    /** The main user's external storage is also called /sdcard in the shell; the command shown to the user uses this short form. Other users get the actual path. */
    private const val PRIMARY_STORAGE = "/storage/emulated/0/"

    /** The command to run on the computer. [scriptPath] is the script's actual path on the phone. */
    fun usbCommand(scriptPath: String): String =
        "adb shell sh " + (if (scriptPath.startsWith(PRIMARY_STORAGE)) "/sdcard/" + scriptPath.removePrefix(PRIMARY_STORAGE) else scriptPath)

    /**
     * The start script run from a computer through USB debugging: it starts the same helper as [command] with the same arguments, with the nonce replaced by [nonce] (written in the script, see [HandoffNonces.usbNonce]).
     * When an adb shell session ends (the command finishes, the cable is pulled), adbd kills that session's process group: the helper uses nohup to ignore the hangup signal, then setsid to start a separate session, started in a background subshell
     * (after the subshell exits it belongs to init), standard output and error are discarded and no longer connected to adb's stream; the script then waits a moment for setsid to take effect,
     * and if the helper process is still there it says "starting", and if not (probably an expired nonce or Aira does not accept it) it asks the user to open Aira and run it again.
     * On most phones the helper keeps working after the cable is pulled; some systems stop the helper when the cable is pulled, and then plugging the cable back in and running this command again recovers it. The script does not guarantee it works after the cable is pulled.
     * It uses only commands in the stock Android sh and toybox. When not the shell user (not run through adb) it does not start: Aira accepts only a helper handed over by the shell.
     */
    fun usbScript(apkPath: String, packageName: String, appUid: Int, certPin: String, nonce: String, scriptPath: String): String {
        val name = quote(processName(packageName))
        val again = usbCommand(scriptPath)
        return """
            |#!/system/bin/sh
            |# Written by Aira. Starts Aira's phone helper from a computer: $again
            |if [ "${'$'}(id -u)" != "$SHELL_UID" ]; then
            |  echo "Run this from a computer over USB: $again"
            |  exit 1
            |fi
            |if [ ! -f ${quote(apkPath)} ]; then
            |  echo "Aira was updated or reinstalled. Open Aira once, then run this command again."
            |  exit 1
            |fi
            |n=${quote(nonce)}
            |(echo "${'$'}n" | CLASSPATH=${quote(apkPath)} nohup setsid app_process /system/bin --nice-name=$name $HELPER_CLASS ${quote(packageName)} $appUid ${quote(certPin)} >/dev/null 2>&1 &)
            |sleep 2
            |if pidof $name >/dev/null 2>&1; then
            |  echo "Aira helper starting... Open Aira to confirm phone control is ready."
            |  echo "On most phones it keeps running after you unplug the cable. After a phone restart, or if phone control stopped after unplugging, plug in and run this command again."
            |else
            |  echo "Aira helper did not start. Open Aira once, then run this command again."
            |  exit 1
            |fi
            |""".trimMargin()
    }

    /**
     * When to rewrite the "start from a computer" script: when the helper comes or goes, and when the nonces are all invalidated ([HandoffNonces.resets], such as unpairing);
     * the value emitted is whether the helper is there now. In the latter case the helper may never be there, and if the script is not rewritten with it, what is left in the script is an invalidated nonce.
     */
    fun usbScriptWrites(helper: Flow<Any?>, resets: Flow<Int>): Flow<Boolean> = combine(helper, resets) { h, _ -> h != null }

    /**
     * The script to write now: if the helper is connected ([connected]), write the [usbStub] without a nonce and do not ask for one; otherwise write the [usbScript] with a new nonce.
     * [certPin] and [nonce] are fetched only when a script with a nonce is to be written.
     */
    fun usbFile(
        connected: Boolean, apkPath: String, packageName: String, appUid: Int, certPin: () -> String, nonce: () -> String, scriptPath: String,
    ): String =
        if (connected) usbStub(packageName, scriptPath)
        else usbScript(apkPath, packageName, appUid, certPin(), nonce(), scriptPath)

    /** The script put in when the helper is already connected: no nonce, only one line. If the process is gone (for example the phone restarted and Aira has not been opened), it asks the user to open Aira first. */
    fun usbStub(packageName: String, scriptPath: String): String {
        val name = quote(processName(packageName))
        return """
            |#!/system/bin/sh
            |# Written by Aira. The phone helper is connected, so this file holds no start code.
            |if pidof $name >/dev/null 2>&1; then
            |  echo "Aira helper is already running. Nothing to do."
            |else
            |  echo "Aira helper is not running. Open Aira once, then run this command again: ${usbCommand(scriptPath)}"
            |  exit 1
            |fi
            |""".trimMargin()
    }

    /** The SHA-256 fingerprint of the signing certificate (DER); with several signers they are sorted and joined with commas. Returns null when there is no certificate. */
    fun certPin(certs: List<ByteArray>?): String? {
        if (certs.isNullOrEmpty()) return null
        return certs.map { c -> MessageDigest.getInstance("SHA-256").digest(c).joinToString("") { "%02x".format(it) } }
            .sorted().joinToString(",")
    }

    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    enum class CallerClass { Root, Shell, ShellOtherUser, OrdinaryApp, Other }

    /** Keeps only the caller category needed to troubleshoot handoffs, and does not write the specific UID into the diagnostics. */
    fun callerClass(uid: Int): CallerClass {
        val appId = uid % PER_USER_RANGE
        return when {
            uid == 0 -> CallerClass.Root
            uid == SHELL_UID -> CallerClass.Shell
            appId == SHELL_UID -> CallerClass.ShellOtherUser
            appId in FIRST_APP_UID..LAST_APP_UID -> CallerClass.OrdinaryApp
            else -> CallerClass.Other
        }
    }

    enum class Reject {
        /** The caller is not the shell (uid 2000). */
        NotShell,
        /** The uid/pid the helper reports does not match the caller the Binder sees. */
        IdMismatch,
        /** The helper is not running the currently installed APK (Aira was updated): make it exit and start a new one. */
        StaleApk,
        NoBinder,
        BadNonce,
        /** The process the Binder is in is not the one that came to hand over. */
        BinderElsewhere,
        /** The user paused Aira: no helper is accepted (including those started before the pause and handoffs that arrive late), and a rejected helper exits by itself. */
        Paused,
    }

    /** Checks that can be done without touching the Binder; returns null when they pass. The nonce is checked separately by [HandoffNonces]. */
    fun check(
        callingUid: Int, callingPid: Int, reportedUid: Int, reportedPid: Int,
        helperApk: String?, appApk: String, hasBinder: Boolean,
    ): Reject? = when {
        callingUid != SHELL_UID -> Reject.NotShell
        reportedUid != callingUid || reportedPid != callingPid -> Reject.IdMismatch
        helperApk != appApk -> Reject.StaleApk
        !hasBinder -> Reject.NoBinder
        else -> null
    }
}

/** The handoff rejection of the current start attempt; after a new start, a successful handoff or unpairing, the previous reason is no longer shown. */
class HandoffDiagnostics {
    @Volatile var lastRejection: String? = null
        private set

    @Synchronized fun launchStarted() { lastRejection = null }

    @Synchronized fun clear() { lastRejection = null }

    @Synchronized fun reject(why: HelperHandoff.Reject, callingUid: Int) {
        lastRejection = if (why == HelperHandoff.Reject.NotShell) {
            "${why.name}(caller=${HelperHandoff.callerClass(callingUid).name})"
        } else why.name
    }
}

/**
 * The persisted nonces: [resume] is for the running helper's next handoff, [launch] is for a new helper just started from adbd,
 * [launchAt] is when [launch] was issued (milliseconds since boot); [usb] is written in the "start from a computer" script,
 * [usbAt] is when it was issued (wall-clock milliseconds: the script must still be usable across a restart).
 */
data class NonceSlots(
    val resume: String? = null, val launch: String? = null, val launchAt: Long = 0,
    val usb: String? = null, val usbAt: Long = 0,
)

interface NonceStore {
    fun load(): NonceSlots
    fun save(slots: NonceSlots)
}

/**
 * One-time handoff nonces generated by Aira. When any one is used, all of them are invalidated and a new [NonceSlots.resume] is issued to the helper that was accepted;
 * they are stored so that after the Aira process is killed, a still-living helper handing over again with it is recognised by the new process.
 * [clock] measures the validity of the start nonce (since boot), [wallClock] measures the validity of the "start from a computer" nonce.
 */
class HandoffNonces(
    private val store: NonceStore,
    private val clock: () -> Long,
    private val wallClock: () -> Long = clock,
    private val random: () -> String = ::randomNonce,
) {
    @Synchronized
    fun issueLaunch(): String = random().also { store.save(store.load().copy(launch = it, launchAt = clock())) }

    /**
     * The nonce written into the "start from a computer" script. If the one in hand is still fresh (more than half its validity is left) keep using it, so that it is not replaced while the computer is running the script;
     * otherwise issue a new one. Like other nonces it is invalidated once used (see [accept]).
     */
    @Synchronized
    fun usbNonce(): String {
        val s = store.load()
        val age = wallClock() - s.usbAt
        if (s.usb != null && age in 0..USB_TTL_MS / 2) return s.usb
        return random().also { store.save(s.copy(usb = it, usbAt = wallClock())) }
    }

    @Synchronized
    fun matches(nonce: String?): Boolean {
        if (nonce == null) return false
        val s = store.load()
        val age = clock() - s.launchAt
        // The start nonce is valid only during the handoff wait period; those not used expire
        val launch = s.launch?.takeIf { age in 0..LAUNCH_TTL_MS }
        // The nonce in the script waits for the user to plug in the cable and run the command, so it is given longer; expired or a clock going backwards is not accepted
        val usb = s.usb?.takeIf { wallClock() - s.usbAt in 0..USB_TTL_MS }
        return same(nonce, s.resume) or same(nonce, launch) or same(nonce, usb)
    }

    /** If the nonce is right, use it up and return the newly issued nonce; if not, return null. */
    @Synchronized
    fun accept(nonce: String?): String? {
        if (!matches(nonce)) return null
        return random().also { store.save(NonceSlots(resume = it)) }
    }

    private val _resets = MutableStateFlow(0)
    /** The number of times the nonces were all invalidated ([clear]): a change means the nonces written out (such as the one in the script) can no longer be used. */
    val resets: StateFlow<Int> = _resets.asStateFlow()

    @Synchronized
    fun clear() {
        store.save(NonceSlots())
        _resets.value++
    }

    private fun same(a: String, b: String?) =
        b != null && MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    companion object {
        /** Covers the total time of the app keeping the stream open waiting for the handoff plus the engine waiting another round for the handoff. */
        const val LAUNCH_TTL_MS = 30_000L
        /**
         * Validity of the "start from a computer" nonce: after the script is written, the user may plug in the cable and run the command only after a while (or run it again after a restart).
         * Aira rewrites the script every time it opens, cannot see the helper, or opens the guide page, so one that is half used is replaced by a new one.
         */
        const val USB_TTL_MS = 24 * 60 * 60_000L
        private val rng = SecureRandom()
        fun randomNonce(): String = ByteArray(32).also(rng::nextBytes).joinToString("") { "%02x".format(it) }
    }
}

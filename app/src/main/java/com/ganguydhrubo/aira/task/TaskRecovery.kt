package com.ganguydhrubo.aira.task

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.ganguydhrubo.aira.settings.KeyCipher
import com.ganguydhrubo.aira.settings.KeystoreKeyCipher
import com.ganguydhrubo.aira.shell.IAiraShell
import com.ganguydhrubo.aira.cap.phone.shell.AppAudioKey
import com.ganguydhrubo.aira.cap.phone.shell.SharedShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** A persisted set of "original values"; a null value means that item did not exist originally. [load] returns null when there is no record. */
interface MarkerStore {
    fun load(): Map<String, String?>?
    fun save(values: Map<String, String?>)
    fun clear()
}

/** Stored in SharedPreferences, committed synchronously: it must be written to disk before the system state is changed. */
class PrefsMarker(private val prefs: SharedPreferences, private val name: String) : MarkerStore {
    override fun load(): Map<String, String?>? {
        val keys = prefs.getStringSet("$name.keys", null) ?: return null
        return keys.associateWith { prefs.getString("$name.v.$it", null) }
    }

    override fun save(values: Map<String, String?>) {
        val e = prefs.edit()
        clearInto(e)
        e.putStringSet("$name.keys", values.keys.toSet())
        values.forEach { (k, v) -> e.putString("$name.v.$k", v) }
        e.commit()
    }

    override fun clear() {
        prefs.edit().also { clearInto(it) }.commit()
    }

    private fun clearInto(e: SharedPreferences.Editor) {
        prefs.all.keys.filter { it.startsWith("$name.") }.forEach { e.remove(it) }
    }
}

/** The shell capability needed for muting. The parameter is the mute key (see [AppAudioKey]): for the original copy it is the package name, and for the copy in another user it carries the user ID. */
interface AudioPort {
    /** The current PLAY_AUDIO mode; returns null if it cannot be read. */
    fun mode(packageName: String): String?
    fun mute(packageName: String): Boolean
    fun setMode(packageName: String, mode: String): Boolean
}

class ShellAudio(private val shell: IAiraShell) : AudioPort {
    override fun mode(packageName: String): String? = runCatching {
        val (pkg, user) = AppAudioKey.parse(packageName) ?: return null
        if (user == null) shell.getAudioMode(pkg) else shell.getAudioModeInUser(pkg, user)
    }.getOrNull()

    override fun mute(packageName: String): Boolean = runCatching {
        val (pkg, user) = AppAudioKey.parse(packageName) ?: return false
        if (user == null) shell.setAudioMuted(pkg, true) else shell.setAudioMutedInUser(pkg, user, true)
    }.getOrDefault(false)

    override fun setMode(packageName: String, mode: String): Boolean = runCatching {
        // A key in the wrong format is treated as restored: keeping it could not be restored anyway
        val (pkg, user) = AppAudioKey.parse(packageName) ?: return true
        if (user == null) shell.setAudioMode(pkg, mode) else shell.setAudioModeInUser(pkg, user, mode)
    }.getOrDefault(false)
}

/**
 * Turn off the target app's sound during the task. Before muting, write the original mode into a persistent record: the shell service ends together with the Aira process,
 * and the original value in its memory is lost, so only this record lets it be restored at the next start.
 */
class AudioMute(private val port: AudioPort, private val store: MarkerStore) {
    @Synchronized
    fun mute(packageName: String): Boolean {
        val saved = store.load().orEmpty()
        if (packageName !in saved) {
            val prior = port.mode(packageName) ?: return false
            store.save(saved + (packageName to prior))
        }
        return port.mute(packageName)
    }

    /** Restore only one app (so it can make sound when the user takes over); if it cannot be restored it stays in the record. One that was never muted counts as restored. */
    @Synchronized
    fun restore(packageName: String): Boolean {
        val saved = store.load().orEmpty()
        if (packageName !in saved) return true
        if (!port.setMode(packageName, saved[packageName] ?: "default")) return false
        val left = saved - packageName
        if (left.isEmpty()) store.clear() else store.save(left)
        return true
    }

    /** Restore all apps in the record; ones that cannot be restored stay in the record to be tried next time. */
    @Synchronized
    fun restoreAll(setMode: (String, String) -> Boolean = port::setMode): Boolean {
        val saved = store.load() ?: return true
        val left = saved.filterNot { (pkg, mode) -> setMode(pkg, mode ?: "default") }
        if (left.isEmpty()) store.clear() else store.save(left)
        return left.isEmpty()
    }
}

/**
 * An encrypted backup of the user's original clipboard text (and the text Aira put in) while Aira borrows the clipboard to paste: when the shell process is killed together with Aira,
 * the original clipboard in its memory is gone, and at the next start only this backup can give the user's content back. It is encrypted with [cipher] and stored as one piece of text, and deleted after restoring.
 */
class ClipBackup(private val read: () -> String?, private val write: (String?) -> Unit, private val cipher: KeyCipher) {
    fun save(original: String, ours: String) {
        val plain = buildJsonObject { put("original", original); put("ours", ours) }.toString().toByteArray()
        write(Base64.getEncoder().encodeToString(cipher.encrypt(plain)))
    }

    /** (original text, the text Aira put in); null when there is no backup or it cannot be decrypted (the key has changed). */
    fun load(): Pair<String, String>? = runCatching {
        val data = read() ?: return null
        val o = Json.parseToJsonElement(String(cipher.decrypt(Base64.getDecoder().decode(data)))).jsonObject
        o.getValue("original").jsonPrimitive.content to o.getValue("ours").jsonPrimitive.content
    }.getOrNull()

    fun clear() = write(null)
}

/**
 * Restores, at the next start, the system changes left behind after Aira exits abnormally (app mute, and the clipboard temporarily swapped during pasting).
 * The mute record has one copy per task (by [TaskRun.key]), and when several tasks run at the same time each records its own packages.
 * Changes made during a task are wrapped up by the task itself, and recovery handles only those that nobody wraps up: the records of tasks still running ([live]) are not touched,
 * and while any task is running the clipboard is not restored either (it may be borrowing the clipboard to paste at that time).
 * One is built by the app and given through [Owner] ([live] must be shared among the tasks); while waiting for the helper it uses the process-wide shared [sharedShell].
 */
class TaskRecovery(context: Context, private val sharedShell: SharedShell) {
    private val app = context.applicationContext
    private val clipCipher by lazy { KeystoreKeyCipher(CLIP_KEY_ALIAS) }

    /** Shared by recovery and the registration at task start, so the two never interleave. */
    val lock = Mutex()

    /** Tasks still running; empty after the process is killed, and then all records belong to recovery. */
    private val live = ConcurrentHashMap.newKeySet<String>()

    fun audioMute(shell: IAiraShell, runKey: String) = AudioMute(ShellAudio(shell), marker(runKey))

    private fun marker(runKey: String) = PrefsMarker(prefs(), "${MUTED}_$runKey")

    /** All existing mute record names (including the old version's one). */
    private fun markerNames(): List<String> =
        prefs().all.keys.filter { it.startsWith(MUTED) && it.endsWith(".keys") }.map { it.removeSuffix(".keys") }

    private fun liveNames() = live.mapTo(HashSet()) { "${MUTED}_$it" }

    fun pending(): Boolean =
        markerNames().any { it !in liveNames() } || (live.isEmpty() && prefs().getBoolean(CLIP_HELD, false))

    /** Task start: first restore leftovers that nobody wrapped up, then register as running. */
    suspend fun beginRun(shell: IAiraShell, runKey: String) = lock.withLock {
        withContext(Dispatchers.IO) { recoverWith(shell) }
        live += runKey
    }

    /** Called after the task wraps up (its own mute already restored); ones not restored stay in the record, and recovery handles them next time. */
    fun endRun(runKey: String) {
        live -= runKey
    }

    /** During pasting the clipboard belongs to Aira; if the process ends in that time, at the next start let the shell give the user's original clipboard back. */
    fun markClipHeld(held: Boolean) {
        prefs().edit().putBoolean(CLIP_HELD, held).apply { if (!held) remove(CLIP_BACKUP) }.commit()
    }

    private fun clipBackup() = ClipBackup(
        { prefs().getString(CLIP_BACKUP, null) },
        { v -> prefs().edit().apply { if (v == null) remove(CLIP_BACKUP) else putString(CLIP_BACKUP, v) }.commit() },
        clipCipher,
    )

    /** Keep a backup after the clipboard swap succeeds; if encryption fails, keep none (only the restore after the process is killed is lost). */
    fun saveClip(original: String, ours: String) {
        runCatching { clipBackup().save(original, ours) }.onFailure { Log.w(TAG, "clipboard backup not saved", it) }
    }

    /** Call it when [lock] is already held. */
    fun recoverWith(shell: IAiraShell) {
        val records = markerNames().associateWith { PrefsMarker(prefs(), it) }
        if (!restoreRuns(records, ShellAudio(shell), liveNames())) Log.w(TAG, "muted apps not restored yet")
        if (live.isNotEmpty()) return
        // If the shell process is still there, restore the original clipboard it remembers (it does nothing if the user has already replaced the clipboard);
        // if the shell was also killed, restore from the encrypted backup; both steps swap only when the clipboard is still Aira's
        val inShell = runCatching { shell.restoreClip() }.getOrDefault(false)
        val fromBackup = restoreClip(clipBackup()) { o, u -> shell.restoreClipText(o, u) }
        if (inShell && fromBackup) markClipHeld(false)
    }

    /**
     * Called at start: if there are leftover changes, wait for the built-in helper to connect and restore; if it does not come, leave it until next time.
     * It does not hold the lock while waiting for the helper, so new tasks do not wait along; after getting the lock it confirms once more whether leftovers remain.
     */
    suspend fun recover() {
        if (!pending()) return
        val connection = sharedShell.acquire()
        try {
            val shell = withTimeoutOrNull(SHELL_WAIT_MS) { connection.shell.filterNotNull().first() } ?: return
            lock.withLock { if (pending()) recoverWith(shell) }
        } finally {
            sharedShell.release()
        }
    }

    private fun prefs() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Gives the Application, the one in the process. */
    interface Owner {
        val taskRecovery: TaskRecovery
    }

    companion object {
        private const val TAG = "AiraTask"
        private const val PREFS = "task_recovery"
        private const val SHELL_WAIT_MS = 60_000L
        private const val CLIP_HELD = "clip_held"
        private const val CLIP_BACKUP = "clip_backup"
        private const val CLIP_KEY_ALIAS = "aira-clip-backup"
        /** The mute record name of each task is muted_<task key>; the old version had only one, named muted, and it is restored as usual. */
        private const val MUTED = "muted"

        fun of(context: Context): TaskRecovery = (context.applicationContext as? Owner)?.taskRecovery
            ?: error("the Application (${context.applicationContext.javaClass.name}) must implement TaskRecovery.Owner to give the task recovery")

        /** Restore all mutes in [records] (record name -> record) that do not belong to [live]; returns true if all were restored. */
        fun restoreRuns(records: Map<String, MarkerStore>, port: AudioPort, live: Set<String>): Boolean {
            // Try only once for the same original value of the same package and user. If a different original value is met, still restore in record order.
            val attempts = HashMap<String, Pair<String, Boolean>>()
            return records.filterKeys { it !in live }.values.map { store ->
                AudioMute(port, store).restoreAll { pkg, mode ->
                    val previous = attempts[pkg]
                    if (previous?.first == mode) previous.second
                    else port.setMode(pkg, mode).also { attempts[pkg] = mode to it }
                }
            }.all { it }
        }

        /** Give the user's original clipboard back from the backup; delete the backup only when it has been restored, the user has copied something else, or there is no backup, and when it cannot be read leave it for next time. */
        fun restoreClip(backup: ClipBackup, restore: (original: String, ours: String) -> Boolean): Boolean {
            val (original, ours) = backup.load() ?: return true.also { backup.clear() }
            return runCatching { restore(original, ours) }
                .onSuccess { finished -> if (finished) backup.clear() }
                .getOrDefault(false)
        }
    }
}

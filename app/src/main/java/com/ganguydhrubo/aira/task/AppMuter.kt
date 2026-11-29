package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.cap.phone.shell.AppAudioKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Keep apps on Aira's screen silent during a task. PLAY_AUDIO is set per "package + user" ([AppAudioKey]); the original and another copy (clone, work profile) are muted separately.
 *
 * - [beforeOpen]: when Aira is about to launch an app, mute it before the launch is sent so the first few seconds are silent; if this step fails it is not reported yet, and is tried again once the app really opens.
 * - [opened]: an app appears on Aira's screen (the launch target, or opened from another app, or another copy comes to the top): mute it if not yet muted; if it cannot be muted, record it as "may make sound".
 * - [notOpened]: the launch was refused (not installed, the user is using it...); one that was muted early but did not open is restored at once, so it is not silent for nothing during the task.
 * - [release]: when the user takes over, give this app's sound back; a later [opened] mutes it again.
 * - [unmute]: the user explicitly restores sound; for the rest of this task it is not muted automatically, and stays audible even after the takeover is handed back.
 * - [muteAgain]: the user explicitly mutes again (the reverse of [unmute]); it skips the automatic mute rules, and after muting it goes back to automatic management.
 *
 * Not touched: Aira itself; system packages with no launcher entry (system UI, pickers, permission dialogs, which would take system sound with them if muted);
 * anything the user can see on the home screen right now (muting works per package, so the user's own copy would be silent too). When muting is turned off in settings, nothing is muted.
 * At the end, [AudioMute.restoreAll] restores everything together, including what was muted midway through the task.
 */
class AppMuter(
    private val audio: AudioMute,
    /** Settings > task running "mute opened apps"; read fresh each time, so turning it off midway counts. */
    private val enabled: () -> Boolean,
    /** Whether this package can be muted (see the first two items of "Not touched" in the class description). */
    private val mutable: (packageName: String) -> Boolean,
    /** This package ([user] copy, null for the original) is visible on the home screen right now. */
    private val onMainScreen: (packageName: String, user: Int?) -> Boolean,
    /** Should have been muted but was not: task progress shows "this app may make sound". */
    private val failed: (packageName: String) -> Unit,
) {
    /** Keys already muted (not yet restored) in this task. */
    private val muted = HashSet<String>()

    /** Keys muted before launch and not yet seen opening: used to restore them if the launch is refused. */
    private val early = HashSet<String>()

    /** Keys whose sound the user explicitly restored; they are not muted automatically again in this task. */
    private val unmuted = HashSet<String>()

    /** Keys whose sound the user explicitly restored and that have not been muted again; the small window's sound button uses this to show its direction, reflecting only real audio records. */
    private val _userUnmuted = MutableStateFlow<Set<String>>(emptySet())
    val userUnmuted: StateFlow<Set<String>> = _userUnmuted.asStateFlow()

    @Synchronized
    fun beforeOpen(packageName: String, user: Int?) {
        val key = AppAudioKey.of(packageName, user)
        if (key in muted || key in unmuted || !wanted(packageName) || onMainScreen(packageName, user)) return
        if (audio.mute(key)) {
            muted += key
            early += key
        }
    }

    @Synchronized
    fun opened(packageName: String, user: Int?) {
        val key = AppAudioKey.of(packageName, user)
        early -= key
        if (key in muted || key in unmuted || !wanted(packageName)) return
        // The user is using it on the home screen: do not mute, and say honestly that it may make sound
        if (onMainScreen(packageName, user) || !audio.mute(key)) {
            failed(packageName)
            return
        }
        muted += key
    }

    @Synchronized
    fun notOpened(packageName: String, user: Int?) {
        val key = AppAudioKey.of(packageName, user)
        if (!early.remove(key)) return
        if (audio.restore(key)) muted -= key
    }

    /** Restore one app's sound (user takes over); returns false if it cannot be restored, and it stays in the records to be tried again at the end. */
    @Synchronized
    fun release(packageName: String, user: Int?): Boolean {
        val key = AppAudioKey.of(packageName, user)
        early -= key
        if (!audio.restore(key)) return false
        muted -= key
        return true
    }

    /**
     * The user explicitly restores sound. After success this task no longer mutes it automatically; on failure the mute and the persistent record are kept,
     * a repeated tap can retry, and the restoreAll at task end can still restore it.
     */
    @Synchronized
    fun unmute(packageName: String, user: Int?): Boolean {
        val key = AppAudioKey.of(packageName, user)
        if (!audio.restore(key)) return false
        early -= key
        muted -= key
        unmuted += key
        _userUnmuted.value = unmuted.toSet()
        return true
    }

    /**
     * The user explicitly mutes again (the reverse of the small window's action). It skips the automatic mute rules: explicit intent comes first, so apps visible on the home screen are muted too.
     * After success it goes back to automatic management, consistent with the mute ledger and restored as usual at the end; on failure the restore state is kept so it can be retried.
     */
    @Synchronized
    fun muteAgain(packageName: String, user: Int?): Boolean {
        val key = AppAudioKey.of(packageName, user)
        if (!audio.mute(key)) return false
        early -= key
        unmuted -= key
        muted += key
        _userUnmuted.value = unmuted.toSet()
        return true
    }

    private fun wanted(packageName: String) = enabled() && mutable(packageName)
}

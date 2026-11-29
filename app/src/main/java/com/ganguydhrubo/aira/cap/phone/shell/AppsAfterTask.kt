package com.ganguydhrubo.aira.cap.phone.shell

/**
 * What happens to the apps on Aira's display when a task ends (rules on the shell side, no system interfaces touched, directly unit-tested).
 *
 * By default kept: moved to the main screen and arranged at the very back, so the user can see in recents that it stays on the page where Aira finished, and the next time Aira opens it it continues on that page.
 * Ones making sound now (playing audio or video) are closed by default, so they do not suddenly ring when muting is restored at task end. What the model marked per the user's words ([keep] / [close])
 * takes priority over the default. Aira's own pages and pages that are not ordinary app pages (home, recents and the like) always close with the display.
 */
object AppsAfterTask {
    /** Why a task's fate was decided this way; [wire] goes into the result and the run record. */
    enum class Why(val wire: String) {
        /** Marked by the model. */
        Marked("marked"),
        /** Making sound now. */
        Playing("playing"),
        /** Whether it is making sound cannot be read, and Aira is muting it: restoring the mute might suddenly ring, so it is treated as making sound. */
        PlaybackUnknown("playback_unknown"),
        /** Default: keep. */
        Default("default"),
        /** Aira's own page. */
        Own("aira"),
        /** Not an ordinary app page. */
        NotApp("not_app"),
        /** This system cannot move tasks, so it closes with the display as before. */
        MoveUnsupported("move_not_supported"),
        /** After moving to the main screen it was still visible at the timeout: it cannot stay in front of the user, so it is moved back to Aira's display and closed with it. */
        StillInFront("still_in_front"),
    }

    /**
     * A task on the display: [keys] is the key made from the package its page belongs to (see [keyOf]), [playing] is null when unreadable,
     * [muted] means Aira is muting it now (restored at wrap-up).
     */
    data class Task(val id: Int, val keys: List<String>, val standard: Boolean, val own: Boolean, val playing: Boolean?, val muted: Boolean = false)

    data class Fate(val task: Task, val keep: Boolean, val why: Why) {
        val key: String get() = task.keys.firstOrNull().orEmpty()
    }

    /** Key: the original copy (in Aira's user) is just the package name, another copy is package@user, the same notation as the mute records ([AppAudioKey]). */
    fun keyOf(packageName: String, userId: Int, myUser: Int): String =
        AppAudioKey.of(packageName, userId.takeIf { it != myUser && it >= 0 })

    /** The keys the model marked converted to the same notation: one written as another copy in Aira's user equals the original copy; ones in a bad format are dropped. */
    fun normalize(keys: Array<String>?, myUser: Int): Set<String> = keys.orEmpty().mapNotNull { k ->
        AppAudioKey.parse(k)?.let { (pkg, user) -> AppAudioKey.of(pkg, user?.takeIf { it != myUser }) }
    }.toSet()

    fun decide(tasks: List<Task>, keep: Set<String>, close: Set<String>): List<Fate> = tasks.map { t ->
        when {
            t.own -> Fate(t, false, Why.Own)
            !t.standard -> Fate(t, false, Why.NotApp)
            t.keys.any { it in close } -> Fate(t, false, Why.Marked)
            t.keys.any { it in keep } -> Fate(t, true, Why.Marked)
            t.playing == true -> Fate(t, false, Why.Playing)
            // Cannot read whether it is making sound: ones not muted are kept (if it were to make sound it would already have, and wrap-up changes nothing); muted ones are treated as making sound, so they do not suddenly ring on restore
            t.playing == null && t.muted -> Fate(t, false, Why.PlaybackUnknown)
            else -> Fate(t, true, Why.Default)
        }
    }

    /**
     * A second look after moving: ones not marked keep that start making sound now are changed to close (once the mute is restored they would ring). Ones marked keep stay.
     */
    fun recheck(fate: Fate, playingNow: Boolean?): Fate =
        if (fate.keep && fate.why != Why.Marked && playingNow == true) fate.copy(keep = false, why = Why.Playing) else fate

    /**
     * The uids playing in `dumpsys audio`: one line per player `AudioPlaybackConfiguration piid:.. u/pid:<uid>/<pid> state:started ..`.
     * Null when it cannot be recognised as the audio service's output (no playback records section), which the caller treats as "unreadable".
     */
    fun playingUids(dumpsys: String): Set<Int>? {
        if (!dumpsys.contains(PLAYBACK_SECTION)) return null
        return dumpsys.lineSequence().filter { "AudioPlaybackConfiguration" in it }
            .mapNotNull { PLAYER.find(it) }
            .filter { it.groupValues[2] == "started" }
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .filter { it >= 0 }
            .toSet()
    }

    /** The item closed in the result: key: reason. */
    fun closedEntry(f: Fate): String = "${f.key}:${f.why.wire}"

    /**
     * One line of diagnostic info: only counts, no package names (diagnostics do not write what is installed or what was opened).
     * Such as "kept 1, closed 1 (playing 1)", "closed 2 (move not supported)", "none".
     */
    fun diagnosticsLine(kept: Int, closed: List<String>, note: String?): String {
        if (kept == 0 && closed.isEmpty()) return note?.let { "none ($it)" } ?: "none"
        val reasons = closed.map { it.substringAfterLast(':') }.groupingBy { it }.eachCount()
            .entries.sortedBy { it.key }.joinToString(", ") { "${it.key.replace('_', ' ')} ${it.value}" }
        val parts = listOfNotNull(
            "kept $kept".takeIf { kept > 0 },
            if (closed.isEmpty()) null else "closed ${closed.size}" + (if (reasons.isEmpty()) "" else " ($reasons)"),
        )
        return parts.joinToString(", ") + (note?.let { "; $it" } ?: "")
    }

    // Bundle of finishDisplay
    const val KEY_KEPT = "kept"
    const val KEY_CLOSED = "closed"
    const val KEY_NOTE = "note"

    /** The words written into note when moving is not possible. */
    const val NOTE_MOVE_UNSUPPORTED = "move not supported"
    const val NOTE_PLAYBACK_UNKNOWN = "playback unknown"
    /** After the move a task stayed visible and was not kept. */
    const val NOTE_STILL_IN_FRONT = "still visible on main, closed"
    /** Prefixed with a count: moved but unhiding did not succeed, not visible in recents, and the next time the same copy is opened it is moved back to complete it. */
    const val NOTE_LEFT_HIDDEN = "left hidden on main"
    /** The main screen's task list cannot be read, so it was not verified whether what was kept has retreated to the back. */
    const val NOTE_SETTLE_UNKNOWN = "behind check unavailable"

    // AudioPlaybackConfiguration.PLAYER_STATE_STARTED
    const val PLAYER_STATE_STARTED = 2
    private const val PLAYBACK_SECTION = "PlaybackActivityMonitor"
    private val PLAYER = Regex("""u/pid:(-?\d+)/-?\d+\s+state:(\w+)""")
}

package com.ganguydhrubo.aira.settings

import android.content.Context
import com.ganguydhrubo.aira.core.run.PauseFlag
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persistent "Pause Aira" flag, one per process. It is the single source of truth: the task service, schedules, channels, tasks from the computer, workflows,
 * the built-in assistant's watchdog and handoff, auto-repair and pairing notifications all only read it ([paused]) and never keep their own copy; the built-in assistant's Paused state is just a projection of it.
 * It changes only through [set]: write to disk synchronously first, update the in-memory value only after that succeeds, so if the process is killed at any time, the restart reads the last value that was written.
 * [set] waits for the disk, so do not call it on the main thread (the pause page switches to the IO thread via [com.ganguydhrubo.aira.task.AiraPauseControl]).
 */
class AiraPause internal constructor(initial: Boolean, private val persist: (Boolean) -> Boolean) : PauseFlag {
    private val _state = MutableStateFlow(initial)
    /** For places that must follow changes (the UI, and auto-repair's "can I act right now" check). */
    val state: StateFlow<Boolean> = _state.asStateFlow()

    override fun paused(): Boolean = _state.value

    /** Returns false if the write fails; the in-memory value stays unchanged. */
    @Synchronized
    fun set(paused: Boolean): Boolean {
        if (_state.value == paused) return true
        if (!persist(paused)) return false
        _state.value = paused
        return true
    }

    companion object {
        private const val PREFS = "aira_pause"
        private const val KEY_PAUSED = "paused"

        @Volatile private var instance: AiraPause? = null

        fun get(context: Context): AiraPause = instance ?: synchronized(this) {
            instance ?: run {
                val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                AiraPause(prefs.getBoolean(KEY_PAUSED, false)) { prefs.edit().putBoolean(KEY_PAUSED, it).commit() }
            }.also { instance = it }
        }
    }
}

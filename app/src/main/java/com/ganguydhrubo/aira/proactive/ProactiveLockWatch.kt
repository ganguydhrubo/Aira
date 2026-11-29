package com.ganguydhrubo.aira.proactive

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The proactive feature's own lock state: when the screen is off, the phone is not woken once for this feature.
 *
 * State is read from the system every time ([read]: whether the screen is on, whether the lock screen is showing); the SCREEN_OFF / SCREEN_ON / USER_PRESENT broadcasts are only
 * "look again" hints, forwarded by [ProactiveRuntime] to call [refresh]. While the screen is off it only waits for broadcasts and does nothing on a timer.
 * The only thing to poll is "on but the lock screen is still showing": some unlock paths send USER_PRESENT first and the lock screen leaves a little later, with no broadcast after that
 * (see the note on [com.ganguydhrubo.aira.task.LockState]). Only when this state is read, and while watching (after [start]),
 * read again every [POLL_MS]; reading anything else (screen off or already unlocked) stops the polling. Whether to poll is decided by the pure function [shouldPoll].
 *
 * All methods must be called on the serial coroutine of [scope] (broadcasts are also dropped there first), so no extra lock is added.
 */
internal class ProactiveLockWatch(private val read: () -> Reading, private val scope: CoroutineScope) {
    data class Reading(val interactive: Boolean, val keyguardLocked: Boolean) {
        val locked get() = !interactive || keyguardLocked
    }

    private var active = false
    private val _locked = MutableStateFlow(true)
    /** Screen off or locked; not read before [start], treated as locked (better to read less). */
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    /** The polling in progress; exists only while "watching, screen on, lock screen still showing". Tests look at it. */
    internal var pollJob: Job? = null
        private set

    /** Start watching: read once. */
    fun start() {
        active = true
        refresh()
    }

    /** Stop watching: stop the polling; [refresh] still reads afterwards, but no longer starts polling. */
    fun stop() {
        active = false
        cancelPoll()
    }

    /** Read once from the system, and decide from what was read whether to start or stop the polling. */
    fun refresh() {
        val r = read()
        _locked.value = r.locked
        if (!shouldPoll(active, r)) cancelPoll()
        else if (pollJob?.isActive != true) pollJob = scope.launch { poll() }
    }

    /** When the polling itself reads that it should no longer poll, it exits directly without cancelling itself through [refresh]. */
    private suspend fun poll() {
        while (true) {
            delay(POLL_MS)
            val r = read()
            _locked.value = r.locked
            if (!shouldPoll(active, r)) {
                pollJob = null
                return
            }
        }
    }

    private fun cancelPoll() {
        pollJob?.cancel()
        pollJob = null
    }

    companion object {
        const val POLL_MS = 500L

        /** Poll only while watching, screen on and lock screen still showing; never poll when the screen is off (wait for SCREEN_ON). */
        fun shouldPoll(active: Boolean, r: Reading): Boolean = active && r.interactive && r.keyguardLocked
    }
}

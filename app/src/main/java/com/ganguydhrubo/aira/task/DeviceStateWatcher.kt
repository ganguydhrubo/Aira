package com.ganguydhrubo.aira.task

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.view.Display
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Device state: whether the home screen cannot be operated (screen off or locked), and whether the Agent's app task has been moved to the home screen by the user.
 * After the screen turns off the system discards injected touches, so screen off is also treated as "locked".
 */
class DeviceStateWatcher(
    context: Context,
    private val topTaskId: (displayId: Int) -> Int,
) {
    private val appContext = context.applicationContext
    private val power = appContext.getSystemService(PowerManager::class.java)
    private val keyguard = appContext.getSystemService(KeyguardManager::class.java)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = LockState({ LockState.Reading(power.isInteractive, keyguard.isKeyguardLocked, keyguard.isDeviceLocked) }, scope)
    val locked: StateFlow<Boolean> = lock.locked

    // Broadcasts are only a signal to "look again"; the state itself is read from the system every time, not inferred from broadcast order
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            lock.refresh()
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            appContext.registerReceiver(receiver, filter)
        }
        lock.refresh() // changes between before and after registration
    }

    /**
     * Poll the top task of both screens: if [taskId] is not on top of the virtual screen but is on top of the home screen, the user moved it away.
     * Each "moved away" is reported only once; if it is moved back and then moved away again, it is reported again. If the query fails (shell disconnected), skip this round.
     */
    fun taskMovedAway(displayId: Int, taskId: Int): Flow<Unit> = flow {
        var away = false
        while (true) {
            val now = runCatching {
                isMovedAway(topTaskId(displayId), topTaskId(Display.DEFAULT_DISPLAY), taskId)
            }.getOrNull()
            if (now != null) {
                if (now && !away) emit(Unit)
                away = now
            }
            delay(POLL_MS)
        }
    }

    /** Re-read right after this process finishes waking/unlocking, without waiting for the next system broadcast. */
    fun refresh() = lock.refresh()

    fun close() {
        runCatching { appContext.unregisterReceiver(receiver) }
        scope.cancel()
    }

    companion object {
        const val POLL_MS = 500L

        internal fun isMovedAway(agentTop: Int, mainTop: Int, taskId: Int) =
            taskId >= 0 && agentTop != taskId && mainTop == taskId
    }
}

/**
 * Whether the home screen cannot be operated (screen off or locked). Re-read once when a broadcast arrives; but on unlock the system first sends USER_PRESENT,
 * and [android.app.KeyguardManager.isKeyguardLocked] only changes after the lock screen has really gone away, so what is read at that moment is still "locked",
 * and no broadcast follows. So whenever someone is watching this state and the last reading was still "locked" (screen off is also a kind of locked),
 * it is re-read every [DeviceStateWatcher.POLL_MS] until unlocked is read. It is also re-read while the screen is off: SCREEN_ON / USER_PRESENT
 * are sometimes not sent on some ROMs, and if it only waited for broadcasts, no event would trigger a re-read after the screen turns on and unlocks, and the task would stay at "waiting for you to unlock the phone" forever (#638).
 * The polling criterion uses [Reading.locked] (= screen off or deviceLocked), not keyguardLocked: on some ROMs the lock screen
 * goes away before the device unlock state does (keyguardLocked is already false while deviceLocked is still true), and looking only at keyguardLocked would stop polling too early,
 * leaving the task stuck at "waiting for you to unlock the phone" (#590 / #627).
 */
internal class LockState(private val read: () -> Reading, scope: CoroutineScope) {
    data class Reading(val interactive: Boolean, val keyguardLocked: Boolean, val deviceLocked: Boolean) {
        /**
         * The lock decision uses [android.app.KeyguardManager.isDeviceLocked] (whether the device is really locked by a PIN/pattern/password),
         * not [android.app.KeyguardManager.isKeyguardLocked]. The latter still reports true on some ROMs (such as HyperOS) after unlock,
         * which left the task stuck at "waiting for you to unlock the phone" (#590). Swipe unlock (no credential) does not count as "locked", and the task can swipe it away itself.
         * [keyguardLocked] is still kept, only to judge whether the lock screen is still going away (whether to keep polling and re-reading).
         */
        val locked get() = !interactive || deviceLocked
    }

    @Volatile private var last = read()
    private val _locked = MutableStateFlow(last.locked)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    fun refresh() {
        last = read()
        _locked.value = last.locked
    }

    init {
        scope.launch {
            _locked.subscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { watched ->
                if (watched) {
                    refresh() // re-read once as soon as the subscription starts, so a stale value that stopped updating (a missed screen-on/unlock) does not live one more polling period
                    while (watched) {
                        delay(DeviceStateWatcher.POLL_MS)
                        if (last.locked) refresh()
                    }
                }
            }
        }
    }
}

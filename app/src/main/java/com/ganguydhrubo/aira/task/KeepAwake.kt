package com.ganguydhrubo.aira.task

import android.content.Context
import android.os.PowerManager
import com.ganguydhrubo.aira.core.agent.TaskState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

interface WakeLockPort {
    fun acquire()
    fun release()
}

/**
 * Keep the screen from turning off while a task runs: hold a screen wake lock, change no system setting and no brightness.
 * After the screen turns off the system discards injected touches and then locks, so the screen must not turn off by itself while the Agent works;
 * but when the user is not operating, the screen need not be fully bright, and it dims as usual at the system timeout (see [ScreenWakeLock]).
 *
 * Held only while Running (including waiting for another task to finish with an app) and while queued behind other tasks waiting for a virtual screen. While waiting for takeover/answer/continue/unlock the screen need not stay on for the Agent,
 * so it is released after [GRACE_MS] more (the user is probably about to deal with it, so do not let the screen go off in front of them), and held again when the task keeps running.
 * Released at once on finish, failure or cancel. The lock goes with the process: the system takes it back when Aira exits abnormally, so no persistent recovery is needed.
 * The user can still turn the screen off with the power button (no ACQUIRE_CAUSES_WAKEUP), and then the gate makes the task wait for unlock.
 *
 * The task's CPU lock ([CpuWakeLock]) uses the same rules, only with keepThroughEnd: held from the start of the run to the end of the task (result delivered, ledger written),
 * and while waiting for you it is likewise let go after the grace period, so a task waiting for an answer does not hold the CPU all night.
 */
class KeepAwake(
    private val lock: WakeLockPort,
    private val scope: CoroutineScope,
    /** Keep holding in the final state (and the Idle before the run starts) until [close]: the CPU lock must last until the result is delivered and the schedule ledger is written; the screen lock does not need it. */
    private val keepThroughEnd: Boolean = false,
) {
    private var held = false
    private var pendingRelease: Job? = null
    private var closed = false

    @Synchronized
    fun onState(state: TaskState) {
        if (closed) return
        when (state) {
            is TaskState.Running -> hold()
            // Queued behind other tasks waiting for a virtual screen: still working and needs no action from you, so keep holding;
            // if it were let go after the grace period, the screen could turn off on the spot when that other task ends and releases its share, and when the screen is then built and work starts it could only wait for unlock
            is TaskState.Held -> if (state.reason.queued) hold() else releaseLater()
            TaskState.Idle, is TaskState.Succeeded, is TaskState.Failed, TaskState.Cancelled -> if (keepThroughEnd) hold() else release()
            else -> releaseLater()
        }
    }

    private fun hold() {
        pendingRelease?.cancel()
        pendingRelease = null
        if (!held) {
            lock.acquire()
            held = true
        }
    }

    private fun releaseLater() {
        if (held && pendingRelease == null) {
            pendingRelease = scope.launch {
                delay(GRACE_MS)
                synchronized(this@KeepAwake) {
                    pendingRelease = null
                    release()
                }
            }
        }
    }

    @Synchronized
    fun release() {
        pendingRelease?.cancel()
        pendingRelease = null
        if (held) {
            lock.release()
            held = false
        }
    }

    /** Task ends: release and ignore any state that arrives later (a late publish in a side coroutine must not take the lock again). */
    @Synchronized
    fun close() {
        closed = true
        release()
    }

    companion object {
        const val GRACE_MS = 30_000L
    }
}

/**
 * Several tasks share one screen lock: each task takes a [lease]; it is acquired when the first one holds it and released when the last one lets go.
 * Each lease remembers whether it has taken it, so acquiring or releasing twice does not count extra.
 */
class SharedWakeLock(private val lock: WakeLockPort) {
    private var count = 0

    fun lease(): WakeLockPort = object : WakeLockPort {
        private var held = false

        override fun acquire() {
            synchronized(this@SharedWakeLock) {
                if (held) return
                held = true
                if (count++ == 0) lock.acquire()
            }
        }

        override fun release() {
            synchronized(this@SharedWakeLock) {
                if (!held) return
                held = false
                if (--count == 0) lock.release()
            }
        }
    }
}

/**
 * The screen lock uses SCREEN_DIM_WAKE_LOCK: the screen stays on, and when the user has not touched the phone for a while the system dims it as usual,
 * and when the user touches it again it returns to the original brightness. It changes no system brightness and does not brighten. While dimmed the screen is still on and interactive,
 * so injected touches are still delivered; the Agent works on a separate virtual display, whose input is also unaffected by the home screen being bright or dim.
 * This kind of lock is marked deprecated (the window's FLAG_KEEP_SCREEN_ON is recommended), but when Aira runs tasks in the background it has no window of its own,
 * and a lock held by a foreground service still works.
 */
class ScreenWakeLock(context: Context) : WakeLockPort {
    private val lock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(LEVEL, "Aira:task")
        .apply { setReferenceCounted(false) }

    override fun acquire() = lock.acquire(MAX_HOLD_MS)
    override fun release() { if (lock.isHeld) lock.release() }

    companion object {
        /** Keep the screen on but let the system dim it on timeout. */
        @Suppress("DEPRECATION")
        const val LEVEL = PowerManager.SCREEN_DIM_WAKE_LOCK

        /** A safety upper limit in case some path misses a release; normally it is released by the task state. */
        private const val MAX_HOLD_MS = 6 * 60 * 60 * 1000L
    }
}

/**
 * CPU wake lock (PARTIAL_WAKE_LOCK): lets the task's network and inference keep going with the screen off and in Doze, without lighting the screen.
 * Like the screen lock, it is split by [SharedWakeLock] into one share per task and taken and released by task state (see keepThroughEnd of [KeepAwake]);
 * [MAX_HOLD_MS] is only a safety net for a missed release.
 */
class CpuWakeLock(context: Context, tag: String) : WakeLockPort {
    private val lock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag)
        .apply { setReferenceCounted(false) }

    override fun acquire() = lock.acquire(MAX_HOLD_MS)
    override fun release() { if (lock.isHeld) lock.release() }

    companion object {
        private const val MAX_HOLD_MS = 6 * 60 * 60 * 1000L
    }
}

/**
 * CPU wake between a scheduled dispatch and the task service taking over. After the alarm broadcast ends the system no longer keeps the CPU on for the app,
 * and the foreground service's onStartCommand and the task taking its own CPU lock both come after that: the dispatcher ([TaskService.startTrigger]) takes it first,
 * and the service lets go after handling this start (run, queue, or not starting because of pause/quit); if the service did not start, it lets go automatically at [HANDOFF_MS].
 * Only this one dispatch window needs holding, so there is one for the whole process and no counting: two in a row push the deadline back.
 */
internal object TriggerHandoffWake {
    private var lock: PowerManager.WakeLock? = null

    @Synchronized fun hold(context: Context) {
        val l = lock ?: context.applicationContext.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Aira:trigger-handoff")
            .apply { setReferenceCounted(false) }.also { lock = it }
        l.acquire(HANDOFF_MS)
    }

    @Synchronized fun release() { lock?.takeIf { it.isHeld }?.release() }

    const val HANDOFF_MS = 60_000L
}

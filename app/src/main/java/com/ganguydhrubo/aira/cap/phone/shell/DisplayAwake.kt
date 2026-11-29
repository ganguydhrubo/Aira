package com.ganguydhrubo.aira.cap.phone.shell

import java.lang.reflect.Method

/**
 * Keeps Aira's virtual display always lit. A display built with OWN_DISPLAY_GROUP (a trusted display from Android 13) is a display group of its own with its own screen-off timer;
 * injected input does not count as user activity, and if left alone the group sleeps when the screen-off time arrives: the picture is no longer composed, screenshots do not change, and taps get no response.
 * While the display exists it reports one user activity for it every [PERIOD_MS] (much shorter than the shortest screen-off time the system allows), and stops when the display is released.
 * When [poke] cannot report (the system has no per-display reporting interface) it does not try again, and the display is used as usual.
 */
internal class DisplayAwake(
    /** Reports one user activity for this display; returns false if it cannot report. */
    private val poke: (Int) -> Boolean,
    /** Runs once at once and then every [PERIOD_MS]; returns the way to stop it. */
    private val repeat: (Runnable) -> () -> Unit,
) {
    private val running = HashMap<Int, () -> Unit>()
    @Volatile private var unavailable = false

    fun start(displayId: Int) {
        if (unavailable) return
        val cancel = repeat(Runnable { if (!poke(displayId)) giveUp() })
        synchronized(running) { running.put(displayId, cancel) }?.invoke()
        // When the very first report fails giveUp may come before registration finishes: stop once more to be sure
        if (unavailable) stopAll()
    }

    fun stop(displayId: Int) {
        synchronized(running) { running.remove(displayId) }?.invoke()
    }

    fun stopAll() {
        synchronized(running) { running.values.toList().also { running.clear() } }.forEach { it() }
    }

    private fun giveUp() {
        unavailable = true
        stopAll()
    }

    companion object {
        const val PERIOD_MS = 4_000L
        // PowerManager.USER_ACTIVITY_EVENT_TOUCH
        const val EVENT_TOUCH = 2
        // Display.DEFAULT_DISPLAY_GROUP (a hidden constant)
        private const val DEFAULT_DISPLAY_GROUP = 0

        /**
         * Whether to report for this display: only when it really is a group of its own. Reporting to the default group (where the user's main screen is) would keep the user's main screen from ever going off.
         * [groupId] is null when unreadable, and then it goes by whether [ownGroupFlag] was passed when the display was built.
         */
        fun needed(flags: Int, ownGroupFlag: Int, groupId: Int?): Boolean =
            flags and ownGroupFlag != 0 && groupId != DEFAULT_DISPLAY_GROUP

        /**
         * The overload of IPowerManager that reports user activity per display, `userActivity(int displayId, long time, int event, int flags)` (from Android 12);
         * null when there is only the old overload without a display id: it reports to the default group, which keeps the user's main screen from going off, so it is not used.
         */
        fun userActivityMethod(cls: Class<*>): Method? = cls.methods.firstOrNull {
            it.name == "userActivity" && it.parameterTypes.contentEquals(PER_DISPLAY)
        }

        private val PER_DISPLAY = arrayOf<Class<*>>(Int::class.javaPrimitiveType!!, Long::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
    }
}

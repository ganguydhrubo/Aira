package com.ganguydhrubo.aira.proactive

/**
 * What to do when the listener is still not connected after asking the system to rebind. Pure logic; [ProactiveRuntime] acts on it.
 *
 * "Ask the system to rebind" only works for a listener the system has recorded as "paused", that is, one Aira itself asked to unbind (screen lock, full exit).
 * If the system itself did not bind it, the request has no effect: some systems refuse to bind a listener when the app is not running and may not autostart, and do not retry
 * (this is so after boot and after the process is force-stopped); when the user later opens Aira, the listener is permitted, not connected, and not "paused", and no request can connect it.
 * So first ask the system to unbind by component name once -- it then enters "paused" -- and then ask to rebind, and the system will really bind; Aira is running now, so the bind succeeds.
 *
 * Done only when all of these hold: watching, screen not locked (when locked it should not be connected anyway), not connected, notification access still there;
 * and the system has the by-component-name unbind API (from [SDK_BY_NAME]). Older systems have no way, so as before wait for the system to bind by itself.
 * Doing this one extra time when the system is just slow to bind does no harm: the bind in progress completes as usual; if it was already bound and only the connected callback came late,
 * it disconnects and reconnects once more, and duplicates from the catch-up are blocked by deduplication.
 */
object ListenerReconnect {
    /** How long to wait after asking to rebind before looking again; a normal connect takes under a second. */
    const val WAIT_MS = 3_000L
    /** The by-component-name unbind API exists from this system version. */
    const val SDK_BY_NAME = 34

    enum class Step {
        /** Do nothing. */
        None,
        /** Ask the system to unbind by component name, then ask to rebind. */
        Reregister,
    }

    fun next(watching: Boolean, locked: Boolean, connected: Boolean, authorized: Boolean, sdk: Int): Step =
        if (watching && !locked && !connected && authorized && sdk >= SDK_BY_NAME) Step.Reregister else Step.None
}

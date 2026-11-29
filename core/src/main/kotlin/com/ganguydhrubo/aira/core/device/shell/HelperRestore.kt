package com.ganguydhrubo.aira.core.device.shell

/**
 * The wish Aira hands to the built-in helper: whether to bring Aira back up after its own process is killed ([revive]), and whether to write Aira's accessibility service back to the system list before bringing it up ([accessibility]).
 * The helper cannot read Aira's settings and recognises only the copy Aira last handed over through the Binder (see [RestoreWishSender]).
 */
data class RestoreWish(val revive: Boolean, val accessibility: Boolean) {
    /** An integer passed through AIDL. */
    val flags: Int get() = (if (revive) REVIVE else 0) or (if (accessibility) ACCESSIBILITY else 0)

    companion object {
        const val REVIVE = 1
        const val ACCESSIBILITY = 2

        /** When the helper has just started and Aira has not handed over a wish yet: do nothing. */
        val NONE = RestoreWish(revive = false, accessibility = false)

        fun fromFlags(flags: Int) = RestoreWish(flags and REVIVE != 0, flags and ACCESSIBILITY != 0)

        /**
         * After an abnormal death, restore the capabilities the user is still using: the capsule always shown, a task running, or the accessibility service turned on.
         * The last one also restores the service authorisation, and it must not be repaired only when the persistent capsule or a task exists.
         * After the user explicitly exits (including clearing recent tasks), [userExited] makes the wish empty until Aira is next opened by hand.
         * The accessibility service is written back only when the user has not turned off "turn on accessibility for me" in Aira ([accessibilityWanted]),
         * and Aira is really in the system list right now ([accessibilityOn]): if the user turned it off in system settings while Aira was alive, it is not turned on for them.
         */
        fun of(
            capsuleAlways: Boolean,
            taskRunning: Boolean,
            accessibilityWanted: Boolean,
            accessibilityOn: Boolean,
            userExited: Boolean = false,
        ): RestoreWish {
            if (userExited) return NONE
            val revive = capsuleAlways || taskRunning || accessibilityOn
            return RestoreWish(revive, revive && accessibilityWanted && accessibilityOn)
        }
    }
}

/**
 * Aira's side: hands the wish to the helper in hand. Hand over only when the helper changed (a new Binder) or the wish changed; a failed handover is not recorded and is handed again next time.
 * [send] returns whether it was delivered.
 */
class RestoreWishSender<T : Any>(private val send: (T, RestoreWish) -> Boolean) {
    private var shell: T? = null
    private var sent: RestoreWish? = null

    @Synchronized
    fun update(current: T?, wish: RestoreWish) {
        if (current == null) {
            shell = null
            sent = null
            return
        }
        if (current === shell && wish == sent) return
        if (send(current, wish)) {
            shell = current
            sent = wish
        } else {
            shell = null
            sent = null
        }
    }
}

/** What the helper tells Aira at handoff: when it last brought it up, how many times it did so in the recent window, and when it last gave up for pulling too often (wall-clock milliseconds, 0 means none). */
data class HelperRestoreReport(val lastRestoredAtMs: Long, val recent: Int, val gaveUpAtMs: Long) {
    val empty: Boolean get() = lastRestoredAtMs == 0L && gaveUpAtMs == 0L
}

/**
 * The helper's side: when Aira's process is gone and [GRACE_MS] has passed without it coming back, decide whether to bring it up.
 * It looks only at the [RestoreWish] Aira last handed over and whether the system marked the package as force-stopped; at most [maxAttempts] times in [windowMs], and if it dies again right after being brought up it stops and waits for the window to pass.
 */
class HelperRestorePolicy(
    private val maxAttempts: Int = MAX_ATTEMPTS,
    private val windowMs: Long = WINDOW_MS,
) {
    enum class Decision {
        Restore,
        /** Aira does not want it (the user explicitly exited, or there is no capability still in use that needs restoring). */
        NotWanted,
        /** The user force-stopped Aira in the system; this death must not be automatically brought back like an abnormal death. */
        ForceStopped,
        /** Aira came back by itself (or is handing over) during the wait. */
        AppBack,
        /** Pulled too often recently: Aira dies again as soon as it is brought up, so do not pull any more. */
        BackedOff,
    }

    private val attempts = ArrayDeque<Long>()
    private var lastRestoredAt = 0L
    private var gaveUpAt = 0L

    @Synchronized
    fun decide(wish: RestoreWish, appBack: Boolean, now: Long, forceStopped: Boolean = false): Decision {
        if (appBack) return Decision.AppBack
        if (forceStopped) return Decision.ForceStopped
        if (!wish.revive) return Decision.NotWanted
        prune(now)
        if (attempts.size >= maxAttempts) {
            gaveUpAt = now
            return Decision.BackedOff
        }
        attempts.addLast(now)
        lastRestoredAt = now
        return Decision.Restore
    }

    @Synchronized
    fun report(now: Long): HelperRestoreReport {
        prune(now)
        return HelperRestoreReport(lastRestoredAt, attempts.size, gaveUpAt)
    }

    private fun prune(now: Long) {
        // Also clear when the clock goes backwards: if it cannot be seen clearly, it does not count
        while (attempts.isNotEmpty() && (now - attempts.first() >= windowMs || now < attempts.first())) attempts.removeFirst()
    }

    companion object {
        /** Wait this long after Aira dies: the system or the user may open it again at once, and then the helper need not act. */
        const val GRACE_MS = 8_000L
        const val MAX_ATTEMPTS = 3
        const val WINDOW_MS = 10 * 60_000L
    }
}

/** The commands to write the accessibility service back before the helper brings Aira up (the form of stock Android settings). */
object RestoreCommands {
    const val ENABLE_ACCESSIBILITY = "settings put secure accessibility_enabled 1"

    /** If Aira is not in the list, append it (no other service is touched); if it is, only turn on the master switch; [current] is the output of `settings get` as read. */
    fun accessibility(current: String?, component: String): List<String> =
        if (AccessibilityList.contains(current, component)) listOf(ENABLE_ACCESSIBILITY)
        else PermissionCommands.writeAccessibility(AccessibilityList.with(current, component))
}

/** The accessibility service problem seen when Aira starts: it was taken out of the system list, or it is in the list but was never bound. */
enum class A11yLoss { Removed, Unbound }

/** The accessibility service problem seen at the last Aira start and the time (wall-clock milliseconds). */
data class A11yLossRecord(val loss: A11yLoss, val atMs: Long)

object A11yStartCheck {
    /** How long to wait for the service to connect: just after the process starts the system usually binds within a few seconds. */
    const val CONNECT_WAIT_MS = 5_000L

    /**
     * [initial] is how it looked when Aira just started, and [connectedSoon] is whether it connected within [CONNECT_WAIT_MS];
     * when [expected] is false (the service never connected, for example not set up yet) it is not a problem.
     */
    fun loss(initial: A11yObservation, connectedSoon: Boolean, expected: Boolean): A11yLoss? = when {
        !expected || initial.connected -> null
        !initial.enabled -> A11yLoss.Removed
        !connectedSoon -> A11yLoss.Unbound
        else -> null
    }
}

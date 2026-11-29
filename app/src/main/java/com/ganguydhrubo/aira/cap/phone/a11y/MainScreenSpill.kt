package com.ganguydhrubo.aira.cap.phone.a11y

import android.view.accessibility.AccessibilityEvent

/**
 * Judges whether an action of the agent made an app open on the user's main screen. When an app is opened not from its own page on Aira's display but from the background
 * (a service, a notification jump, the system chooser, a cross-user handoff) the system puts it on the main screen by default; nothing changes on Aira's display,
 * and the model would think the tap missed and tap again and again. Once recognised it is moved back to Aira's display (see AndroidScreen).
 *
 * Only looks at tasks that came to the top of the main screen within a short time after the action started (recorded by the built-in helper, see MainScreenLog). Not counted:
 * ones outside this time; pages such as the home screen and recents, Aira itself, the launcher app ([excluded]); ones moved over from another display (handover, another task's handover);
 * ones no longer on the main screen now; ones where the user tapped something on the main screen in this time, or went to the home screen first and then opened from the home screen/notification shade (treated as opened by the user);
 * the task that was at the top of the main screen before the action coming back to the top (revealed after the one that opened was moved away).
 * A page change inside the task that was at the top of the main screen before the action: the app the user is using was opened, opened right in front of the user, and is not touched ([InUse]).
 * A task that popped up and which the user is already tapping (the tapped window belongs to it): also the user's use, not moved.
 * Pure logic.
 */
internal object MainScreenSpill {
    const val MAIN = 0
    const val NEW = -1

    /** A task that came to the top of the main screen; [from] is which display it was on when last seen (for ones never seen before [NEW]), [now] which display it is on now (-1 if gone). */
    data class Arrival(
        val taskId: Int,
        val packageName: String?,
        val userId: Int,
        val at: Long,
        val from: Int,
        val sameTask: Boolean,
        val standard: Boolean,
        val now: Int,
        val topActivity: String? = null,
    )

    /** The user tapped once on the main screen: [at] the moment, [packageName] the package of the tapped one (null if unreadable). */
    data class Tap(val at: Long, val packageName: String?)

    sealed interface Verdict { val arrival: Arrival }
    /** What the action opened on the main screen: move back to Aira's display. */
    data class PullBack(override val arrival: Arrival) : Verdict
    /** It opened inside the app the user is using on the main screen: do not touch it, tell the model. */
    data class InUse(override val arrival: Arrival) : Verdict

    /** This event on the main screen proves the user is operating in person; a system touch event does not need the app to also send a control click event. */
    fun isUserTap(eventType: Int): Boolean = when (eventType) {
        AccessibilityEvent.TYPE_VIEW_CLICKED,
        AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
        AccessibilityEvent.TYPE_TOUCH_INTERACTION_START,
        -> true
        else -> false
    }

    /**
     * [since] when the action started, ones that pop up after [windowMs] do not count for this action; [topBefore] the top task on the main screen when the action started;
     * [userTaps] the moments and packages of the user's taps on the main screen; [userActiveBefore] the user had just acted on the main screen before the action started (see the count baseline in ScreenSpill),
     * when ownership is unclear it is not pulled back. Only one entry per task (the last one is taken), in order.
     */
    fun decide(
        arrivals: List<Arrival>,
        since: Long,
        windowMs: Long,
        topBefore: Int,
        excluded: Set<String>,
        userTaps: List<Tap>,
        homePackages: Set<String> = emptySet(),
        userActiveBefore: Boolean = false,
    ): List<Verdict> {
        val ordered = arrivals.sortedBy { it.at }
        val homeReturns = ordered.filter { it.packageName in homePackages }.map { it.at }
        val out = LinkedHashMap<Int, Verdict>()
        for (a in ordered) {
            val v = verdict(a, since, windowMs, topBefore, excluded, userTaps, homeReturns, userActiveBefore) ?: continue
            out.remove(a.taskId)
            out[a.taskId] = v
        }
        return out.values.toList()
    }

    enum class Handling {
        /** Move back to Aira's display (only the task is moved, the one that opened it is still the original app). */
        Move,
        /** The system is asking the user which one to open: do not move, leave it for the user to choose on their own screen, and the task waits. */
        LeaveForUser,
    }

    /**
     * What to do with this one opened on the main screen: a system package's window that is the system chooser, or whose options match an app installed twice ([optionsMatch]),
     * is asking which one to open and is left to the user; the rest are moved back. Aira never reopens it for another app.
     */
    fun handling(systemPackage: Boolean, systemPicker: Boolean, optionsMatch: Boolean): Handling =
        if (systemPackage && (systemPicker || optionsMatch)) Handling.LeaveForUser else Handling.Move

    /**
     * The one that opened after the user finished choosing in the main screen chooser (the chooser was no longer there at [gone]): what popped up on the main screen after the chooser (not counting the chooser itself [chooserTask]
     * and [topBefore], the top on the main screen before it appeared); the user just tapped an option, so it is not excluded for "the user tapped". Whether the chooser closed is checked at intervals,
     * so ones that popped up within [slackMs] before it closed also count. Null if none.
     */
    fun picked(
        arrivals: List<Arrival>,
        chooserTask: Int,
        gone: Long,
        slackMs: Long,
        waitMs: Long,
        topBefore: Int,
        excluded: Set<String>,
        homePackages: Set<String> = emptySet(),
    ): Arrival? =
        decide(arrivals.filter { it.taskId != chooserTask }, gone - slackMs, waitMs + slackMs, topBefore, excluded, emptyList(), homePackages)
            .filterIsInstance<PullBack>().lastOrNull()?.arrival

    /**
     * The chosen app needs the user's own handling: the window has a password field, or the tree yields nothing and the main-screen capture reports a screenshot-protected window (pages for payment, entering a password and the like are often so).
     * Merely an unreadable tree (some apps have very little tree anyway) does not count.
     */
    fun needsUser(passwordField: Boolean, readable: Boolean, secureWindow: Boolean): Boolean = passwordField || (!readable && secureWindow)

    /**
     * Whether this package is the system's account sign-in service: it is in the authenticators [authenticators] and has no launcher icon itself ([hasLauncher] is false).
     * What such a package pops up on the main screen is only add-account, sign-in or verification pages, which the user must do in person, so even full screen and without a password field it must not be moved to Aira's display.
     * Authenticator packages with a launcher icon (chat apps that sync contacts, mail apps) merely register accounts on the side, and their pages go by the other criteria as usual. Pure logic.
     */
    fun authenticatorUi(pkg: String, authenticators: Set<String>, hasLauncher: Boolean): Boolean =
        pkg in authenticators && !hasLauncher

    private fun verdict(
        a: Arrival,
        since: Long,
        windowMs: Long,
        topBefore: Int,
        excluded: Set<String>,
        userTaps: List<Tap>,
        homeReturns: List<Long>,
        userActiveBefore: Boolean,
    ): Verdict? {
        if (a.at < since || a.at > since + windowMs) return null
        val pkg = a.packageName ?: return null
        if (!a.standard || pkg in excluded) return null
        if (a.from != NEW && a.from != MAIN) return null
        if (a.now != MAIN) return null
        // The user goes back to the home screen first, then opens an app from the home screen or notification shade: this navigation chain does not depend on controls sending a separate click event
        if (homeReturns.any { it in since..a.at }) return null
        if (userTaps.any { it.at in since..a.at }) return null
        // The user had just acted on the main screen before the action started (between two actions, only a count and no concrete moment): who opened what popped up this time cannot be told,
        // so to be conservative it is not pulled back and is reported as in use by the user, so as not to take the app the user is using (#798/#651)
        if (userActiveBefore) return InUse(a)
        // The user is already tapping it (after it appeared, tapped on this app's window): leave it to the user, do not move
        if (userTaps.any { it.at >= a.at && it.packageName == pkg }) return InUse(a)
        if (a.taskId == topBefore) return if (a.sameTask) InUse(a) else null
        return PullBack(a)
    }
}

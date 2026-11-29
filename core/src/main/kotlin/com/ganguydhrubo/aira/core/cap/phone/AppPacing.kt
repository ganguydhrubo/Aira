package com.ganguydhrubo.aira.core.cap.phone

import com.ganguydhrubo.aira.core.screen.uistate.Pace
import kotlin.random.Random
import com.ganguydhrubo.aira.core.screen.uistate.IdleScroll

/**
 * Pacing of step-by-step operation inside an app (pure logic, touches neither the clock nor the UI): a person always glances at the result before the next tap, and looks at a new screen for a while first.
 * After each screen-changing action ([noteAction]) it decides, by whether the action reached a new screen, how long at least to wait before the next action; before the next action ask [waitBefore]:
 * if the wait is not yet long enough, the remaining time is made up.
 *
 * - Continuing on the same screen (typing, flipping a switch, only one or two elements changed): pause a random amount within [Limits.sameScreenMs];
 * - Arriving at a new screen (big UI change, another app): pause within [Limits.newScreenMs], plus reading time by the number of characters on this screen
 *   ([Limits.readMsPerChar], at most [Limits.maxReadMs]);
 * - Occasionally ([Limits.pauseChance]) pause a bit longer ([Limits.pauseMs]); one dwell never exceeds [Limits.maxDwellMs];
 * - The dwell counts from when the previous action finished, and the time spent by the model thinking and reading the screen is included, only the shortfall is made up.
 * - When this app's actual tempo is [AppTempo.CAREFUL] (human-like in settings, overridden per app, or app knowledge says it limits browsing speed) it pauses in the range of [careful] (longer);
 *   for an [AppTempo.FAST] app, finished actions record no dwell and clear what was recorded before: no waiting inside it, and no old dwell made up on leaving.
 * - Apps that limit browsing speed ([capped] true) still count the number of new screens reached; when [screenCap] is given a task may switch screens at most that many times, after which [capReached] is true
 *   and the caller no longer switches screens; the count restarts after the user answers ([userAnswered]); once the task has done an outward action in this app ([outwardDone], such as send or submit)
 *   the cap no longer applies. By default there is no cap ([screenCap] is null): hard-stopping to ask a person would keep reading and summarising tasks, and tasks with nobody around, from finishing,
 *   and the risk of being blocked is reduced by longer dwells. Same wording as the pacing of viewing web pages one by one ([com.ganguydhrubo.aira.core.cap.web.PagePacing]).
 *
 * [Off] never waits and sets no cap (for "fast", tests, and callers that need no pacing).
 */
class AppPacing(
    private val random: Random?,
    val limits: Limits = Limits(),
    val careful: Limits = Limits.CAREFUL,
    /** The most new screens an app that limits browsing speed may reach in one task (between user answers); null means no cap (default). */
    val screenCap: Int? = null,
) {
    /** Durations are in milliseconds. */
    data class Limits(
        /** Dwell range when continuing on the same screen. */
        val sameScreenMs: LongRange = 500L..1_200L,
        /** Dwell range after arriving at a new screen (without the reading time). */
        val newScreenMs: LongRange = 900L..2_000L,
        /** How much reading time to add per character on a new screen; 0 means none. */
        val readMsPerChar: Long = 0L,
        /** Upper limit of the reading time. */
        val maxReadMs: Long = 0L,
        /** Chance of pausing a bit longer. */
        val pauseChance: Double = 0.05,
        /** Extra range added when pausing a bit longer. */
        val pauseMs: LongRange = 600L..1_500L,
        /** Upper limit of one dwell. */
        val maxDwellMs: Long = 3_500L,
        /** When the dwell on a new screen is long enough, a few gentle scrolls may be made during it (see [com.ganguydhrubo.aira.core.screen.uistate.IdleScroll]). */
        val idleScroll: Boolean = false,
    ) {
        companion object {
            /** Apps that limit browsing speed (and all apps in "human-like"): longer dwell, reading by character count, a few gentle scrolls during the dwell. */
            val CAREFUL = Limits(
                sameScreenMs = 900L..2_200L, newScreenMs = 2_500L..5_000L, readMsPerChar = 15L, maxReadMs = 8_000L,
                pauseChance = 0.1, pauseMs = 2_000L..5_000L, maxDwellMs = 15_000L, idleScroll = true,
            )
        }
    }

    private class Last(val app: String?, val atMs: Long, val newScreen: Boolean, val baseMs: Long, val limits: Limits)

    private var last: Last? = null

    /** In this task (since the user last answered), how many new screens each app that limits browsing speed has reached. */
    private val screens = HashMap<String, Int>()

    /** Apps in which this task did an outward action: the screen cap no longer counts for them; a user answer does not clear it either. */
    private val outward = HashSet<String>()

    /** Has pacing (is not [Off]). */
    val paced: Boolean get() = random != null

    /**
     * A screen-changing action in [app] (package name; null if unknown) finished: [newScreen] means it reached a new screen,
     * and when [counts] this screen counts toward the screen count of apps that limit browsing speed (scrolling down to read the rest of the same page does not count).
     * [tempo] is the app's actual tempo ([AppTempo.FAST] ones record no dwell), [capped] says whether it limits browsing speed (counts screens, subject to the cap).
     */
    @Synchronized
    fun noteAction(app: String?, nowMs: Long, newScreen: Boolean, tempo: AppTempo = AppTempo.NORMAL, counts: Boolean = newScreen, capped: Boolean = false) {
        val r = random ?: return
        // An action finished in a "fast" app clears the dwell recorded before: no waiting inside it, and no old dwell made up on leaving
        if (tempo == AppTempo.FAST) {
            last = null
            return
        }
        val l = limitsFor(tempo)
        var base = Pace.pick(r, if (newScreen) l.newScreenMs else l.sameScreenMs)
        if (r.nextDouble() < l.pauseChance) base += Pace.pick(r, l.pauseMs)
        last = Last(app, nowMs, newScreen, base.coerceAtMost(l.maxDwellMs), l)
        if (newScreen && counts && capped && app != null) screens[app] = (screens[app] ?: 0) + 1
    }

    /**
     * How much longer to wait before the next action: the remaining time if the dwell after the previous action was not long enough, otherwise 0.
     * [textChars] is the number of characters on this screen now: when the previous action reached a new screen, reading time is added by it. [Off] is always 0.
     */
    @Synchronized
    fun waitBefore(nowMs: Long, textChars: Int = 0): Long {
        val l = last ?: return 0
        val read = if (l.newScreen) (textChars.coerceAtLeast(0) * l.limits.readMsPerChar).coerceAtMost(l.limits.maxReadMs) else 0L
        val dwell = (l.baseMs + read).coerceAtMost(l.limits.maxDwellMs)
        return (dwell - (nowMs - l.atMs)).coerceIn(0, l.limits.maxDwellMs)
    }

    /** Whether a few gentle scrolls may be made in this dwell: the previous action reached a new screen, and the range allows it. */
    @Synchronized
    fun idleAllowed(): Boolean = last?.let { it.newScreen && it.limits.idleScroll } == true

    /** In this task (since the user last answered), how many new screens [app] has reached. */
    @Synchronized
    fun screensIn(app: String): Int = screens[app] ?: 0

    /** The number of new screens [app] reached has hit the cap (checked only for [capped] apps): stop before switching screens again (look again once the user agrees). Always false for ordinary apps, apps with an outward action done, and [Off]. */
    @Synchronized
    fun capReached(app: String?, capped: Boolean): Boolean =
        random != null && app != null && capped && app !in outward && screenCap != null && screensIn(app) >= screenCap

    /** This task did an outward action (send, submit) in [app]: for the rest of the time no screen cap is set for this app. */
    @Synchronized
    fun outwardDone(app: String) {
        if (random != null) outward += app
    }

    /** The user answered (replied to a follow-up question, handed back a handover): each app's screen count starts again. */
    @Synchronized
    fun userAnswered() = screens.clear()

    private fun limitsFor(tempo: AppTempo) = if (tempo == AppTempo.CAREFUL) careful else limits

    companion object {
        /** Never waits. */
        val Off = AppPacing(null)

        /** Pacing of stepping through an app like a person; [random] can be replaced with a fixed seed (tests). */
        fun human(random: Random = Random.Default, limits: Limits = Limits(), careful: Limits = Limits.CAREFUL) =
            AppPacing(random, limits, careful)
    }
}

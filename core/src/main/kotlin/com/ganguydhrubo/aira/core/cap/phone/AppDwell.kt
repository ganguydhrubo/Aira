package com.ganguydhrubo.aira.core.cap.phone

import com.ganguydhrubo.aira.core.screen.uistate.DwellInterrupted
import com.ganguydhrubo.aira.core.screen.uistate.IdleScroll
import com.ganguydhrubo.aira.core.screen.uistate.PageLimitReached
import com.ganguydhrubo.aira.core.run.waitOrSteer
import com.ganguydhrubo.aira.core.screen.uistate.ScreenPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Dwell within one task inside an app by [AppPacing]: after each screen-changing action is done it is recorded ([after]), and before the next one the time not yet stayed is made up ([before]).
 * [tempo] gives this app's actual tempo by package name ([AppTempo]; "fast" apps are neither recorded nor waited for), [capped] says which apps limit browsing speed (screens counted, subject to the cap).
 * When [idle] is given, this range allows it, and the caller handed in a screen port (the next action is not done by position on the screen), a few gentle scrolls are made during the dwell as it arranges ([ScreenPort.idleScroll]).
 * When an app that limits browsing speed reaches the screen-change cap in this task, [before] no longer waits and throws [PageLimitReached] (the same result page_limit as the web);
 * when the user interjects during a dwell ([waitOrSteer]), [DwellInterrupted] is thrown: the caller does not do this action, and the part not yet stayed is made up next time as usual.
 */
internal class AppDwell(
    private val pacing: AppPacing,
    private val tempo: (String) -> AppTempo = { AppTempo.NORMAL },
    private val capped: (String) -> Boolean = { false },
    private val idle: IdleScroll? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    /** How long it stayed and how many gentle scrolls were made during the dwell. */
    class Dwelt(val waitMs: Long, val idleScrolls: Int)

    /** Called after a gentle scroll during the dwell (the position of the screen the model holds is no longer accurate). */
    var onIdleScroll: () -> Unit = {}

    private val tempos = HashMap<String?, AppTempo>()
    private val caps = HashMap<String, Boolean>()

    val paced: Boolean get() = pacing.paced

    /** A screen-changing action in [app] was done: [newScreen] means it reached a new screen, and when [counts] it counts toward the screen count (see [AppPacing.noteAction]). */
    fun after(app: String?, newScreen: Boolean, counts: Boolean = newScreen) {
        if (!paced) return
        val t = tempoOf(app)
        if (t == AppTempo.FAST) return
        pacing.noteAction(app, clock(), newScreen, t, counts, app?.let(::cappedOf) ?: false)
    }

    /**
     * Before the next screen-changing action in [app]: make up the time if it was not long enough. [textChars] is the number of characters on this screen now (for a new screen reading time is added by it).
     * "Fast" apps neither wait nor look at the cap. With [gate] the screen cap is checked first, and when reached [PageLimitReached] is thrown. When [port] is given a few gentle scrolls can be made during the dwell.
     */
    suspend fun before(app: String?, textChars: Int, gate: Boolean, port: ScreenPort? = null): Dwelt {
        if (!paced) return Dwelt(0, 0)
        if (tempoOf(app) == AppTempo.FAST) return Dwelt(0, 0)
        val cap = pacing.screenCap
        if (gate && app != null && cap != null && cappedOf(app) && pacing.capReached(app, true)) {
            throw PageLimitReached(app, pacing.screensIn(app), cap, PageLimitReached.Scope.APP_SCREENS)
        }
        val wait = pacing.waitBefore(clock(), textChars)
        if (wait <= 0) return Dwelt(0, 0)
        val plan = idle?.takeIf { port != null && pacing.idleAllowed() }
        val scrolls = if (plan != null) idleWait(port!!, plan, wait) else 0.also { pause(wait) }
        return Dwelt(wait, scrolls)
    }

    /** The user answered: each app's screen count starts again. */
    fun userAnswered() = pacing.userAnswered()

    /** An outward action in [app] is done; when [done] (it succeeded) this app no longer gets a screen cap. */
    fun outwardEnd(app: String, done: Boolean) {
        if (done) pacing.outwardDone(app)
    }

    /** Stays [ms] milliseconds; if the user interjects it stops staying and throws [DwellInterrupted]. */
    private suspend fun pause(ms: Long) {
        waitOrSteer { sleep(ms) } ?: throw DwellInterrupted()
    }

    /** Stays [wait] milliseconds, gently scrolling a few times in between as [plan] arranges; when the port says this is not a good time to scroll (a dialog, input method, focus) it stops scrolling and still stays the full time. Returns how many scrolls. */
    private suspend fun idleWait(port: ScreenPort, plan: IdleScroll, wait: Long): Int {
        val start = clock()
        var done = 0
        for (step in plan.plan(wait)) {
            val left = step.atMs - (clock() - start)
            if (left > 0) pause(left)
            val ok = try { port.idleScroll(step.fraction) } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
            if (!ok) break
            done++
            onIdleScroll()
        }
        val rest = wait - (clock() - start)
        if (rest > 0) pause(rest)
        return done
    }

    private fun tempoOf(app: String?): AppTempo = if (app == null) AppTempo.NORMAL else synchronized(tempos) { tempos.getOrPut(app) { tempo(app) } }
    private fun cappedOf(app: String): Boolean = synchronized(caps) { caps.getOrPut(app) { capped(app) } }
}

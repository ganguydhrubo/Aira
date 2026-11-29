package com.ganguydhrubo.aira.core.screen.uistate

import com.ganguydhrubo.aira.core.tool.Until
import com.ganguydhrubo.aira.core.tool.UntilOutcome
import com.ganguydhrubo.aira.core.run.waitOrSteer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** At least this long between two reads: UI events come in bursts, and there is no need to read on every one. */
private const val MIN_GAP_MS = 200L
/** When the port reports no UI events, re-read at this interval; also the longest interval between two checks for the user chiming in. */
private const val POLL_MS = 500L
/** The upper limit handed to the port each time when waiting for "UI stable" (the port judges by its own quiet duration). */
private const val STABLE_SLICE_MS = 1_500L
/** How many consecutive reads an unexpected thing must be seen to count (when a page changes, the old and new windows may briefly coexist). */
private const val CONFIRM_READS = 2

/**
 * The wait after one step in a batch of actions is done: read the screen each time (refs not registered) by [Until] and compare literally, the same for phone and web, only through [ScreenPort] and the read result.
 * When the port has UI events it wakes early ([ScreenPort.awaitChange]), otherwise it re-reads after a while. On seeing something unexpected (a dialog, another package covering, an app switch),
 * the user chiming in, or the time limit, it stops waiting and hands back for the model to judge. The baseline is the screen when waiting began: a switch caused by this step itself is checked separately by the execution entry.
 */
internal class UntilWait(
    private val screen: ScreenPort,
    private val read: suspend () -> ScreenSnapshot?,
    private val clock: () -> Long,
    private val interrupted: () -> Boolean,
) {
    suspend fun run(until: Until): UntilOutcome {
        val start = clock()
        val timeout = until.timeoutMs.coerceIn(0, Until.MAX_MS)
        // Always ends even when the clock does not run (tests, clock error): every round costs at least MIN_GAP_MS
        val maxRounds = timeout / MIN_GAP_MS + 2
        var base: ScreenSnapshot? = null
        var stableNow = false
        var suspect: String? = null
        var seen = 0
        fun done(met: Boolean, stopped: String?) = UntilOutcome(met, stopped, (clock() - start).coerceAtLeast(0))
        repeat(maxRounds.toInt()) {
            val snap = read()
            if (snap != null) {
                val first = base ?: snap.also { base = it }
                // When something unexpected is seen this round does not count: text revealed behind a dialog does not mean it can go on
                val odd = unexpected(first, snap, until)
                if (odd == null && (!until.stable || stableNow) && holds(until, snap)) return done(true, null)
                if (odd != null && odd == suspect) seen++ else { suspect = odd; seen = if (odd == null) 0 else 1 }
                // When a page dialog is up the page is stopped, no need to read again to confirm
                if (suspect != null && (seen >= CONFIRM_READS || snap.web?.dialog != null)) return done(false, suspect)
            }
            if (interrupted()) return done(false, UntilOutcome.NEW_MESSAGE)
            val left = timeout - (clock() - start)
            if (left <= 0) return done(false, UntilOutcome.TIMEOUT)
            // Every wait ends at once when the user chimes in (see waitOrSteer), not waiting until the next round to look
            if (until.stable) {
                stableNow = waitOrSteer { waitStable(minOf(left, STABLE_SLICE_MS)) } ?: return done(false, UntilOutcome.NEW_MESSAGE)
            } else if (waitOrSteer { awaitChange(minOf(left, POLL_MS)) } ?: return done(false, UntilOutcome.NEW_MESSAGE)) {
                delay(MIN_GAP_MS)
            }
        }
        return done(false, UntilOutcome.TIMEOUT)
    }

    private suspend fun waitStable(ms: Long): Boolean =
        try { screen.waitStable(ms) } catch (e: CancellationException) { throw e } catch (e: Exception) { delay(ms); false }

    private suspend fun awaitChange(ms: Long): Boolean =
        try { screen.awaitChange(ms) } catch (e: CancellationException) { throw e } catch (e: Exception) { delay(ms); false }

    companion object {
        /** Whether the condition holds right now (looking only at the items given); like the expect check in the action result it compares by element name, case-insensitively. */
        fun holds(until: Until, s: ScreenSnapshot): Boolean {
            val names = s.elements.map { it.name }
            until.appears?.trim()?.let { want -> if (names.none { it.contains(want, ignoreCase = true) }) return false }
            // Nothing was read (protected, unreadable) does not count as "already gone"
            until.gone?.trim()?.let { gone -> if (names.isEmpty() || names.any { it.contains(gone, ignoreCase = true) }) return false }
            until.place?.trim()?.let { p -> if (!inPlace(s, p)) return false }
            return true
        }

        private fun inPlace(s: ScreenSnapshot, p: String) =
            s.packageName?.contains(p, ignoreCase = true) == true || s.web?.url?.contains(p, ignoreCase = true) == true

        /**
         * Compared with the screen [base] when waiting began, whether there is a clear unexpected thing in [now]; null if none.
         * A page dialog up, or one more app window of the same app, is [UntilOutcome.POPUP]; one more app or system window of another package is [UntilOutcome.SYSTEM_DIALOG];
         * the foreground changing to another app (and not the one [until] waits for) is [UntilOutcome.APP_SWITCHED]. A web page changing site is a normal jump and does not count as an app switch.
         */
        fun unexpected(base: ScreenSnapshot, now: ScreenSnapshot, until: Until): String? {
            if (now.web?.dialog != null && base.web?.dialog == null) return UntilOutcome.POPUP
            val top = now.packageName
            val foreign = { s: ScreenSnapshot ->
                s.windows.filter { it.type in OVERLAY_TYPES && it.packageName != null && it.packageName != s.packageName }.map { it.id }.toSet()
            }
            if ((foreign(now) - foreign(base)).isNotEmpty()) return UntilOutcome.SYSTEM_DIALOG
            if (now.web == null && top != null && top != base.packageName && until.place?.let { inPlace(now, it.trim()) } != true) return UntilOutcome.APP_SWITCHED
            val own = { s: ScreenSnapshot -> s.windows.count { it.type == APPLICATION && it.packageName == top } }
            if (top == base.packageName && own(now) > own(base)) return UntilOutcome.POPUP
            return null
        }

        private const val APPLICATION = "application"
        private val OVERLAY_TYPES = setOf(APPLICATION, "system")
    }
}

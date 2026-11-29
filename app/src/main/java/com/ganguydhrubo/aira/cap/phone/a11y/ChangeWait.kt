package com.ganguydhrubo.aira.cap.phone.a11y

import com.ganguydhrubo.aira.cap.phone.display.FrameMath

/**
 * After an action, waits for the UI to stabilise before judging whether it changed. Waiting for events to go quiet alone is not enough: a slow-reacting page may not have started drawing when it goes quiet,
 * and it would be misjudged as unchanged, so the model would tap again and again.
 *
 * - Accessibility events quiet for [QUIET_MS] and the control tree changed: judged changed at once, without waiting for the picture to stop (video and live streams are always moving).
 * - Only the picture changed (a self-drawn UI): two successive frames must also be close before it counts as changed, so a half-drawn transition is not taken as the result.
 * - "Unchanged" needs events quiet and the picture stable, and until then it waits up to [CAP_MS].
 * - At [CAP_MS], whether events are still coming or the picture is still moving, a conclusion is drawn from the state then:
 *   the control tree or picture differing from before the action means changed. A page whose events never stop (a progress bar, a timer) cannot hold the action up beyond the limit either.
 * - When a fallback action [fallback] is given: if at [PROBE_MS] there is still no tree or picture change, and events are quiet and the picture stable (the first channel caused no reaction),
 *   [fallback] is run once; if it was sent successfully, waiting for a change restarts from this moment by [CAP_MS], otherwise the original window is waited out.
 *
 * When only event quietness is missing it sleeps for the remaining quiet time, and an ordinary page can return about [QUIET_MS] after the last event.
 * The clock, waiting and frame fetching are all injected by the caller, to make testing on the JVM easy.
 */
internal object ChangeWait {
    const val POLL_MS = 150L
    const val QUIET_MS = 400L
    const val PROBE_MS = 550L
    const val CAP_MS = 2_500L
    private const val MIN_SLEEP_MS = 10L

    /**
     * @param frame the brightness grid of the current preview frame, null when there is no picture (then only the control tree and event quietness count)
     * @param quietForMs how long since the latest UI event
     * @param treeChanged whether the control tree fingerprint differs from before the action
     * @param beforeFrame the brightness grid before the action
     * @param fallback the fallback channel tried once when the first channel is still quiet with no change after [PROBE_MS]; returns true if the fallback action was sent
     */
    suspend fun awaitStableChange(
        now: () -> Long,
        sleep: suspend (Long) -> Unit,
        frame: () -> IntArray?,
        quietForMs: () -> Long,
        treeChanged: () -> Boolean,
        beforeFrame: IntArray?,
        fallback: (suspend () -> Boolean)? = null,
    ): Boolean {
        val start = now()
        var deadline = start + CAP_MS
        val probeDeadline = start + PROBE_MS
        var probePending = fallback != null
        var prev = frame()
        var wait = POLL_MS
        while (true) {
            val wake = if (probePending) minOf(deadline, probeDeadline) else deadline
            sleep(minOf(wait, (wake - now()).coerceAtLeast(0)))
            val cur = frame()
            val quietFor = quietForMs()
            val quiet = quietFor >= QUIET_MS
            val treeDiff = treeChanged()
            if (quiet && treeDiff) return true
            val stable = if (prev == null || cur == null) prev == null && cur == null else !FrameMath.differs(prev, cur)
            val frameChanged = FrameMath.differs(beforeFrame, cur)
            if (quiet && stable && frameChanged) return true
            if (treeDiff || frameChanged) probePending = false
            if (probePending && now() >= probeDeadline) {
                probePending = false
                if (quiet && stable && fallback != null && fallback()) {
                    deadline = now() + CAP_MS
                    prev = frame()
                    wait = POLL_MS
                    continue
                }
            }
            if (now() >= deadline) return frameChanged || treeDiff
            wait = if (quiet) POLL_MS else minOf(POLL_MS, QUIET_MS - quietFor).coerceAtLeast(MIN_SLEEP_MS)
            prev = cur
        }
    }
}

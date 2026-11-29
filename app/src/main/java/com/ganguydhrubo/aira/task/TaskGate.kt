package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.core.agent.GateReason
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.safety.gate.TargetAppRestoreFailed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * AgentLoop calls [pass] before every tool that changes the screen. Checks in order:
 * 1. The phone operation helper is unavailable -> pause, wait for it to recover and for the user to tap "Continue";
 * 2. The task was moved to the home screen (the user opened this app on the home screen) -> pause, and only after the user taps "Continue" is it moved back to the virtual screen;
 *    Aira does not judge by itself whether the user has finished, to avoid pulling the app away in front of the user;
 * 3. The screen is off or locked -> scheduled tasks and separately authorised tasks try to wake/unlock, other tasks wait for unlock; after the screen is on and unlocked they continue automatically.
 * These three are checked only when this step uses the phone (phone is true): steps on the web and the sandbox do not need the helper, are not moved to the home screen,
 * and do not touch the home screen (the web is on the app's own private virtual screen), so they start and continue as usual with the screen off or locked.
 * Also, if the user physically touched, in the browser, the page lent to the task ([onUserOnPage]) -> stop first on any kind of screen, and carry on after the user taps "Continue".
 * Steps that do not touch the UI (model inference, reading the screen) do not pass through here and go on as usual.
 */
class TaskGate(
    private val locked: StateFlow<Boolean>,
    private val shellAvailable: StateFlow<Boolean>,
    /** Re-read the system lock state synchronously before a write operation, to avoid letting it through when the screen-off broadcast has not been handled yet. */
    private val refreshLocked: (() -> Unit)? = null,
    /** Called when an unattended task meets the lock screen; returns the unlock state, and must refresh [locked] from the system state before returning. */
    private val unattendedUnlock: (suspend () -> String)? = null,
    private val unlockFailureMessage: () -> String = { tr(R.string.trigger_unlock_failed) },
    /** A task with local authorization (unlock authorization stored on this device): when unlocking fails it is allowed to turn to waiting for the user to unlock by hand, instead of ending as a failure. */
    private val recoverUnlockFailure: () -> Boolean = { false },
    /** Send a line when turning to waiting for the user to unlock by hand (with a status code that holds no credentials), so a reminder can be sent. */
    private val onRecoveryFailure: (String) -> Unit = {},
    private val moveBack: suspend () -> Boolean,
) {
    private val movedAway = MutableStateFlow(false)
    private val userOnPage = MutableStateFlow(false)
    private val resumes = MutableStateFlow(0)
    /** Whether the task has done at least one step (the gate let it through once): the unlock at the start does not count as a "mid-task lock screen". */
    private var hasPassed = false
    /** The tap count at the moment of being found moved away: any "Continue" tapped after that counts, even if the Agent has not reached the gate yet. */
    @Volatile private var resumesAtMove = 0

    fun onTaskMovedAway() {
        if (!movedAway.value) resumesAtMove = resumes.value
        movedAway.value = true
    }

    /** Found moved away and not yet moved back: the task service uses this to show paused at once, without waiting for the next tool that changes the screen. */
    val movedAwayPending: Boolean get() = movedAway.value

    /**
     * The user physically touched, in the browser, the page lent to the task (he is operating and Aira cannot move at the same time): stop before the next tool that changes the screen,
     * and wait for the user to tap "Continue"; the task service uses this to show paused at once.
     */
    fun onUserOnPage() { userOnPage.value = true }

    /** The user is operating on the lent page and has not tapped "Continue" yet. */
    val userOnPagePending: Boolean get() = userOnPage.value

    /** The user tapped "Continue". Valid only for a pause that started after the tap or is in progress; the kind of pause where the user operates on the page is lifted on the spot. */
    fun resume() {
        resumes.update { it + 1 }
        userOnPage.value = false
    }

    /**
     * Returning true means a lock-screen cycle happened during this wait (after the task had started): the caller uses it to void actions prepared for the old screen,
     * and re-read the current screen first. The first unlock at the start does not count.
     */
    suspend fun pass(phone: () -> Boolean = { true }, setWaiting: (TaskState?) -> Unit): Boolean {
        var recoveredMidRun = false
        while (true) {
            refreshLocked?.invoke()
            val onPhone = phone()
            when {
                userOnPage.value -> {
                    setWaiting(TaskState.Held(paused(USER_ON_PAGE)))
                    userOnPage.first { !it }
                }
                onPhone && !shellAvailable.value -> {
                    pauseUntilResume(SHELL_DOWN, setWaiting)
                }
                onPhone && movedAway.value -> {
                    pauseUntilResume(MOVED_AWAY, setWaiting, seen = resumesAtMove)
                    try {
                        while (shellAvailable.value && !moveBack()) pauseUntilResume(MOVE_BACK_FAILED, setWaiting)
                    } catch (e: TargetAppRestoreFailed) {
                        movedAway.value = false
                        setWaiting(null)
                        throw e
                    }
                    if (shellAvailable.value) movedAway.value = false
                }
                onPhone && locked.value -> {
                    recoveredMidRun = recoveredMidRun || hasPassed
                    setWaiting(TaskState.Held(LOCKED))
                    if (unattendedUnlock == null) {
                        locked.first { !it }
                    } else {
                        val status = try { unattendedUnlock.invoke() }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { refreshLocked?.invoke(); "internal_error" }
                        // An unattended task cannot wait forever for the user to unlock; only the refreshed system state counts, not the flow's own claim of success.
                        if (locked.value) {
                            // A local-authorization task that has already started is not killed and does not inject credentials again: it turns to waiting for the user to unlock by hand
                            if (!hasPassed || !recoverUnlockFailure()) throw UnattendedLockException(unlockFailureMessage(), status)
                            onRecoveryFailure(status)
                            locked.first { !it }
                        }
                    }
                }
                else -> {
                    hasPassed = true
                    setWaiting(null)
                    return recoveredMidRun
                }
            }
        }
    }

    /** The user must handle one step by hand on the phone, and taps "Continue" when done (counts as "needs you" in the UI). */
    suspend fun pauseForUser(why: String, setWaiting: (TaskState?) -> Unit) {
        val seen = resumes.value
        setWaiting(TaskState.Held(GateReason("paused", why, resumable = true, needsYou = true)))
        resumes.first { it != seen }
    }

    /** [seen]: only a "Continue" after this tap count counts; by default the current value (note it first and then show paused, so a tap right after it is shown also counts). */
    private suspend fun pauseUntilResume(why: String, setWaiting: (TaskState?) -> Unit, seen: Int = resumes.value) {
        setWaiting(TaskState.Held(paused(why)))
        resumes.first { it != seen }
    }

    companion object {
        /** Lock screen or screen off: continue automatically after unlock (recorded as waiting_unlock in the run record). */
        val LOCKED = GateReason("waiting_unlock")

        /** Paused, and continue only after the user taps "Continue" (recorded as paused in the run record, with the reason). */
        fun paused(why: String) = GateReason("paused", why, resumable = true)

        /** Wait for the user to do something on the phone (such as pick one in a system picker), and continue automatically when done (recorded as waiting_user in the run record). */
        fun userStep(why: String) = GateReason("waiting_user", why, needsYou = true)

        /** The line asking the user to choose when the system asks on the user's screen which of [app] to open; the name is not mentioned when it cannot be read. */
        fun pickCopy(app: String?) = app?.let { tr(R.string.gate_pick_app, it) } ?: tr(R.string.gate_pick_system)

        /** The line for when the chosen [app] needs the user's own hands. */
        fun finishCopy(app: String?) = app?.let { tr(R.string.gate_finish_app, it) } ?: tr(R.string.gate_finish_unknown)

        val MOVED_AWAY: String get() = tr(R.string.gate_moved_away)
        val MOVE_BACK_FAILED: String get() = tr(R.string.gate_move_back_failed)
        val SHELL_DOWN: String get() = tr(R.string.gate_shell_down)
        /** The reason for the pause when the user operates, in the browser, the page lent to the task (the UI recognises this kind of pause by it). */
        val USER_ON_PAGE: String get() = tr(R.string.gate_user_on_page)
    }
}

/** An unattended task cannot get past the system lock screen; keep a status code with no credentials, and the task service turns it into a failed terminal state with a result notification. */
internal class UnattendedLockException(message: String, val status: String) : Exception("$message [$status]")

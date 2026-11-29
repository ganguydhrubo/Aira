package com.ganguydhrubo.aira.takeover

import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.safety.gate.TargetAppRestoreFailed
import com.ganguydhrubo.aira.core.tool.HandBack
import com.ganguydhrubo.aira.core.tool.HandBackOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The device capabilities and Agent actions the takeover needs; implemented by the task service for the current task. -1 when the task id is invalid. */
interface TakeoverPort {
    /** The topmost task on the Agent's virtual display. */
    suspend fun agentTopTask(): Int
    /** The task and package opened by launch_app. */
    suspend fun targetTask(): Int
    fun targetPackage(): String?
    suspend fun packageOf(taskId: Int): String?
    /** The screen the task is on; -1 if the task is no longer there (the page finished and closed itself). */
    suspend fun displayOf(taskId: Int): Int
    suspend fun moveToMain(taskId: Int): Boolean
    suspend fun moveBack(taskId: Int): Boolean
    /** Moves back the target app. If the old task has disappeared, restore from the same app; if it cannot be restored, throw [TargetAppRestoreFailed]. */
    suspend fun restoreTarget(): Boolean
    /** Turns the app's sound on or off. */
    fun setSound(packageName: String, on: Boolean)
    /** The user explicitly restores the sound; the implementation must also update this task's automatic mute rule. */
    fun unmute(packageName: String) = setSound(packageName, true)
    /** The user explicitly mutes again; the implementation does not go through the automatic mute judgement (explicit intent comes first), and also updates this task's automatic mute rule. */
    fun muteAgain(packageName: String) = setSound(packageName, false)
    /** Starts counting the user's operations on this package on the main screen; called when the app is handed to the user. */
    fun watchInput(packageName: String)
    /** The operations counted so far and the page it is on; null when not counting. */
    suspend fun handoverActivity(): HandoverActivity?
    fun stopWatching()
    /** Hands the takeover outcome back to the Agent loop. */
    suspend fun resume(result: HandBack)
    fun cancel()

    /**
     * When the current screen is a web page, brings the current tab (the same page) to the main screen for the user: true on success, false on failure; null if it is not a web screen, and the old way of moving the task is used.
     * [key] is the number of this wait, and the buttons on the web takeover screen carry it.
     */
    suspend fun showWeb(reason: String, key: Int): Boolean? = null

    /** Puts the web tab back in the background and returns the number of operations during the takeover and the page title; when [loggedIn], records the current site as "the user has logged in". */
    suspend fun returnWeb(loggedIn: Boolean): HandoverActivity? = null

    /** The web screen on the main screen is occupied right now (the site login in settings is open): when [showWeb] fails, it uses this to tell the user "finish that first" instead of "moving failed". */
    fun webBusy(): Boolean = false
}

/**
 * The main screen hands only one app to the user at a time: when several tasks request a takeover at once they queue in order, and only the one at the front can "I'll handle it".
 * What is queued is each task's [Takeover]; [changes] changes every time something enters or leaves the queue, and the task service redraws the notification accordingly.
 * Those behind do not count a waiting time limit, and the timing starts only when they reach the front (see [Takeover.reachedFront]).
 */
class TakeoverQueue {
    private val waiting = mutableListOf<Takeover>()
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes.asStateFlow()

    @Synchronized fun join(owner: Takeover) {
        if (waiting.none { it === owner }) { waiting += owner; _changes.value++ }
    }

    fun leave(owner: Takeover) {
        val front = synchronized(this) {
            val wasFirst = waiting.firstOrNull() === owner
            if (!waiting.removeAll { it === owner }) return
            _changes.value++
            waiting.firstOrNull()?.takeIf { wasFirst }
        }
        front?.reachedFront()
    }

    /** One that is not in the queue (not waiting for a takeover) also counts as the front: it does not block others and is not blocked by others. */
    @Synchronized fun isFirst(owner: Any): Boolean = waiting.indexOfFirst { it === owner } <= 0

    /** How many tasks are still waiting for the user ahead of [owner]; -1 if it is not in the queue. */
    @Synchronized fun ahead(owner: Any): Int = waiting.indexOfFirst { it === owner }

    /** How many tasks are waiting for the user behind [owner]. */
    @Synchronized fun behind(owner: Any): Int {
        val i = waiting.indexOfFirst { it === owner }
        return if (i < 0) 0 else waiting.size - 1 - i
    }
}

/**
 * The takeover state machine: the Agent requests a takeover -> waiting -> "I'll handle it" moves the topmost task of the virtual display to the main screen ->
 * "All done" / "I finished it myself" moves it back and hands back to the Agent; "Skip" hands back without handling (if the app is on the main screen it is moved back first);
 * "Cancel task" is available at any time, and on cancel the app stays where it is.
 * When nobody taps "I'll handle it" the task and the scene are kept, a reminder is sent every [TAKEOVER_WAIT_TIMEOUT_MS], and waiting does not turn into failure;
 * after the user takes over there is no more timing. The timer runs on [scope], [now] measures the time of the takeover; tests replace it with virtual time.
 * When [queue] is given, it queues with the takeovers of other tasks, and those behind cannot "I'll handle it".
 */
class Takeover(
    private val port: TakeoverPort,
    private val scope: CoroutineScope,
    private val queue: TakeoverQueue? = null,
    private val remind: () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    enum class Stage { None, Waiting, HandedOver }
    enum class Problem { MoveToMainFailed, MoveBackFailed, WebBusy }

    private val _stage = MutableStateFlow(Stage.None)
    val stage: StateFlow<Stage> = _stage.asStateFlow()
    private val _problem = MutableStateFlow<Problem?>(null)
    /** The reason of the latest failed move, cleared after the next success. */
    val problem: StateFlow<Problem?> = _problem.asStateFlow()

    /** The app is in the user's hands (main screen): its not being on the virtual display is intentional then, and does not count as "taken by the user". */
    val handedOver: Boolean get() = _stage.value == Stage.HandedOver

    private val mutex = Mutex()
    /** The current wait and the one already handed back; when the same state is published again before the loop goes on, it must not re-enter waiting. */
    @Volatile private var current: TaskState.WaitingTakeover? = null
    @Volatile private var answered: TaskState.WaitingTakeover? = null
    /** Which wait this is; the notification buttons carry it, and a tap that came from the previous wait's leftover does not count. */
    @Volatile var waitKey = 0
        private set
    /** What is handed to the user is a web tab (not a task moved to the main screen). */
    private var handedWeb = false
    /** The task moved to the main screen and its package. */
    private var handed = -1
    private var handedPackage: String? = null
    private var handedAt = 0L
    private var timer: Job? = null

    fun onState(state: TaskState) {
        when (state) {
            is TaskState.WaitingTakeover -> if (state !== answered && _stage.value == Stage.None) {
                current = state
                queue?.join(this)
                waitKey++
                _problem.value = null
                _stage.value = Stage.Waiting
                // When queued behind another task's takeover do not time yet: the user has no time to look at it
                if (queue == null || queue.isFirst(this)) armTimer(state)
            }
            // While waiting for a takeover the loop stays there and publishes no other state; if another was published, it has been handed back and gone on, or the task ended
            else -> {
                stopTimer()
                if (_stage.value == Stage.HandedOver) port.stopWatching()
                current = null
                answered = null
                handedWeb = false
                queue?.leave(this)
                handed = -1
                handedPackage = null
                _stage.value = Stage.None
                _problem.value = null
            }
        }
    }

    /** "I'll handle it". */
    suspend fun handOver(key: Int? = null): Boolean = mutex.withLock {
        if (_stage.value != Stage.Waiting || !keyMatches(key)) return false
        if (queue != null && !queue.isFirst(this)) return false
        // Mark first and then move: the monitor that polls for "moved away" may see it just when the move finishes
        _stage.value = Stage.HandedOver
        // Web screen: bring the same tab in front, without moving the task or touching the sound
        when (port.showWeb(current?.reason ?: "other", waitKey)) {
            true -> {
                handedWeb = true
                stopTimer()
                handedAt = now()
                _problem.value = null
                return true
            }
            false -> {
                _stage.value = Stage.Waiting
                _problem.value = if (port.webBusy()) Problem.WebBusy else Problem.MoveToMainFailed
                return false
            }
            null -> Unit
        }
        // Move the topmost task of the virtual display: an app often opens login and payment pages in another task
        val id = port.agentTopTask().takeIf { it >= 0 } ?: port.targetTask()
        if (id >= 0) {
            if (!port.moveToMain(id)) {
                _stage.value = Stage.Waiting
                _problem.value = Problem.MoveToMainFailed
                return false
            }
            handed = id
            handedPackage = port.packageOf(id) ?: port.targetPackage()
        }
        stopTimer()
        handedAt = now()
        _problem.value = null
        handedPackage?.let {
            port.setSound(it, true)
            port.watchInput(it)
        }
        true
    }

    /** "All done": the Agent reads the screen to verify first and then goes on. */
    suspend fun handBack(key: Int? = null): Boolean = giveBack(HandBack(HandBackOutcome.complete), key)

    /** "I finished it myself": the Agent no longer operates, only verifies the result and finishes. */
    suspend fun finishedMyself(key: Int? = null): Boolean = giveBack(HandBack(HandBackOutcome.complete, userFinished = true), key)

    /**
     * Restoring the sound from the overlay takes over only the app really handed to the user; waiting for a takeover, a web takeover or no target package all return false,
     * so the caller takes the ordinary phone audio path. Returning true means this takeover path has handled it, and does not mean the shell write succeeded.
     */
    @Synchronized
    fun unmute(): Boolean {
        if (_stage.value != Stage.HandedOver || handedWeb) return false
        val packageName = handedPackage ?: return false
        port.unmute(packageName)
        return true
    }

    /** The overlay mutes the sound again; the conditions and routing are the same as [unmute]. */
    @Synchronized
    fun muteBack(): Boolean {
        if (_stage.value != Stage.HandedOver || handedWeb) return false
        val packageName = handedPackage ?: return false
        port.muteAgain(packageName)
        return true
    }

    /** The package handed to the user (not a web page); null in other states. The overlay's sound switch takes its key from it. */
    val handedOverPackage: String? get() = handedPackage.takeIf { _stage.value == Stage.HandedOver && !handedWeb }

    /** "Skip": do not handle it, tell the Agent no handback happened; if the app is on the main screen it is moved back first, and if it cannot be moved back it is left as it is. */
    suspend fun skip(key: Int? = null): Boolean = giveBack(HandBack(HandBackOutcome.skipped), key)

    /**
     * Pressing the system back key on the web takeover screen = "set it aside for now": the tab goes back to the background and the task goes back to waiting for a takeover (the notification is still there and "I'll handle it" can be tapped again),
     * and waiting reminds at the interval again. Effective only after the takeover has begun.
     */
    suspend fun putAside(key: Int? = null): Boolean = mutex.withLock {
        if (_stage.value != Stage.HandedOver || !handedWeb || !keyMatches(key)) return false
        port.returnWeb(loggedIn = false)
        handedWeb = false
        _stage.value = Stage.Waiting
        current?.let(::armTimer)
        true
    }

    /** "Cancel task": if the app is on the main screen it stays on the main screen and is not pulled away from the user's eyes; a web tab is put back in the background (the task's tab is then closed). */
    suspend fun cancel() = mutex.withLock {
        stopTimer()
        if (handedWeb) {
            port.returnWeb(loggedIn = false)
            handedWeb = false
        }
        if (_stage.value == Stage.HandedOver) port.stopWatching()
        handed = -1
        handedPackage = null
        _stage.value = Stage.None
        _problem.value = null
        queue?.leave(this)
        port.cancel()
    }

    /** A call without key (an in-app button) is always accepted; one with a key must be the current wait. */
    private fun keyMatches(key: Int?) = key == null || key == waitKey

    private suspend fun giveBack(result: HandBack, key: Int?): Boolean = mutex.withLock {
        if (!keyMatches(key)) false else giveBackLocked(result)
    }

    private suspend fun giveBackLocked(given: HandBack): Boolean {
        val from = _stage.value
        if (from == Stage.None) return false
        var result = given
        if (from == Stage.HandedOver && handedWeb) {
            // A hand-back (completed or I finished it myself) counts as the user having logged in on this site; skipping does not
            val done = result.outcome == HandBackOutcome.complete
            val activity = port.returnWeb(loggedIn = done)
            if (done) result = result.copy(durationMs = now() - handedAt, inputCount = activity?.inputCount, stoppedAt = activity?.stoppedAt, url = activity?.url)
            handedWeb = false
        } else if (from == Stage.HandedOver) {
            // Where it stopped must be looked at before moving back: after moving back it is no longer on the main screen
            if (result.outcome == HandBackOutcome.complete) {
                val activity = port.handoverActivity()
                result = result.copy(durationMs = now() - handedAt, inputCount = activity?.inputCount, stoppedAt = activity?.stoppedAt)
            }
            // Other pages that were handed out may close themselves once done; the launch_app target must be restored even if its task id changed
            val target = port.targetTask()
            if (handed >= 0 && handed != target && port.displayOf(handed) == MAIN_DISPLAY && !port.moveBack(handed)) {
                _problem.value = Problem.MoveBackFailed
                return false
            }
            try {
                if (target >= 0 && !port.restoreTarget()) {
                    _problem.value = Problem.MoveBackFailed
                    return false
                }
            } catch (e: TargetAppRestoreFailed) {
                result = result.copy(appReturnFailure = e.message)
            }
            port.stopWatching()
            setOfNotNull(handedPackage, port.targetPackage()).forEach { port.setSound(it, false) }
            handed = -1
            handedPackage = null
        }
        stopTimer()
        _problem.value = null
        _stage.value = Stage.None
        answered = current
        queue?.leave(this)
        port.resume(result)
        return true
    }

    /** The earlier takeovers are done and it is this one's turn: from now on remind at the interval. */
    internal fun reachedFront() {
        val waiting = current
        if (_stage.value == Stage.Waiting && waiting != null && timer == null) armTimer(waiting)
    }

    private fun armTimer(state: TaskState.WaitingTakeover) {
        timer?.cancel()
        timer = scope.launch {
            while (true) {
                delay(TAKEOVER_WAIT_TIMEOUT_MS)
                val waiting = mutex.withLock {
                    // Once taken over, handed back or changed into the next wait, no more reminders.
                    _stage.value == Stage.Waiting && current === state
                }
                if (!waiting) break
                remind()
            }
        }
    }

    private fun stopTimer() {
        timer?.cancel()
        timer = null
    }

    companion object {
        private const val MAIN_DISPLAY = 0
        /** The interval for repeated reminders before "I'll handle it" is tapped; after the takeover there are no reminders, and the task does not fail because of waiting. */
        const val TAKEOVER_WAIT_TIMEOUT_MS = 15 * 60_000L
    }
}

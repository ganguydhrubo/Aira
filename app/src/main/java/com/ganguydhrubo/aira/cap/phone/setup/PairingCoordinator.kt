package com.ganguydhrubo.aira.cap.phone.setup

import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.ganguydhrubo.aira.cap.phone.a11y.ScreenAccessibility
import com.ganguydhrubo.aira.cap.phone.PhoneServices
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellControl
import com.ganguydhrubo.aira.core.device.shell.PairingCode
import com.ganguydhrubo.aira.settings.AiraPause
import com.ganguydhrubo.aira.settings.ui.PhoneSetupCopy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The whole of one pairing: finding the pairing window, reading the pairing code itself when accessibility is on ([PairingCodeReader]),
 * popping a notification with an input field when it cannot be read, handing the code to the built-in helper [control], and showing the result.
 * It follows the process, not the UI (when the user looks at the pairing code in system settings Aira's UI is no longer in the foreground): one is built by [com.ganguydhrubo.aira.cap.phone.PhoneServices].
 */
class PairingCoordinator(context: Context, private val control: BuiltinShellControl) {
    private val app = context.applicationContext
    /** Pairing, retry and unpairing also run here: they must finish even if the UI is closed. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var watch: Job? = null
    private val deadline = SlidingDeadline(WINDOW_MS) { SystemClock.elapsedRealtime() }
    /** What the notification shows now; check it before a reminder, and if it has become something else (for example the code was just entered) the old one is not shown again. */
    @Volatile private var shown: PairingNotice? = null
    private val _repairing = MutableStateFlow(false)
    /** The user tapped "re-pair" and the new pairing has not started yet: even if the helper is running it must wait for the new pairing. */
    val repairing: StateFlow<Boolean> = _repairing
    /**
     * A code was entered and pairing has not started (from [submit] until [pair] changes the state to "pairing"): during this time the notification is always "pairing in progress".
     * The [begin] inside [submit] puts the window-finding state straight back to "searching"; otherwise the notification would compute another one from the state before the code was entered
     * (when pairing was invalid it is "pairing invalid", and when re-entering after a wrong code it is an input field that rings again). Following the state to update the notification also does not end then, see [PairingNotice.follow].
     */
    @Volatile private var submitted = false

    fun startRepair() { _repairing.value = true }

    fun cancelRepair() { _repairing.value = false }

    /** Starts one pairing: as soon as the state becomes "pairing", ends the wait for re-pairing (so it is not judged complete first by the old running state) and the wait after a code is entered ([submitted]). */
    suspend fun pair(code: String, port: Int?) = coroutineScope {
        Log.i(TAG, "pairing with ${if (port != null) "port $port" else "the found port"}")
        val job = launch(start = CoroutineStart.UNDISPATCHED) { control.startPairing(code, port) }
        _repairing.value = false
        submitted = false
        job.join()
    }

    /** Starts watching the pairing; if already watching, the time limit [WINDOW_MS] is counted again from now rather than starting over (so the notification does not pop up from the start again). */
    @Synchronized
    fun begin() {
        if (AiraPause.get(app).paused()) {
            end()
            return
        }
        deadline.extend()
        control.startDiscovery()
        if (watch?.isActive == true) {
            Log.i(TAG, "already watching; deadline extended")
            return
        }
        Log.i(TAG, "watching for pairing (status ${control.status.value}, accessibility ${ScreenAccessibility.instance.value != null})")
        watch = scope.launch {
            val reader = launch { PairingCodeReader.run(app, control, this@PairingCoordinator) }
            val notices = launch {
                // The three are each fed into combine by a coroutine, and the order they arrive is not necessarily the order they were changed (the earlier-changed "pairing" may arrive later): always compute from the values now.
                // Read in the reverse order of writing, so that when the later-written value is read the earlier-written one can certainly be read: submit writes submitted first and then puts the window-finding state back to "searching",
                // pair writes "pairing" first and then clears repairing and submitted
                combine(control.status, control.pairingDiscovery, _repairing) { _, _, _ ->
                    val d = control.pairingDiscovery.value
                    val pending = submitted
                    val r = _repairing.value
                    PairingNotice.follow(control.status.value, d, r, pending, paused = AiraPause.get(app).paused())
                }
                    .distinctUntilChanged()
                    .onEach { (notice, done) -> Log.i(TAG, "notice ${notice?.let { it::class.simpleName } ?: "none"} (discovery ${control.pairingDiscovery.value}, status ${control.status.value})${if (done) "; done" else ""}") }
                    .transformWhile { emit(it.first); !it.second }
                    // As soon as the state changes drop pop-ups and reminders that are not yet due
                    .collectLatest { notice -> notice?.let { post(it) } }
            }
            if (!deadline.await(notices)) {
                Log.i(TAG, "stopped watching: no pairing within ${WINDOW_MS / 60_000} min")
                notices.cancel()
                cancelNotice()
            }
            reader.cancel()
            control.stopDiscovery()
        }
    }

    /** Sends [notice]; if nobody responds it pops up again after a while, with a cap on the number of times. */
    private suspend fun post(notice: PairingNotice) {
        delay(PairingNotice.delayBefore(notice, autoRead = ScreenAccessibility.instance.value != null))
        show(notice)
        var sent = 0
        while (true) {
            delay(PairingNotice.realertAfter(notice, sent) ?: return)
            if (shown != notice) return
            show(notice)
            sent++
        }
    }

    private fun show(notice: PairingNotice) {
        Log.i(TAG, "show notification ${notice::class.simpleName}")
        shown = notice
        PairingNotifier.show(app, notice)
    }

    private fun cancelNotice() {
        shown = null
        PairingNotifier.cancel(app)
    }

    @Synchronized
    fun end() {
        if (watch?.isActive == true) Log.i(TAG, "stopped watching")
        watch?.cancel()
        watch = null
        _repairing.value = false
        control.stopDiscovery()
        cancelNotice()
    }

    /**
     * The code entered in the notification or on the guide page. If it is not 6 digits it prompts to re-enter on the spot without trying and returns null; if right it switches to "pairing" at once so the input field does not keep spinning,
     * and returns this pairing (the notification side waits for it to finish before ending the broadcast, see [PairingCodeInput]).
     */
    fun submit(raw: String, port: Int?): Job? {
        val code = PairingCode.normalize(raw)
        if (code == null) {
            Log.i(TAG, "entered code is not 6 digits")
            show(PairingNotice.EnterCode(port, PhoneSetupCopy.NOTIFY_CODE_INVALID))
            return null
        }
        submitted = true
        begin()
        show(PairingNotice.Working)
        return scope.launch { pair(code, port) }
    }

    private companion object {
        const val TAG = "AiraPairing"
        /** The pairing window is open for a limited time; if no pairing succeeds this long after the last [begin] it stops looking, and the next [begin] starts again. */
        const val WINDOW_MS = 10 * 60_000L
    }
}

/**
 * Where the notification input field lands. The system may freeze the background Aira: when a broadcast arrives it is thawed first, and may be frozen again right after the broadcast ends,
 * leaving pairing half done. So the broadcast ends only after pairing is done (or at most [HOLD_MS]), and during this time the process counts as handling a broadcast and is not frozen as background.
 */
open class PairingCodeInput : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(PairingNotifier.KEY_CODE)?.toString() ?: return
        val port = intent.getIntExtra(PairingNotifier.EXTRA_PORT, -1).takeIf { it > 0 }
        val pairing = PhoneServices.of(context).pairing
        val job = pairing.submit(code, port) ?: return
        val pending = goAsync()
        pairing.scope.launch {
            try {
                withTimeoutOrNull(HOLD_MS) { job.join() }
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        /** A broadcast that does not end for 10 seconds at the shortest counts as unresponsive, so leave a margin. Enough to find the pairing port (5 seconds) and then pair; if the connection afterwards is frozen it is only later, and the pairing is already recorded. */
        const val HOLD_MS = 8_000L
    }
}

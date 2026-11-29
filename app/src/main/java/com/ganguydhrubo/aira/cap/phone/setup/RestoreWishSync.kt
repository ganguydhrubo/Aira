package com.ganguydhrubo.aira.cap.phone.setup

import android.util.Log
import com.ganguydhrubo.aira.cap.phone.shell.HelperHub
import com.ganguydhrubo.aira.capsule.CapsuleMode
import com.ganguydhrubo.aira.core.device.shell.A11yObservation
import com.ganguydhrubo.aira.core.device.shell.RecoveryCapability
import com.ganguydhrubo.aira.core.device.shell.RecoveryConsent
import com.ganguydhrubo.aira.core.device.shell.RestoreWish
import com.ganguydhrubo.aira.core.device.shell.RestoreWishSender
import com.ganguydhrubo.aira.shell.IAiraShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch

/**
 * Hands "whether to bring Aira up after it is killed" ([RestoreWish]) to the built-in helper: capsule mode, whether a task is running, "turn on accessibility for me",
 * whether Aira's accessibility service is in the system list, and whether the user tapped full exit: when any of them changes, or the helper is replaced, it is handed over once more through [IAiraShell.setRestoreWish].
 * The helper cannot read Aira's settings, and after Aira dies it acts only on the last copy it received.
 */
class RestoreWishSync(
    private val hub: HelperHub,
    private val capsuleMode: Flow<CapsuleMode>,
    private val taskRunning: Flow<Boolean>,
    private val consent: Flow<RecoveryConsent>,
    private val accessibility: Flow<A11yObservation>,
    /** The user tapped "full exit": even if the capsule is "always show" and even if tasks are still running, the helper is not allowed to bring Aira up. */
    private val quit: Flow<Boolean>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sender = RestoreWishSender<IAiraShell> { shell, wish ->
        runCatching { shell.setRestoreWish(wish.flags) }
            .onFailure { Log.w(TAG, "cannot hand the restore wish to the helper", it) }
            .isSuccess
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start() {
        var lastOn: Boolean? = null
        // Aira's service is gone from the list and it is handed over only after a while: when the process is force-stopped the system first removes it, and this moment must not change the wish;
        // only when it stays absent (the user turned it off in system settings) is it not written back for them
        val accessibilityOn = accessibility.map { it.enabled }.distinctUntilChanged().mapLatest { on ->
            if (!on && lastOn == true) delay(OFF_SETTLE_MS)
            lastOn = on
            on
        }
        val wishes = combine(capsuleMode, taskRunning, consent, accessibilityOn, quit) { mode, busy, c, on, quit ->
            RestoreWish.of(mode == CapsuleMode.Always && !quit, busy && !quit, c.wants(RecoveryCapability.Accessibility), on, quit)
        }.distinctUntilChanged()
        scope.launch { combine(hub.shell, wishes, ::Pair).collect { (shell, wish) -> sender.update(shell, wish) } }
    }

    private companion object {
        const val TAG = "AiraRestoreWish"
        const val OFF_SETTLE_MS = 3_000L
    }
}

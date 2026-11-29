package com.ganguydhrubo.aira.core.device.shell

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withTimeoutOrNull

/** Aira's accessibility service as the app sees it: whether it is in the system list ([enabled]) and whether the service instance is connected ([connected]). */
data class A11yObservation(val enabled: Boolean, val connected: Boolean) {
    /**
     * If the service is not running it needs repair: whether it is on in the system but not bound (the system treats it as crashed after the process was killed),
     * or it was taken out of the system list (the system does this on force stop). If the user wants it off, turn off "turn on accessibility for me".
     */
    val stuck: Boolean get() = !connected
}

/** How far the automatic restart of the accessibility service has got: the side that wants to use the service decides from it whether to wait a bit longer or give up at once. */
enum class RepairPhase {
    /** Nothing to fix (the service is connected, the user turned off "turn on for me" in Aira, the helper is not there, or it tried twice and gave up). */
    Idle,
    /** Stuck: wait a moment first to see whether the system connects by itself. */
    Pending,
    /** Removing and adding back, waiting for the service to connect. */
    Repairing,
}

/** The result of the last automatic restart of the accessibility service (kept in memory only, said in one line on the settings page). */
data class RepairOutcome(val restarted: Boolean, val atMillis: Long, val attempts: Int)

/**
 * Turns on Aira's accessibility service automatically when it is not running: while the built-in helper is running, it uses it to write Aira's service back to the system list
 * ([RecoveryPermissions.restartAccessibility]: if it is in the list, remove it and add it back so the system binds it again; if not, just add it).
 * When the app itself holds the authorisation to modify system settings ([direct]) it writes directly without waiting for the helper (it can repair even with wireless debugging off).
 * It looks at only three streams of state: the service ([A11yObservation]), the built-in helper and whether the user has unlocked; any change judges again, with no polling.
 *
 * - Repair whenever it is not running; only if the user turned off "turn on accessibility for me" in Aira is it left alone.
 * - After boot, before the user has unlocked once (credential-encrypted storage not yet opened), a service that does not support direct boot cannot bind anyway: do not repair then,
 *   judge again after the user unlocks (the unlocked of [watch] becomes true), and repair as usual if needed.
 * - When it has just got stuck, wait [GRACE_MS] first: just after the process starts the system usually connects at once, so there is no need to act.
 * - Each time it is stuck, try at most [MAX_ATTEMPTS] times with longer gaps; if it still does not connect, stop and leave it to the manual prompt on the UI.
 *   Only when the service connects does this occurrence count as over, and after a later disconnect the count starts again.
 */
class AccessibilityRepair(
    private val restart: suspend (gapMs: Long) -> PermissionResult,
    private val consent: () -> RecoveryConsent,
    /** True when the app itself can write system settings (it holds the authorisation to modify them): then there is no need to wait for the built-in helper. */
    private val direct: () -> Boolean = { false },
    private val now: () -> Long = System::currentTimeMillis,
    /** False after an explicit exit: do not write accessibility back; the active flow of [watch] judges again the next time it is turned on by hand. */
    private val allowed: () -> Boolean = { true },
    /** True when the user paused Aira (reads the persisted pause flag): even if the helper state has not caught up, accessibility is not turned on automatically. */
    private val paused: () -> Boolean = { false },
) {
    private val _last = MutableStateFlow<RepairOutcome?>(null)
    val last: StateFlow<RepairOutcome?> = _last.asStateFlow()

    private val _phase = MutableStateFlow(RepairPhase.Idle)
    val phase: StateFlow<RepairPhase> = _phase.asStateFlow()

    private enum class Result { Restored, GaveUp, Interrupted }

    private data class WatchInputs(
        val service: A11yObservation,
        val helper: BuiltinShellStatus,
        val unlocked: Boolean,
        val active: Boolean,
    )

    /**
     * Keeps watching until cancelled. State changes during repair (including its own remove and add back) are judged again from the latest copy.
     * [unlocked] is whether the user has unlocked since boot; when not unlocked it does not repair, and a change of it makes this judge again.
     * [active] is true when there was no explicit exit; changes of exit and of manual turning on also make this judge again.
     */
    suspend fun watch(
        service: StateFlow<A11yObservation>,
        helper: StateFlow<BuiltinShellStatus>,
        unlocked: StateFlow<Boolean> = MutableStateFlow(true),
        active: Flow<Boolean> = flowOf(true),
    ) {
        var exhausted = false
        combine(service, helper, unlocked, active, ::WatchInputs).conflate().collect { (s, h, u, activeNow) ->
            if (!activeNow) return@collect
            if (s.connected) {
                exhausted = false
                return@collect
            }
            if (exhausted || !eligible(s, h, u)) return@collect
            try {
                _phase.value = RepairPhase.Pending
                delay(GRACE_MS)
                if (!eligible(service.value, helper.value, unlocked.value)) return@collect
                _phase.value = RepairPhase.Repairing
                exhausted = repair(service, helper, unlocked) == Result.GaveUp
            } finally {
                _phase.value = RepairPhase.Idle
            }
        }
    }

    private fun eligible(s: A11yObservation, h: BuiltinShellStatus, unlocked: Boolean) =
        // Never turn accessibility on automatically while paused: pausing itself turned it off, and repairing automatically would cancel the pause.
        // After resume it repairs as usual; if repair does not work, the resume page asks the user to turn it on in system settings.
        allowed() && !paused() && s.stuck && unlocked && h != BuiltinShellStatus.Paused &&
            (direct() || h == BuiltinShellStatus.Running) && consent().wants(RecoveryCapability.Accessibility)

    private suspend fun repair(
        service: StateFlow<A11yObservation>,
        helper: StateFlow<BuiltinShellStatus>,
        unlocked: StateFlow<Boolean>,
    ): Result {
        for (attempt in 1..MAX_ATTEMPTS) {
            if (attempt > 1) {
                delay(BACKOFF_MS * (attempt - 1))
                val s = service.value
                if (s.connected) return Result.Restored.also { record(true, attempt - 1) }
                if (!eligible(s, helper.value, unlocked.value)) return Result.Interrupted
            }
            if (restart(GAP_MS * attempt) == PermissionResult.Done &&
                withTimeoutOrNull(CONNECT_TIMEOUT_MS) { service.first { it.connected } } != null
            ) {
                return Result.Restored.also { record(true, attempt) }
            }
        }
        record(false, MAX_ATTEMPTS)
        return Result.GaveUp
    }

    private fun record(restarted: Boolean, attempts: Int) {
        _last.value = RepairOutcome(restarted, now(), attempts)
    }

    companion object {
        const val GRACE_MS = 3_000L
        const val MAX_ATTEMPTS = 2
        /** The pause between removing and adding back, getting longer each time (1 s, 2 s): if two writes are too close, the system may only see the last list. */
        const val GAP_MS = 1_000L
        const val BACKOFF_MS = 5_000L
        const val CONNECT_TIMEOUT_MS = 8_000L
        /** The longest time from getting stuck to giving up: wait a moment first, then twice remove and add back, each waiting to connect, with one backoff in between, plus some margin for running commands. */
        const val WORST_CASE_MS = GRACE_MS + MAX_ATTEMPTS * CONNECT_TIMEOUT_MS + GAP_MS * 3 + BACKOFF_MS + 2_000L

        /**
         * Waits for the accessibility service when it is needed: first wait [baseMs] as usual; if it is still not connected but about to be repaired or being repaired ([phase] is not Idle),
         * keep waiting until it connects or the repair side stops (once repaired the service is already connected, and if given up it returns null), for no more than [capMs] in total.
         * With nothing to repair it is the same as before: when [baseMs] is up it returns null.
         */
        suspend fun <T : Any> awaitService(
            service: StateFlow<T?>,
            phase: StateFlow<RepairPhase>,
            baseMs: Long,
            capMs: Long = WORST_CASE_MS,
        ): T? {
            withTimeoutOrNull(baseMs) { service.filterNotNull().first() }?.let { return it }
            if (phase.value == RepairPhase.Idle) return service.value
            return withTimeoutOrNull((capMs - baseMs).coerceAtLeast(0)) {
                combine(service, phase, ::Pair).first { (s, p) -> s != null || p == RepairPhase.Idle }.first
            }
        }
    }
}

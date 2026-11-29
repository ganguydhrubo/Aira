package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.core.proactive.NoticeInbox
import com.ganguydhrubo.aira.core.proactive.NoticeTriage
import com.ganguydhrubo.aira.core.proactive.ProactiveCall
import com.ganguydhrubo.aira.core.proactive.TargetedModel
import com.ganguydhrubo.aira.core.proactive.TriageConsent
import com.ganguydhrubo.aira.core.proactive.TriageCounts
import com.ganguydhrubo.aira.core.proactive.TriageGate
import com.ganguydhrubo.aira.core.proactive.TriageMark
import com.ganguydhrubo.aira.core.proactive.TriagePlan
import com.ganguydhrubo.aira.core.proactive.TriagePlanner
import com.ganguydhrubo.aira.core.proactive.TriageResult
import com.ganguydhrubo.aira.core.proactive.TriageTarget
import com.ganguydhrubo.aira.core.model.usage.ProactiveBudget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Everything triage needs from elsewhere in the app is given by AiraApp through lambdas: while triage is off none of it is touched (provider config, usage ledger).
 * [target] is the provider and model that would be used now (no model is built; for the UI and the gate check); [model] builds the model, together with the target it was built for
 * (one read of the config, checked against consent before sending); [busy] means "a task is running".
 */
class TriageHooks(
    val target: () -> TriageTarget?,
    /** Build the model. The argument is which kind of request will be sent (the reply limit follows it). */
    val model: (ProactiveCall) -> TargetedModel?,
    val tokensToday: () -> Long,
    val callsToday: () -> Long,
    val usageVersion: () -> StateFlow<Long>,
    val busy: StateFlow<Boolean>,
)

enum class TriageStatus {
    Off,
    /** Triage is on, but the proactive feature is not watching (during a full exit): do nothing. */
    Paused,
    NoModel,
    NeedsConsent,
    /** The "App access" setting cannot be read: we do not know which apps are off limits, so stay paused; pending items stay. */
    Suspended,
    /** Cannot reach the model (or no response even after waiting until timeout): pause everything for a while and try again; pending items stay. */
    Unreachable,
    Locked,
    /** A task is running; wait for it to finish. */
    Busy,
    /** Triage's share of tokens is used up today (or the request was refused, counted by tokens): continue tomorrow. */
    TokensUsedUp,
    /** Triage's share of request count is used up today: continue tomorrow. */
    CallsUsedUp,
    /** Some pending items are waiting for this app to fill a batch, or a notification already judged has new content and is waiting for the cooldown to end. */
    Waiting,
    Sending,
    Idle,
}

/**
 * For the UI: the current state, the result of each item (by notification key; one whose post time matches is this result, one older than the record is the result from before the cooldown), and a few counts.
 */
data class TriageState(
    val status: TriageStatus = TriageStatus.Off,
    val marks: Map<String, TriageMark> = emptyMap(),
    val counts: TriageCounts = TriageCounts(),
)

/**
 * Triage scheduling: runs on the serial coroutine of [ProactiveRuntime] and is alive only while watching ([watch]).
 *
 * Power saving: no polling. It looks ([evaluate]) only when the inbox changed, the lock state changed, [TriageHooks.busy] changed, or something outside changed the switch or budget ([poke]);
 * timers (filling a batch, the cooldown of judged or failed notifications) exist only while unlocked and are cancelled as soon as locked is seen; ones due while locked are looked at after unlock; a request in flight is also cancelled when locked, and that batch stays pending (not a failure) and is sent after unlock.
 * One batch at a time, a batch holds one app. No automatic retry: a failed batch is recorded as failed, and it pauses for a while by the number of consecutive failures; updates during the pause are not sent,
 * and after the pause it judges again only if there is new content; without new content it waits for the user to tap "Try again" ([retryFailed]) before sending once more.
 * When the budget is used up (a request was refused, or the ledger is already at the limit) it stops quietly for the day.
 * Results are only in memory ([TriagePlanner]); the log ([log]) records only the result category and counts, not notification text or reasons.
 */
internal class TriageRunner(
    private val inbox: NoticeInbox,
    private val hooks: TriageHooks,
    private val on: () -> Boolean,
    private val consent: () -> TriageConsent?,
    private val budgetLimit: () -> Long,
    private val language: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val planner: TriagePlanner = TriagePlanner(),
    private val log: (String) -> Unit = {},
    /** At most how many different conversations to remind about per app per day (follows aggressiveness). */
    private val surfaceCap: () -> Int = { TriagePlanner.SURFACE_CAP_PER_APP },
    /** "App access" cannot be read: stay paused and send no requests; pending items stay as they are, and judging continues once readable. */
    private val suspended: () -> Boolean = { false },
    /** The request slot shared with digest (one background request at a time); if not given, it has its own. */
    private val slot: RequestSlot = RequestSlot(),
) {
    private val mutable = MutableStateFlow(TriageState())
    val state: StateFlow<TriageState> = mutable.asStateFlow()

    private var host: CoroutineScope? = null
    private var readLocked: () -> Boolean = { true }
    private var timer: Job? = null
    private var inFlight: Job? = null

    /**
     * When the model cannot be reached (network down, proxy down), or it connected but no response came until timeout, pause everything for a while, not only the notifications of this batch: this has nothing to do with notification content,
     * and if only per-conversation cooldowns applied, every new conversation would connect again (a new conversation is not in cooldown), and when many arrive that is endless reconnecting and wasted request count.
     * The more consecutive failures to connect, the longer the pause ([TriagePlanner.failureHoldMs]). Cleared when a batch is judged, the user taps retry, the provider or model is changed, or watching restarts.
     * The batch that did not connect stays pending and is not a failure; the batch that timed out counts as a failure (it may be this batch's own problem; no automatic resend, the user can retry by hand).
     */
    private var unreachable = 0
    private var unreachableUntilMs = 0L
    /** Which provider's which model was in use when it paused: if changed, it no longer pauses. Compared by provider id and model name (as with consent), not by display name or object. */
    private var unreachableTarget: TriageConsent? = null

    private fun reachableAgain() {
        unreachable = 0
        unreachableUntilMs = 0L
        unreachableTarget = null
    }

    /** For tests: whether the timer (filling a batch or cooldown) exists. */
    internal val timerActive: Boolean get() = timer?.isActive == true
    internal val requestActive: Boolean get() = inFlight?.isActive == true

    /**
     * Runs throughout watching; when cancelled (screen lock does not cancel it; only turning the feature off or a full exit does), the timer and request are cancelled with it, and the batch in flight stays pending.
     * [readLocked] reads the lock state from the system each time (also once before sending a request, not only looking at the old value of [locked]).
     */
    suspend fun watch(locked: StateFlow<Boolean>, readLocked: () -> Boolean) {
        var mine: CoroutineScope? = null
        try {
            coroutineScope {
                mine = this
                // What the last watch left behind (its cleanup may not have had its turn yet) does not count: that batch stays pending
                timer?.cancel()
                timer = null
                inFlight?.cancel()
                inFlight = null
                slot.release(this@TriageRunner)
                planner.abort()
                // Watching restarts (switch turned off and on, back to the foreground): a pause from last time because of being unable to connect does not continue
                reachableAgain()
                host = this
                slot.listen(this@TriageRunner) { evaluate() }
                this@TriageRunner.readLocked = readLocked
                launch { inbox.state.collect { evaluate() } }
                launch { locked.collect { evaluate() } }
                launch { hooks.busy.collect { evaluate() } }
                awaitCancellation()
            }
        } finally {
            // When it stopped and watching restarted right away, the new one may already have taken over: only tidy up one's own
            if (host === mine) {
                host = null
                timer = null
                inFlight = null
                planner.abort()
                publish(if (on()) TriageStatus.Paused else TriageStatus.Off)
                slot.unlisten(this)
                slot.release(this)
                slot.wakeOthers(this)
            }
        }
    }

    /** Switch, consent, budget and the like changed: look again. Must be called on the serial coroutine. */
    fun poke() {
        if (host != null) evaluate() else publish(if (on()) TriageStatus.Paused else TriageStatus.Off)
    }

    /**
     * An app no longer accepted (disabled in "App access"): if the batch in flight is theirs, cancel it (it stays pending; the records are then removed from the inbox so they are not sent again),
     * then look again. Must be called on the serial coroutine, after the inbox has removed the records.
     */
    fun dropApps(keep: (String) -> Boolean) {
        val pkg = planner.inFlightApp ?: return
        if (keep(pkg)) return
        stopRequest()
        poke()
    }

    /** "Retry what failed to judge": one tap gives only one more try. Must be called on the serial coroutine. */
    fun retryFailed() {
        planner.retryFailed(clock())
        // The user is waiting for a result: one paused because it could not connect is also no longer held back, and tries again at once
        reachableAgain()
        poke()
    }

    /** The user changed the budget: no longer honour the refusal received today, and recompute from the ledger. */
    fun budgetChanged() {
        planner.clearBudgetLatch()
        poke()
    }

    /** When the proactive feature is turned off: results are cleared too (they live and die with the inbox). */
    fun clear() {
        stopRequest()
        timer?.cancel()
        timer = null
        planner.clear()
        publish(if (on()) TriageStatus.Paused else TriageStatus.Off)
    }

    /**
     * Look at what to do now. An exception from the outside things used (model config, usage ledger) must not take down the watcher (it is in the same job as the screen-lock watcher):
     * record the category and treat it as doing nothing this time.
     */
    private fun evaluate() {
        try {
            evaluateOrThrow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("triage evaluate failed: ${e.javaClass.simpleName}")
            // A batch was opened but the request never went out: count this batch as failed, so it does not stay stuck at "sending"
            if (inFlight == null && planner.inFlightNow) planner.fail(clock())
            // A request already in flight is left alone: an error reading the config does not mean it should stop (stopping it would waste what it already cost, and it would have to be sent again). Only no new request this time.
            // But keep it only when the screen is really unlocked: if the lock state is unreadable, or locked, stop as usual -- never sending while locked is a hard rule
            val unlocked = try { !readLocked() } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
            if (inFlight != null && unlocked) publish(TriageStatus.Sending) else stopAndPublish(TriageStatus.Idle)
        }
    }

    private fun evaluateOrThrow() {
        val scope = host ?: return
        timer?.cancel()
        timer = null
        val now = clock()
        planner.sync(inbox.state.value, now)
        if (!on()) return stopAndPublish(TriageStatus.Off)
        if (suspended()) return stopAndPublish(TriageStatus.Suspended)
        if (readLocked()) return stopAndPublish(TriageStatus.Locked)
        when (TriageGate.of(true, consent(), hooks.target())) {
            TriageGate.NoModel -> return stopAndPublish(TriageStatus.NoModel)
            TriageGate.NeedsConsent -> return stopAndPublish(TriageStatus.NeedsConsent)
            else -> {}
        }
        // Cannot reach the model and paused: look again when time is up (not if the clock was turned back and what remains is longer than the longest tier; one whose provider or model changed no longer pauses)
        if (unreachable > 0 && unreachableTarget?.covers(hooks.target()) != true) reachableAgain()
        val offlineFor = unreachableUntilMs - now
        if (unreachable > 0 && offlineFor > 0 && offlineFor <= TriagePlanner.BACKOFF_MS.last()) {
            timer = scope.launch {
                delay(offlineFor)
                timer = null
                evaluate()
            }
            return publish(TriageStatus.Unreachable)
        }
        when (val plan = planner.plan(unlocked = true, busy = hooks.busy.value, budgetLeft = budgetLeft(), nowMs = now)) {
            // Digest is sending: wait for it to finish (it will call us to look again when done)
            is TriagePlan.Send -> if (slot.heldByOther(this)) publish(TriageStatus.Waiting) else send(scope, plan.packageName)
            is TriagePlan.WaitUntil -> {
                timer = scope.launch {
                    delay((plan.atMs - now).coerceAtLeast(0))
                    timer = null
                    evaluate()
                }
                publish(TriageStatus.Waiting)
            }
            is TriagePlan.Idle -> publish(when (plan.why) {
                TriagePlan.Why.Locked -> TriageStatus.Locked
                TriagePlan.Why.Nothing -> TriageStatus.Idle
                TriagePlan.Why.BudgetUsedUp -> budgetStatus()
                TriagePlan.Why.Busy -> TriageStatus.Busy
                TriagePlan.Why.InFlight -> TriageStatus.Sending
            })
        }
    }

    private fun send(scope: CoroutineScope, packageName: String) {
        val items = planner.begin(packageName)
        if (items.isEmpty()) return publish(TriageStatus.Idle)
        // Consent was given for this provider's this model: check again against the target used to build the model, and once more when it comes back
        val consented = consent()
        // An error building the model (decrypting the key) counts as this batch failing, and it is not left pending: otherwise every new item would raise the error again
        val built = try {
            hooks.model(ProactiveCall.Triage)
        } catch (e: Exception) {
            planner.fail(clock())
            log("triage model unavailable: ${e.javaClass.simpleName}")
            return publish(TriageStatus.Idle)
        }
        if (built == null || consented == null) {
            planner.abort()
            return publish(TriageStatus.NoModel)
        }
        // The config may have changed since the gate check: if the model to be built is not the one consented to, do not send (stays pending, waiting for the user to reconfirm)
        if (!consented.covers(built.target)) {
            planner.abort()
            log("triage not sent: target is not the consented one")
            return publish(TriageStatus.NeedsConsent)
        }
        val model = built.model
        val lang = language()
        publish(TriageStatus.Sending)
        // Record the job first, then start: the request body compares it with inFlight
        val job = scope.launch(start = CoroutineStart.LAZY) {
            // Throwing here would take down the whole watcher (screen lock and digest are in it): an unexpected error while reading the reply also only counts as this batch failing
            val result = try {
                NoticeTriage(model, lang).triage(items)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("triage request failed: ${e.javaClass.simpleName}")
                TriageResult.Failed()
            }
            // No longer the one in flight (it was cancelled but the model still replied; a new batch may already be in flight): touch nothing
            if (inFlight !== coroutineContext.job) return@launch
            inFlight = null
            slot.release(this@TriageRunner)
            // The same when applying the result: an unexpected error is treated as this batch failing
            try {
                val now = clock()
                planner.sync(inbox.state.value, now)
                val stillConsented = runCatching { on() && consent() == consented && consented.covers(hooks.target()) }.getOrDefault(false)
                if (!stillConsented) {
                    planner.abort()
                    log("triage result dropped: consent or switch changed")
                } else when (result) {
                    is TriageResult.Judged -> {
                        planner.surfaceCap = surfaceCap()
                        planner.finish(result.verdicts, now)
                        reachableAgain()
                    }
                    is TriageResult.Failed -> {
                        // Not connected: nothing to do with this batch's content, so this batch stays pending. Other failures are recorded on this batch
                        if (result.unreachable) planner.abort() else planner.fail(now)
                        // Not connected, or no response even after waiting until timeout: pause everything for a while and try again (see unreachable)
                        if (result.unreachable || result.unanswered) {
                            unreachable++
                            unreachableUntilMs = now + TriagePlanner.failureHoldMs(unreachable)
                            unreachableTarget = TriageConsent.of(built.target)
                        }
                    }
                    TriageResult.BudgetExhausted -> planner.budgetExhausted(now)
                }
                // A failure states which kind it was (not connected / reply not understood), only those few words, no content
                val why = (result as? TriageResult.Failed)
                    ?.let { if (it.unreachable) " unreachable" else if (it.unanswered) " unanswered" else if (it.unreadable) " unreadable" else "" }.orEmpty()
                log("triage batch: ${result.javaClass.simpleName}$why, ${items.size} items")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("triage apply failed: ${e.javaClass.simpleName}")
                if (planner.inFlightNow) planner.fail(clock())
            }
            // First look whether we have anything left to send (triage goes first), then call the waiting digest
            evaluate()
            slot.wakeOthers(this@TriageRunner)
        }
        slot.take(this)
        inFlight = job
        job.start()
    }

    /** Whether triage's share ([ProactiveBudget.TRIAGE_SHARE_PERCENT]%) remains; what is left of the whole is kept for the proactive feature's other uses. */
    private fun budgetLeft(): Boolean = triageExhausted() == null

    private fun triageExhausted(): ProactiveBudget.Limit? =
        ProactiveBudget.triageExhausted(hooks.tokensToday(), hooks.callsToday(), budgetLimit())

    /**
     * Which item it stopped for: look at triage's share first; if that share remains but the request was refused (remembered for the day, other uses used up the whole), look at which item of the whole is used up;
     * if neither shows (the ledger has not caught up), count by tokens.
     */
    private fun budgetStatus(): TriageStatus {
        val limit = triageExhausted()
            ?: ProactiveBudget.exhausted(hooks.tokensToday(), hooks.callsToday(), budgetLimit())
            ?: ProactiveBudget.Limit.Tokens
        return if (limit == ProactiveBudget.Limit.Calls) TriageStatus.CallsUsedUp else TriageStatus.TokensUsedUp
    }

    /** Cancel the request in flight (screen lock, turned off, provider changed): that batch stays pending. */
    private fun stopRequest() {
        val job = inFlight ?: return
        inFlight = null
        job.cancel()
        planner.abort()
        log("triage request cancelled")
        slot.release(this)
        slot.wakeOthers(this)
    }

    private fun stopAndPublish(status: TriageStatus) {
        stopRequest()
        publish(status)
    }

    private fun publish(status: TriageStatus) {
        mutable.value = TriageState(status, planner.marks(), planner.counts())
    }
}

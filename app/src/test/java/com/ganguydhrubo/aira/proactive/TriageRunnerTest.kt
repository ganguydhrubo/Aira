package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.proactive.NoticeInbox
import com.ganguydhrubo.aira.core.proactive.NoticeRecord
import com.ganguydhrubo.aira.core.proactive.TargetedModel
import com.ganguydhrubo.aira.core.proactive.TriageConsent
import com.ganguydhrubo.aira.core.proactive.TriageDecision
import com.ganguydhrubo.aira.core.proactive.TriageMark
import com.ganguydhrubo.aira.core.proactive.TriagePlanner
import com.ganguydhrubo.aira.core.proactive.TriageTarget
import com.ganguydhrubo.aira.core.model.usage.ProactiveBudget
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TriageRunnerTest {
    /** Every call waits for the test to release it ([release]), or replies directly with [reply]. */
    private class Fake(var reply: () -> String = { "" }) : ChatModel {
        override val capabilities = Capabilities(toolCalls = false, vision = false, contextTokens = 8_000, reasoning = false)
        val calls = mutableListOf<List<Message>>()
        val tools = mutableListOf<List<ToolSpec>>()
        var gate: CompletableDeferred<Unit>? = null
        var cancelled = 0
        /** If set, every call throws it (cannot reach the model and the like). */
        var error: Exception? = null
        /** If set, the next call ignores cancellation: after being released it throws "budget used up" (used once). */
        var late: CompletableDeferred<Unit>? = null
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            calls += messages
            this.tools += tools
            error?.let { throw it }
            late?.let { d ->
                late = null
                withContext(NonCancellable) { d.await() }
                throw ModelError.ProactiveBudgetExceeded(1, 1)
            }
            try {
                gate?.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled++
                throw e
            }
            return ModelReply(listOf(Part.Text(reply())), StopReason.EndTurn, null)
        }
        fun packages() = calls.map { m -> Regex("App package: (\\S+)").find((m.single().parts.single() as Part.Text).text)!!.groupValues[1] }
    }

    private val target = TriageTarget("p1", "Provider", "m1")

    private inner class Env(scope: TestScope) {
        val inbox = NoticeInbox(clock = { scope.testScheduler.currentTime }, zone = { ZoneOffset.UTC })
        val locked = MutableStateFlow(false)
        val busy = MutableStateFlow(false)
        var on = true
        var consent: TriageConsent? = TriageConsent.of(target)
        var effective: TriageTarget? = target
        /** The target read when the model is built (same as [effective] when null): simulates it changing between two config reads. */
        var built: TriageTarget? = null
        val model = Fake()
        var tokens = 0L
        var calls = 0L
        var limit = ProactiveBudget.DEFAULT_DAILY_LIMIT
        var models = 0
        var modelError: Exception? = null
        /** The step that reads "which model is configured now" fails (the config is briefly unreadable). */
        var targetError: Exception? = null
        /** The step that reads the lock state fails. */
        var lockReadFails = false
        val runner = TriageRunner(
            inbox,
            TriageHooks(
                target = { targetError?.let { throw it }; effective },
                model = { call ->
                    models++
                    assertEquals("Building the model for triage says it is triage", com.ganguydhrubo.aira.core.proactive.ProactiveCall.Triage, call)
                    modelError?.let { throw it }
                    (built ?: effective)?.let { TargetedModel(it, model) }
                },
                tokensToday = { tokens }, callsToday = { calls },
                usageVersion = { MutableStateFlow(0L) }, busy = busy,
            ),
            on = { on }, consent = { consent }, budgetLimit = { limit },
            language = { "English" }, clock = { scope.testScheduler.currentTime },
            planner = TriagePlanner(zone = { ZoneOffset.UTC }),
        )

        private var watching: kotlinx.coroutines.Job? = null
        private val scope0 = scope

        /** Stop watching and start again (switch turned off and on, back to the foreground). */
        fun restart() {
            watching?.cancel()
            scope0.runCurrent()
            watching = scope0.backgroundScope.launch { runner.watch(locked) { if (lockReadFails) throw IllegalStateException("lock state unavailable"); locked.value } }
            scope0.runCurrent()
        }

        init {
            restart()
        }

        fun post(key: String, pkg: String = "com.chat", at: Long = 1) {
            inbox.add(NoticeRecord(key, pkg, at, "title $key", "text $key"))
        }
    }

    private fun TestScope.wait(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun ok(vararg ids: String) =
        """{"items":[${ids.joinToString(",") { """{"id":"$it","decision":"remember","reason":"r"}""" }}]}"""

    @Test fun batchIsSentAfterTheWindowWithNoTools() = runTest {
        val e = Env(this)
        e.model.reply = { ok("n1", "n2") }
        e.post("a"); e.post("b", at = 2)
        runCurrent()
        assertEquals(TriageStatus.Waiting, e.runner.state.value.status)
        assertTrue(e.runner.timerActive)
        wait(TriagePlanner.WINDOW_MS - 1)
        assertTrue(e.model.calls.isEmpty())
        wait(1)
        assertEquals(1, e.model.calls.size)
        assertTrue(e.model.tools.single().isEmpty())
        val marks = e.runner.state.value.marks
        assertEquals(TriageDecision.Remember, (marks.getValue("a") as TriageMark.Done).verdict.decision)
        assertEquals(TriageStatus.Idle, e.runner.state.value.status)
        assertFalse(e.runner.timerActive)
        // Nothing new, so nothing more is sent
        wait(3_600_000)
        assertEquals(1, e.model.calls.size)
    }

    @Test fun lockedHasNoTimerAndSendsNothing() = runTest {
        val e = Env(this)
        e.locked.value = true
        runCurrent()
        e.post("a")
        runCurrent()
        assertEquals(TriageStatus.Locked, e.runner.state.value.status)
        assertFalse(e.runner.timerActive)
        wait(24 * 3_600_000L)
        assertTrue(e.model.calls.isEmpty())
        assertEquals(0, e.models)
        // Sent only after unlocking (the batching time passed long ago, so it goes right away)
        e.locked.value = false
        runCurrent()
        assertEquals(1, e.model.calls.size)
    }

    @Test fun lockCancelsTheTimer() = runTest {
        val e = Env(this)
        e.post("a")
        runCurrent()
        assertTrue(e.runner.timerActive)
        e.locked.value = true
        runCurrent()
        assertFalse("Locking the screen cancels the timer", e.runner.timerActive)
        wait(TriagePlanner.WINDOW_MS * 10)
        assertTrue(e.model.calls.isEmpty())
    }

    @Test fun lockDuringRequestCancelsItAndKeepsItemsPending() = runTest {
        val e = Env(this)
        e.model.gate = CompletableDeferred()
        e.post("a")
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(1, e.model.calls.size)
        assertTrue(e.runner.requestActive)
        assertEquals(TriageStatus.Sending, e.runner.state.value.status)
        e.locked.value = true
        runCurrent()
        assertEquals(1, e.model.cancelled)
        assertFalse(e.runner.requestActive)
        val s = e.runner.state.value
        assertEquals(TriageStatus.Locked, s.status)
        assertEquals("Still pending judgement, not counted as a failure", 1, s.counts.pending)
        assertEquals(0, s.counts.failed)
        assertNull(s.marks["a"])
        // Sent again after unlocking
        e.model.gate = null
        e.model.reply = { ok("n1") }
        e.locked.value = false
        runCurrent()
        assertEquals(2, e.model.calls.size)
        assertEquals(1, e.runner.state.value.counts.judged)
    }

    // The lock cancelled the request, but the model ignored the cancellation and answered later; meanwhile a new batch is already in flight after unlocking: the late one must not touch anything
    @Test fun staleRequestReturningLateDoesNotTouchTheNewerBatch() = runTest {
        val e = Env(this)
        e.model.reply = { ok("n1") }
        val late = CompletableDeferred<Unit>()
        e.model.late = late
        e.post("a")
        wait(TriagePlanner.WINDOW_MS)
        assertTrue(e.runner.requestActive)
        e.locked.value = true
        runCurrent()
        assertFalse(e.runner.requestActive)
        e.model.gate = CompletableDeferred()
        e.locked.value = false
        runCurrent()
        assertEquals(2, e.model.calls.size)
        assertTrue(e.runner.requestActive)
        // The first request only comes back now (as "budget used up")
        late.complete(Unit)
        runCurrent()
        assertTrue("The new batch is still in flight", e.runner.requestActive)
        assertEquals(TriageStatus.Sending, e.runner.state.value.status)
        assertEquals(1, e.runner.state.value.counts.sending)
        e.model.gate!!.complete(Unit)
        runCurrent()
        assertEquals(TriageDecision.Remember, (e.runner.state.value.marks.getValue("a") as TriageMark.Done).verdict.decision)
        assertEquals("The late \"budget used up\" does not count", TriageStatus.Idle, e.runner.state.value.status)
    }

    @Test fun busyWaitsWithoutPollingThenSendsWhenTheTaskEnds() = runTest {
        val e = Env(this)
        e.busy.value = true
        e.post("a")
        wait(TriagePlanner.WINDOW_MS * 5)
        assertTrue(e.model.calls.isEmpty())
        assertEquals(TriageStatus.Busy, e.runner.state.value.status)
        assertFalse("While the task runs: no timer, no polling", e.runner.timerActive)
        e.busy.value = false
        runCurrent()
        assertEquals(1, e.model.calls.size)
    }

    @Test fun failedBatchIsNotRetriedUntilAsked() = runTest {
        val e = Env(this)
        e.model.reply = { "sorry, I cannot" }
        e.post("a")
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(1, e.model.calls.size)
        assertEquals(1, e.runner.state.value.counts.failed)
        wait(24 * 3_600_000L)
        assertEquals("No automatic retry", 1, e.model.calls.size)
        e.runner.retryFailed()
        runCurrent()
        assertEquals("One tap tries only once more", 2, e.model.calls.size)
        wait(24 * 3_600_000L)
        assertEquals(2, e.model.calls.size)
        assertEquals(1, e.runner.state.value.counts.failed)
    }

    @Test fun budgetExceededStopsQuietly() = runTest {
        val e = Env(this)
        e.post("a")
        e.model.reply = { throw ModelError.ProactiveBudgetExceeded(10, 10) }
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(1, e.model.calls.size)
        val s = e.runner.state.value
        assertEquals("Refused on request and the ledger does not show which item: count it as tokens", TriageStatus.TokensUsedUp, s.status)
        assertEquals(1, s.counts.pending)
        assertEquals(0, s.counts.failed)
        e.post("b", at = 5)
        wait(TriagePlanner.WINDOW_MS * 3)
        assertEquals("No more sending that day", 1, e.model.calls.size)
    }

    @Test fun ledgerBudgetUsedUpSendsNothing() = runTest {
        val e = Env(this)
        e.calls = ProactiveBudget.callLimit(e.limit)
        e.post("a")
        wait(TriagePlanner.WINDOW_MS * 3)
        assertEquals(0, e.models)
        assertEquals(TriageStatus.CallsUsedUp, e.runner.state.value.status)
    }

    @Test fun consentMismatchStopsTriage() = runTest {
        val e = Env(this)
        e.effective = target.copy(model = "m2")
        e.post("a")
        wait(TriagePlanner.WINDOW_MS * 3)
        assertEquals(TriageStatus.NeedsConsent, e.runner.state.value.status)
        assertEquals(0, e.models)
        // Sent only after reconfirming
        e.consent = TriageConsent.of(e.effective!!)
        e.runner.poke()
        runCurrent()
        assertEquals(1, e.model.calls.size)
    }

    // At the gate check the model was the one consented to, but by the time the model is built the config was changed to another: do not send, stay pending, and wait for the user to reconfirm
    @Test fun targetChangedBetweenTheGateAndTheBuildSendsNothing() = runTest {
        val e = Env(this)
        e.model.reply = { ok("n1") }
        e.built = target.copy(model = "m2")
        e.post("a")
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(1, e.models)
        assertTrue("The text was not sent", e.model.calls.isEmpty())
        assertFalse(e.runner.requestActive)
        assertEquals(TriageStatus.NeedsConsent, e.runner.state.value.status)
        assertEquals(1, e.runner.state.value.counts.pending)
        assertTrue(e.runner.state.value.marks.isEmpty())
        // The config is back to the consented one: send as usual
        e.built = null
        e.runner.poke()
        runCurrent()
        assertEquals(1, e.model.calls.size)
        assertTrue(e.runner.state.value.marks.getValue("a") is TriageMark.Done)
    }

    @Test fun consentChangedDuringRequestDropsTheResult() = runTest {
        val e = Env(this)
        e.model.gate = CompletableDeferred()
        e.model.reply = { ok("n1") }
        e.post("a")
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(1, e.model.calls.size)
        e.effective = target.copy(providerId = "p2")
        e.model.gate!!.complete(Unit)
        runCurrent()
        assertNull("Provider changed: the returned result is not recorded", e.runner.state.value.marks["a"])
        assertEquals(TriageStatus.NeedsConsent, e.runner.state.value.status)
    }

    @Test fun noModelSendsNothing() = runTest {
        val e = Env(this)
        e.effective = null
        e.post("a")
        wait(TriagePlanner.WINDOW_MS * 3)
        assertEquals(TriageStatus.NoModel, e.runner.state.value.status)
        assertEquals(0, e.models)
    }

    @Test fun switchedOffSendsNothing() = runTest {
        val e = Env(this)
        e.on = false
        e.runner.poke()
        e.post("a")
        wait(TriagePlanner.WINDOW_MS * 3)
        assertEquals(TriageStatus.Off, e.runner.state.value.status)
        assertEquals(0, e.models)
    }

    @Test fun appsNeverShareARequestAndOnlyOneIsInFlight() = runTest {
        val e = Env(this)
        e.model.gate = CompletableDeferred()
        e.model.reply = { ok("n1", "n2") }
        e.post("a1", "com.a", 1); e.post("b1", "com.b", 2); e.post("a2", "com.a", 3)
        wait(TriagePlanner.WINDOW_MS)
        assertEquals("Only one batch at a time", 1, e.model.calls.size)
        e.model.gate!!.complete(Unit)
        e.model.gate = null
        runCurrent()
        assertEquals(2, e.model.calls.size)
        assertEquals(listOf("com.a", "com.b"), e.model.packages())
        assertEquals(3, e.runner.state.value.counts.judged)
    }

    // Building the model fails (for example the key cannot be decrypted): this batch counts as failed, the watch is not brought down, and later ones are handled as usual
    @Test fun modelConstructionErrorFailsTheBatchAndKeepsRunning() = runTest {
        val e = Env(this)
        e.modelError = IllegalStateException("key")
        e.post("a")
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(1, e.runner.state.value.counts.failed)
        e.modelError = null
        e.model.reply = { ok("n1") }
        e.post("b", at = 5)
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(1, e.model.calls.size)
        assertEquals(1, e.runner.state.value.counts.judged)
    }

    @Test fun eightPendingAreSentWithoutWaiting() = runTest {
        val e = Env(this)
        repeat(8) { e.post("k$it", at = it.toLong()) }
        runCurrent()
        assertEquals(1, e.model.calls.size)
    }

    @Test fun updateDuringTheCooldownSendsNothingUntilItEnds() = runTest {
        val e = Env(this)
        e.model.reply = { ok("n1") }
        e.post("a", at = 1)
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(1, e.model.calls.size)
        assertEquals(1, e.runner.state.value.counts.judged)
        val judgedAt = currentTime
        // The chat goes on: the same key is re-posted every 20 seconds, and during the cooldown (2 minutes) no request is sent
        e.post("a", at = 50)
        runCurrent()
        assertEquals(1, e.runner.state.value.counts.cooling)
        assertEquals(TriageStatus.Waiting, e.runner.state.value.status)
        assertTrue("The cooldown expiry needs a timer (when unlocked)", e.runner.timerActive)
        e.post("a", at = 60)
        wait(60_000)
        e.post("a", at = 70)
        wait(judgedAt + 120_000 - currentTime - 1)
        assertEquals(1, e.model.calls.size)
        assertNull("What is shown is the old result", e.runner.state.value.marks["a"]?.takeIf { it.postedAtMs == 70L })
        // When due, batch as usual, and one request carries what has piled up
        wait(1 + TriagePlanner.WINDOW_MS)
        assertEquals(2, e.model.calls.size)
        assertEquals(0, e.runner.state.value.counts.cooling)
        assertEquals(1, e.runner.state.value.counts.judged)
        wait(3_600_000)
        assertEquals("No new content, so nothing more is sent", 2, e.model.calls.size)
    }

    @Test fun chattyAppCostsAFewRequestsNotOneEveryTwentySeconds() = runTest {
        val e = Env(this)
        e.model.reply = { ok("n1") }
        // One line every 5 seconds for ten minutes; after the first batch is sent, hold the request for 3 seconds, during which a line arrives
        var at = 1L
        e.post("a", at = at)
        wait(TriagePlanner.WINDOW_MS - 1)
        e.model.gate = CompletableDeferred()
        wait(1)
        assertEquals(1, e.model.calls.size)
        e.post("a", at = ++at)
        runCurrent()
        e.model.gate!!.complete(Unit)
        e.model.gate = null
        runCurrent()
        assertEquals("Updates during the request also enter the cooldown", 1, e.runner.state.value.counts.cooling)
        val end = currentTime + 600_000
        while (currentTime < end) {
            e.post("a", at = ++at)
            wait(5_000)
        }
        // Judging at 0s+20s; cooldown 2 minutes plus 20-second batching, then 5 minutes plus 20 seconds, the third time at about 8 minutes, then a 15-minute cooldown
        assertEquals(3, e.model.calls.size)
    }

    @Test fun lockedCooldownHasNoTimerAndIsSentAfterUnlock() = runTest {
        val e = Env(this)
        e.model.reply = { ok("n1") }
        e.post("a", at = 1)
        wait(TriagePlanner.WINDOW_MS)
        e.post("a", at = 2)
        runCurrent()
        assertTrue(e.runner.timerActive)
        e.locked.value = true
        runCurrent()
        assertFalse("No timer for the cooldown while locked", e.runner.timerActive)
        wait(3_600_000)
        assertEquals(1, e.model.calls.size)
        e.locked.value = false
        runCurrent()
        assertEquals("Already due long ago at unlock: send right away", 2, e.model.calls.size)
    }

    @Test fun updateAfterAFailureWaitsForTheHold() = runTest {
        val e = Env(this)
        e.model.reply = { "sorry, I cannot" }
        e.post("a", at = 1)
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(1, e.model.calls.size)
        val failedAt = currentTime
        // The model is broken and the chat has a line every 20 seconds: no request is sent during the 2 paused minutes
        var at = 1L
        while (currentTime < failedAt + 120_000 - 20_000) {
            e.post("a", at = ++at)
            wait(20_000)
        }
        wait(failedAt + 120_000 - currentTime - 1)
        assertEquals(1, e.model.calls.size)
        assertEquals("Paused ones count as failed", 1, e.runner.state.value.counts.failed)
        assertEquals(0, e.runner.state.value.counts.pending)
        // When due, batch and send only once
        wait(1 + TriagePlanner.WINDOW_MS)
        assertEquals(2, e.model.calls.size)
        assertEquals(1, e.runner.state.value.counts.failed)
        // Fails again: no new content, so no more automatic sending
        wait(3_600_000)
        assertEquals(2, e.model.calls.size)
    }

    @Test fun lockedFailureHoldHasNoTimer() = runTest {
        val e = Env(this)
        e.model.reply = { "sorry, I cannot" }
        e.post("a", at = 1)
        wait(TriagePlanner.WINDOW_MS)
        e.post("a", at = 2)
        runCurrent()
        assertTrue(e.runner.timerActive)
        e.locked.value = true
        runCurrent()
        assertFalse(e.runner.timerActive)
        wait(3_600_000)
        assertEquals(1, e.model.calls.size)
        e.model.reply = { ok("n1") }
        e.locked.value = false
        runCurrent()
        assertEquals("The pause ended long ago at unlock: send right away", 2, e.model.calls.size)
        assertEquals(1, e.runner.state.value.counts.judged)
    }

    @Test fun manualRetryIgnoresTheFailureHold() = runTest {
        val e = Env(this)
        e.model.reply = { "sorry, I cannot" }
        e.post("a", at = 1)
        wait(TriagePlanner.WINDOW_MS)
        e.post("a", at = 2)
        runCurrent()
        e.model.reply = { ok("n1") }
        e.runner.retryFailed()
        runCurrent()
        assertEquals(2, e.model.calls.size)
        assertEquals(1, e.runner.state.value.counts.judged)
    }

    @Test fun triageStopsAtItsShareOfTokensAndResumesWhenTheLimitIsRaised() = runTest {
        val e = Env(this)
        e.model.reply = { ok("n1") }
        e.tokens = ProactiveBudget.triageShare(e.limit) - 1
        e.post("a")
        wait(TriagePlanner.WINDOW_MS)
        assertEquals("Sent as usual before 80%", 1, e.model.calls.size)
        e.tokens = ProactiveBudget.triageShare(e.limit)
        e.post("b", at = 5)
        wait(TriagePlanner.WINDOW_MS * 3)
        assertEquals("Stop at the judging share (20% of the whole left)", 1, e.model.calls.size)
        assertEquals(TriageStatus.TokensUsedUp, e.runner.state.value.status)
        assertFalse(e.runner.timerActive)
        // The user raises the limit: carry on judging
        e.limit = 2 * ProactiveBudget.DEFAULT_DAILY_LIMIT
        e.runner.budgetChanged()
        runCurrent()
        assertEquals(2, e.model.calls.size)
    }

    @Test fun triageStopsAtItsShareOfRequests() = runTest {
        val e = Env(this)
        e.calls = ProactiveBudget.triageShare(ProactiveBudget.callLimit(e.limit))
        assertEquals(640L, e.calls)
        e.post("a")
        wait(TriagePlanner.WINDOW_MS * 3)
        assertEquals(0, e.models)
        assertEquals(TriageStatus.CallsUsedUp, e.runner.state.value.status)
        e.calls--
        e.runner.poke()
        runCurrent()
        assertEquals(1, e.model.calls.size)
    }

    // Reading the config failed once during a pass: the in-flight request is left alone (it has already been billed, and cancelling would mean sending it again), only no new one is sent this time;
    // once the config is readable, carry on as usual
    @Test fun aFailedConfigurationReadLeavesTheRequestInFlightAlone() = runTest {
        val e = Env(this)
        e.model.gate = CompletableDeferred()
        e.model.reply = { ok("n1") }
        e.post("a")
        wait(TriagePlanner.WINDOW_MS)
        assertTrue(e.runner.requestActive)
        e.targetError = IllegalStateException("temporary configuration read failure")
        e.runner.poke()
        e.post("b", pkg = "com.other", at = 2)
        wait(TriagePlanner.WINDOW_MS)
        assertTrue(e.runner.requestActive)
        assertEquals(0, e.model.cancelled)
        assertEquals(1, e.model.calls.size)
        assertEquals(TriageStatus.Sending, e.runner.state.value.status)
        e.targetError = null
        e.model.gate!!.complete(Unit)
        e.model.gate = null
        runCurrent()
        wait(TriagePlanner.WINDOW_MS)
        // The original one was not resent; the one that arrived during the error is judged as usual afterwards
        assertEquals(listOf("com.chat", "com.other"), e.model.packages())
        assertEquals(0, e.runner.state.value.counts.failed)
    }

    // When the lock state cannot be read, no request may stay: not sending while locked is a hard rule, and if we do not know whether it is locked, treat it as locked
    @Test fun aFailedLockReadStopsTheRequest() = runTest {
        val e = Env(this)
        e.model.gate = CompletableDeferred()
        e.post("a")
        wait(TriagePlanner.WINDOW_MS)
        assertTrue(e.runner.requestActive)
        e.lockReadFails = true
        e.runner.poke()
        runCurrent()
        assertFalse(e.runner.requestActive)
        assertEquals(1, e.model.cancelled)
    }

    // When the model cannot be reached, pause everything for a while: with only per-conversation cooldowns, each new conversation would connect again, which means constant reconnecting when many arrive.
    // That batch does not count as failed and stays pending; the more consecutive failures, the longer the pause; once connected, judge as usual
    @Test fun anUnreachableModelPausesTriageAsAWhole() = runTest {
        val e = Env(this)
        e.model.error = ModelError.Network()
        e.post("a")
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(1, e.model.calls.size)
        assertEquals(0, e.runner.state.value.counts.failed)
        assertEquals(1, e.runner.state.value.counts.pending)
        // Four more new conversations arrive (same for other apps): none try to connect
        e.post("b", at = 2); e.post("c", at = 3); e.post("d", pkg = "com.other", at = 4); e.post("e", pkg = "com.mail", at = 5)
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(1, e.model.calls.size)
        assertEquals(TriageStatus.Unreachable, e.runner.state.value.status)
        // Screen locks while paused: the timer to look again when due is cancelled (no timer is kept with the screen off), and the pause continues after unlocking
        assertTrue(e.runner.timerActive)
        e.locked.value = true
        runCurrent()
        assertFalse(e.runner.timerActive)
        e.locked.value = false
        runCurrent()
        assertEquals(TriageStatus.Unreachable, e.runner.state.value.status)
        assertEquals(1, e.model.calls.size)
        // The first level of pause is over: connect once more, still cannot, and this time pause for the second level
        wait(TriagePlanner.BACKOFF_MS[0])
        assertEquals(2, e.model.calls.size)
        wait(TriagePlanner.BACKOFF_MS[0])
        assertEquals(2, e.model.calls.size)
        // The network is back: judging resumes when due, nothing lost and nothing recorded as failed
        e.model.error = null
        e.model.reply = { ok("n1", "n2", "n3") }
        wait(TriagePlanner.BACKOFF_MS[1])
        wait(3 * TriagePlanner.WINDOW_MS)
        assertEquals(0, e.runner.state.value.counts.pending)
        assertEquals(0, e.runner.state.value.counts.failed)
        assertEquals(5, e.runner.state.value.counts.judged)
    }

    // Other failures (the model returned an error, the reply was unreadable) are still recorded only on that batch and do not pause everything
    @Test fun otherFailuresDoNotPauseTriageAsAWhole() = runTest {
        val e = Env(this)
        e.model.error = ModelError.Server(500)
        e.post("a")
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(1, e.runner.state.value.counts.failed)
        e.model.error = null
        e.model.reply = { ok("n1") }
        e.post("b", pkg = "com.other", at = 2)
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(2, e.model.calls.size)
        assertEquals(1, e.runner.state.value.counts.judged)
    }

    // The user taps "Try again" while paused for being unable to connect: connect again right away
    @Test fun retryingByHandEndsTheUnreachablePause() = runTest {
        val e = Env(this)
        e.model.error = ModelError.Network()
        e.post("a")
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(1, e.model.calls.size)
        e.model.error = null
        e.model.reply = { ok("n1") }
        e.runner.retryFailed()
        runCurrent()
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(2, e.model.calls.size)
        assertEquals(1, e.runner.state.value.counts.judged)
    }

    // Connected but no response before the timeout (model busy, very slow): also pause everything for a while rather than asking one by one.
    // The timed-out batch is recorded as failed (it may be a problem with the batch itself, so it is not resent automatically), and "Try again" on the page can be tapped
    @Test fun aTimeoutAlsoPausesTriageAsAWhole() = runTest {
        val e = Env(this)
        e.model.gate = CompletableDeferred()
        e.post("a")
        wait(TriagePlanner.WINDOW_MS)
        wait(com.ganguydhrubo.aira.core.proactive.NoticeTriage.TIMEOUT_MS)
        assertEquals(1, e.model.calls.size)
        assertEquals(1, e.runner.state.value.counts.failed)
        e.post("b", pkg = "com.other", at = 2)
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(1, e.model.calls.size)
        assertEquals(TriageStatus.Unreachable, e.runner.state.value.status)
        e.model.gate = null
        e.model.reply = { ok("n1") }
        wait(TriagePlanner.BACKOFF_MS[0])
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(2, e.model.calls.size)
        assertEquals(1, e.runner.state.value.counts.judged)
    }

    // "Whether the model changed" is judged by provider id and model name: two config reads giving different objects or a changed display name do not count as a change, and the pause continues
    @Test fun theUnreachablePauseHoldsWhileTheSameModelIsConfigured() = runTest {
        val e = Env(this)
        // The read when building the model is another object with a different display name
        e.built = TriageTarget(target.providerId, "Renamed", target.model)
        e.model.error = ModelError.Network()
        e.post("a")
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(1, e.model.calls.size)
        e.effective = TriageTarget(target.providerId, "Renamed again", target.model)
        e.post("b", pkg = "com.other", at = 2)
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(1, e.model.calls.size)
        assertEquals(TriageStatus.Unreachable, e.runner.state.value.status)
    }

    // A pause caused by being unable to connect should not outlive its cause: switching provider or model, or starting the watch again, tries again right away
    @Test fun theUnreachablePauseEndsWhenTheModelChangesOrTheWatchRestarts() = runTest {
        val e = Env(this)
        e.model.error = ModelError.Network()
        e.post("a")
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(TriageStatus.Unreachable, e.runner.state.value.status)
        // Model changed (the consent changes with it)
        val other = TriageTarget("p2", "Other", "m2")
        e.effective = other
        e.consent = TriageConsent.of(other)
        e.model.error = null
        e.model.reply = { ok("n1") }
        e.runner.poke()
        runCurrent()
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(2, e.model.calls.size)
        assertEquals(1, e.runner.state.value.counts.judged)

        // Start the watch again
        val again = Env(this)
        again.model.error = ModelError.Network()
        again.post("a")
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(TriageStatus.Unreachable, again.runner.state.value.status)
        again.model.error = null
        again.model.reply = { ok("n1") }
        again.restart()
        wait(TriagePlanner.WINDOW_MS)
        assertEquals(2, again.model.calls.size)
        assertEquals(1, again.runner.state.value.counts.judged)
    }
}

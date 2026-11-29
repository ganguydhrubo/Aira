package com.ganguydhrubo.aira.proactive

import android.service.notification.NotificationListenerService
import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.proactive.ContactDrop
import com.ganguydhrubo.aira.core.proactive.ContactPoolData
import com.ganguydhrubo.aira.core.proactive.ContactRelation
import com.ganguydhrubo.aira.core.proactive.DigestData
import com.ganguydhrubo.aira.core.proactive.DayDigest
import com.ganguydhrubo.aira.core.proactive.DigestLine
import com.ganguydhrubo.aira.core.proactive.DigestNote
import com.ganguydhrubo.aira.core.proactive.LearnLevel
import com.ganguydhrubo.aira.core.proactive.SourceTier
import com.ganguydhrubo.aira.core.proactive.SpanKind
import com.ganguydhrubo.aira.core.proactive.TopicPool
import com.ganguydhrubo.aira.core.proactive.LearnDrop
import com.ganguydhrubo.aira.core.proactive.DigestPool
import com.ganguydhrubo.aira.core.proactive.SpanDigest
import com.ganguydhrubo.aira.core.proactive.DigestLevel
import com.ganguydhrubo.aira.core.proactive.LearnTuning
import com.ganguydhrubo.aira.core.proactive.NoticeJournal
import com.ganguydhrubo.aira.core.proactive.NoticeEntry
import com.ganguydhrubo.aira.core.proactive.ProactiveCall
import com.ganguydhrubo.aira.core.proactive.NoticeJournalData
import com.ganguydhrubo.aira.core.proactive.NoticeMessage
import com.ganguydhrubo.aira.core.proactive.NoticeRecord
import com.ganguydhrubo.aira.core.proactive.ObservedContact
import com.ganguydhrubo.aira.core.proactive.ObservedTopic
import com.ganguydhrubo.aira.core.proactive.TopicKind
import com.ganguydhrubo.aira.core.proactive.TargetedModel
import com.ganguydhrubo.aira.core.proactive.TopicPoolData
import com.ganguydhrubo.aira.core.proactive.TriageConsent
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
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LearnRunnerTest {
    private class Fake(var reply: () -> String = { """{"signals":[]}""" }) : ChatModel {
        override val capabilities = Capabilities(toolCalls = false, vision = false, contextTokens = 8_000, reasoning = false)
        val calls = mutableListOf<List<Message>>()
        val tools = mutableListOf<List<ToolSpec>>()
        var gate: CompletableDeferred<Unit>? = null
        var cancelled = 0
        var error: Exception? = null
        /** If set, the next call ignores cancellation: after being released it throws 'budget used up' (used once). */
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
            // The request for partial digests (level 1 of the daily message digest) gets its own reply
            val text = (messages.single().parts.single() as Part.Text).text
            val out = when {
                text.startsWith("Language for notes") -> notesReply()
                isSpan(text, "Week") -> weekReply()
                isSpan(text, "Month") -> monthReply()
                text.startsWith("Language for the digest") -> dayReply()
                else -> reply()
            }
            return ModelReply(listOf(Part.Text(out)), StopReason.EndTurn, null)
        }
        var notesReply: () -> String = { """{"notes":[]}""" }
        /** Reply for the day digest (level 2) request. */
        var dayReply: () -> String = { """{"lines":[]}""" }
        /** Reply for the week digest (level 3) and month digest (level 4) requests. */
        var weekReply: () -> String = { """{"lines":[]}""" }
        var monthReply: () -> String = { """{"lines":[]}""" }
        /** The second input line of a week or month digest says which week or month it is. */
        private fun isSpan(text: String, what: String) = text.startsWith("Language for the digest") && text.lineSequence().drop(1).firstOrNull()?.startsWith("$what: ") == true
        /** Which kind the [i]th request is: learn (topic digest), notes (partial digest), day (day digest), week, month. */
        fun kind(i: Int) = when {
            input(i).startsWith("Language for notes") -> "notes"
            isSpan(input(i), "Week") -> "week"
            isSpan(input(i), "Month") -> "month"
            input(i).startsWith("Language for the digest") -> "day"
            else -> "learn"
        }
        val kinds get() = calls.indices.map(::kind)
        fun isNotes(i: Int) = input(i).startsWith("Language for notes")
        fun input(i: Int) = (calls[i].single().parts.single() as Part.Text).text
        fun packages() = calls.indices.map { Regex("App package: (\\S+)").find(input(it))!!.groupValues[1] }
    }

    private class MemStore : TopicPoolStore {
        var data = TopicPoolData()
        var saves = 0
        var failLoad = false
        var failSave = false
        /** How many set-aside old files there are and how many times everything was deleted. */
        var brokenCopies = 0
        var wipes = 0
        override fun load(): TopicPoolData {
            if (failLoad) throw java.security.KeyStoreException("busy")
            return data
        }
        var onSave: () -> Unit = {}
        override fun save(data: TopicPoolData) {
            if (failSave) throw java.io.IOException("disk")
            this.data = data; saves++; onSave()
        }
        override fun dropBroken() { brokenCopies = 0 }
        var failWipe = false
        override fun wipe() {
            if (failWipe) throw java.io.IOException("could not delete")
            data = TopicPoolData(); brokenCopies = 0; wipes++
        }
    }

    private class MemJournal : NoticeJournalStore {
        var data: NoticeJournalData? = null
        var saves = 0
        var wipes = 0
        var failLoad = false
        var failSave = false
        var failWipe = false
        override fun load(): NoticeJournalData? {
            if (failLoad) throw java.security.KeyStoreException("busy")
            return data
        }
        override fun save(data: NoticeJournalData) {
            if (failSave) throw java.io.IOException("disk")
            this.data = data; saves++
        }
        override fun wipe() {
            if (failWipe) throw java.io.IOException("could not delete")
            data = null; wipes++
        }
        val texts get() = data?.entries.orEmpty().map { it.text }
    }

    private class MemDigest : DigestStore {
        var data = DigestData()
        var saves = 0
        var wipes = 0
        var failLoad = false
        /** The save step fails (storage full and the like); [saveAttempts] also counts the ones that were not saved. */
        var failSave = false
        var saveAttempts = 0
        override fun load(): DigestData {
            if (failLoad) throw java.security.KeyStoreException("busy")
            return data
        }
        override fun save(data: DigestData) {
            saveAttempts++
            if (failSave) throw java.io.IOException("disk")
            this.data = data; saves++
        }
        var failWipe = false
        override fun wipe() {
            if (failWipe) throw java.io.IOException("could not delete")
            data = DigestData(); wipes++
        }
        val texts get() = data.notes.map { it.text }
    }

    private class MemPurges : LearnPurges {
        /** How many writes there were (each write is one preferences flush). */
        var writes = 0
        /** What to do after the next write of the topic file (done once): simulates the process dying right after this write. */
        var afterTopicWrite: (() -> Unit)? = null
        override var topicPurges: Set<String> = emptySet()
            set(v) { field = v; writes++; afterTopicWrite?.also { afterTopicWrite = null }?.invoke() }
        override var contactPurges: Set<String> = emptySet()
            set(v) { field = v; writes++ }
        override var digestPurges: Set<String> = emptySet()
            set(v) { field = v; writes++ }
        override var journalPurges: Set<String> = emptySet()
            set(v) { field = v; writes++ }
    }

    private class MemContacts : ContactPoolStore {
        var data = ContactPoolData()
        var saves = 0
        var failLoad = false
        var failSave = false
        var brokenCopies = 0
        var wipes = 0
        override fun load(): ContactPoolData {
            if (failLoad) throw java.security.KeyStoreException("busy")
            return data
        }
        var onSave: () -> Unit = {}
        override fun save(data: ContactPoolData) {
            if (failSave) throw java.io.IOException("disk")
            this.data = data; saves++; onSave()
        }
        override fun dropBroken() { brokenCopies = 0 }
        var failWipe = false
        override fun wipe() {
            if (failWipe) throw java.io.IOException("could not delete")
            data = ContactPoolData(); brokenCopies = 0; wipes++
        }
    }

    private val target = TriageTarget("p1", "Provider", "m1")
    private val start = 20_000 * LearnTuning.DAY_MS

    private inner class Env(val scope: TestScope) {
        val locked = MutableStateFlow(false)
        val busy = MutableStateFlow(false)
        var on = true
        var sensitive = false
        val contacts = MemContacts()
        var consent: TriageConsent? = TriageConsent.of(target)
        var effective: TriageTarget? = target
        /** The target read when the model is built (same as [effective] when null). */
        var built: TriageTarget? = null
        val model = Fake()
        val store = MemStore()
        var calls = 0L
        /** Building the model (which decrypts the key) fails. */
        var buildFails = false
        /** The step that reads 'which model is configured now' fails (the config is briefly unreadable). */
        var targetFails = false
        /** The step that reads the lock state fails. */
        var lockReadFails = false
        var builds = 0
        /** Each time the model is built, it says which kind of request will be sent (the reply limit follows it). */
        val asked = mutableListOf<ProactiveCall>()
        val purges = MemPurges()
        /** The 'daily message digest' switch. */
        var digest = false
        val journal = MemJournal()
        val digestStore = MemDigest()
        val optOut = HashSet<String>()
        /** 'App access' cannot be read. */
        var suspended = false
        val runner = LearnRunner(
            TriageHooks(
                target = { if (targetFails) throw IllegalStateException("temporary configuration read failure"); effective },
                model = {
                    builds++
                    asked += it
                    if (buildFails) throw java.security.KeyStoreException("busy")
                    (built ?: effective)?.let { TargetedModel(it, model) }
                },
                tokensToday = { 0 }, callsToday = { calls },
                usageVersion = { MutableStateFlow(0L) }, busy = busy,
            ),
            on = { on }, consent = { consent }, budgetLimit = { ProactiveBudget.DEFAULT_DAILY_LIMIT },
            language = { "English" },
            eligible = { it !in optOut },
            suspended = { suspended },
            sensitive = { sensitive },
            store = store,
            contactStore = contacts, purges = purges,
            digest = { digest }, journalStore = journal, digestStore = digestStore,
            appLabel = { "App ${it.substringAfterLast('.')}" },
            clock = { now() }, zone = { ZoneOffset.UTC },
        )

        fun now() = start + scope.testScheduler.currentTime

        init {
            scope.backgroundScope.launch { runner.watch(locked) { if (lockReadFails) throw IllegalStateException("lock state unavailable"); locked.value } }
            scope.runCurrent()
        }

        private var n = 0
        fun post(pkg: String = "com.shop", count: Int = 1) {
            repeat(count) {
                n++
                runner.capture(NoticeRecord("k$n", pkg, now(), "title $n", "text $n"))
            }
            scope.runCurrent()
        }

        /** One conversation in a chat app sends [count] messages: the same key (same tag re-posted), the same title. */
        fun chat(key: String, title: String, count: Int = 1, pkg: String = "com.chat") {
            repeat(count) {
                n++
                runner.capture(NoticeRecord(key, pkg, now(), title, "message $n"))
            }
            scope.runCurrent()
        }
    }

    private fun TestScope.wait(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun newTopic(vararg ids: String, label: String = "Hiking") =
        """{"signals":[{"ids":[${ids.joinToString(",") { "\"$it\"" }}],"new":{"kind":"interest","label":"$label"}}]}"""

    @Test fun notDueSendsNothingAndThereIsNoTimer() = runTest {
        val e = Env(this)
        e.post(count = LearnTuning.DUE_COUNT - 1)
        assertEquals(LearnStatus.Waiting, e.runner.state.value.status)
        // After 30 minutes or several hours with nothing happening: nothing is sent (there is no timer)
        wait(5 * 3_600_000L)
        assertTrue(e.model.calls.isEmpty())
        // Only when something happens (another app's notice arrives) does it look: by now the oldest is well past 30 minutes
        e.post(pkg = "com.other")
        assertEquals(1, e.model.calls.size)
        assertEquals(listOf("com.shop"), e.model.packages())
    }

    @Test fun twelveEventsMakeOneRequestWithNoTools() = runTest {
        val e = Env(this)
        e.model.reply = { newTopic("n1", "n2") }
        e.post(count = LearnTuning.DUE_COUNT)
        assertEquals(1, e.model.calls.size)
        assertTrue(e.model.tools.single().isEmpty())
        assertEquals(LearnTuning.BATCH_MAX, Regex("\\[n\\d+]").findAll(e.model.input(0)).count())
        val s = e.runner.state.value
        assertEquals(LearnStatus.Idle, s.status)
        assertEquals(0, s.pending)
        assertEquals(e.now(), s.lastDistilledAtMs)
        val f = s.feed.getValue("com.shop")
        assertEquals(LearnFeed(captured = 12, distilled = 12, batches = 1, accepted = 1), f)
        assertEquals(1, e.store.saves)
        assertEquals(listOf("Hiking"), e.store.data.topics.map { it.label })
        assertEquals(setOf("com.shop"), e.store.data.topics.single().evidence.keys)
        assertEquals(listOf("Hiking"), e.runner.topics.value.map { it.label })
    }

    @Test fun lockedSendsNothingCancelsInFlightAndKeepsEvents() = runTest {
        val e = Env(this)
        e.locked.value = true
        runCurrent()
        e.post(count = 12)
        assertEquals(LearnStatus.Locked, e.runner.state.value.status)
        assertTrue(e.model.calls.isEmpty())
        // Sent after unlocking; locking mid-send cancels it and the events stay
        e.model.gate = CompletableDeferred()
        e.locked.value = false
        runCurrent()
        assertEquals(1, e.model.calls.size)
        assertTrue(e.runner.requestActive)
        e.locked.value = true
        runCurrent()
        assertFalse(e.runner.requestActive)
        assertEquals(1, e.model.cancelled)
        assertEquals(12, e.runner.state.value.pending)
        assertEquals(0, e.runner.state.value.feed.getValue("com.shop").failed)
        // Unlock again: the same batch is sent again
        e.model.gate = null
        e.model.reply = { newTopic("n1") }
        e.locked.value = false
        runCurrent()
        assertEquals(2, e.model.calls.size)
        assertEquals(0, e.runner.state.value.pending)
    }

    // The lock cancelled the request, but the model ignored the cancellation and answered later; meanwhile a new batch is already in flight after unlocking: the late one must not touch anything
    @Test fun staleRequestReturningLateDoesNotTouchTheNewerBatch() = runTest {
        val e = Env(this)
        e.model.reply = { newTopic("n1") }
        val late = CompletableDeferred<Unit>()
        e.model.late = late
        e.post(count = LearnTuning.DUE_COUNT)
        assertTrue(e.runner.requestActive)
        e.locked.value = true
        runCurrent()
        assertFalse(e.runner.requestActive)
        e.model.gate = CompletableDeferred()
        e.locked.value = false
        runCurrent()
        assertEquals(2, e.model.calls.size)
        assertTrue(e.runner.requestActive)
        late.complete(Unit)
        runCurrent()
        assertTrue("The new batch is still in flight", e.runner.requestActive)
        assertEquals(LearnStatus.Sending, e.runner.state.value.status)
        assertEquals(0, e.runner.state.value.pending)
        e.model.gate!!.complete(Unit)
        runCurrent()
        assertEquals(listOf("Hiking"), e.store.data.topics.map { it.label })
        assertEquals("The late 'budget used up' does not count", LearnStatus.Idle, e.runner.state.value.status)
    }

    @Test fun busyWaits() = runTest {
        val e = Env(this)
        e.busy.value = true
        runCurrent()
        e.post(count = 12)
        assertEquals(LearnStatus.Busy, e.runner.state.value.status)
        assertTrue(e.model.calls.isEmpty())
        e.busy.value = false
        runCurrent()
        assertEquals(1, e.model.calls.size)
    }

    // The model replied but the reply is unreadable: this batch is dropped without retry; the next batch pauses for a while before sending (no timer; after the pause it waits for the next event)
    @Test fun unreadableReplyDropsTheBatchAndHoldsTheNextOne() = runTest {
        val e = Env(this)
        e.model.reply = { "I cannot help with that." }
        e.post(count = 12)
        assertEquals(1, e.model.calls.size)
        assertEquals(0, e.runner.state.value.buffered)
        assertEquals(1, e.runner.state.value.feed.getValue("com.shop").failed)
        // Another full batch right away: paused, not sent
        e.post(count = 12)
        assertEquals(1, e.model.calls.size)
        assertEquals(LearnStatus.Waiting, e.runner.state.value.status)
        assertEquals(12, e.runner.state.value.pending)
        e.busy.value = true; runCurrent(); e.busy.value = false; runCurrent()
        assertEquals(1, e.model.calls.size)
        // Even when due there is no timer; it is sent only when something happens
        wait(LearnTuning.failureHoldMs(1))
        assertEquals(1, e.model.calls.size)
        e.model.reply = { newTopic("n1") }
        e.post(pkg = "com.other")
        assertEquals(2, e.model.calls.size)
        assertEquals(listOf("com.shop", "com.shop"), e.model.packages())
        // After one success the pause ends: another app's full batch is sent immediately
        e.post(pkg = "com.other", count = 11)
        assertEquals(3, e.model.calls.size)
    }

    // When the model has a problem, the due apps are not sent and failed batch after batch
    @Test fun oneFailureDoesNotCascadeAcrossApps() = runTest {
        val e = Env(this)
        e.model.error = ModelError.Server(500)
        e.locked.value = true
        runCurrent()
        e.post(pkg = "com.a", count = 12)
        e.post(pkg = "com.b", count = 12)
        e.post(pkg = "com.c", count = 12)
        e.locked.value = false
        runCurrent()
        assertEquals(1, e.model.calls.size)
        assertEquals(24, e.runner.state.value.pending)
        assertEquals(LearnStatus.Waiting, e.runner.state.value.status)
        // Consecutive failures pause longer step by step: 2, 5, 15, 30 minutes, then always 30 minutes
        var expected = 1
        for (hold in listOf(2, 5, 15, 30, 30)) {
            wait(hold * 60_000L - 1)
            e.busy.value = true; runCurrent(); e.busy.value = false; runCurrent()
            assertEquals("Not sent before $hold minutes have passed", expected, e.model.calls.size)
            wait(1)
            e.busy.value = true; runCurrent(); e.busy.value = false; runCurrent()
            if (expected < 3) expected++
            assertEquals(expected, e.model.calls.size)
        }
        // Three apps each lost one batch, and then there is nothing left to send
        assertEquals(0, e.runner.state.value.buffered)
    }

    // The model was never reached (the model is only on the home network and the user is out): this batch is kept, paused for a while and retried, and digested once connected
    @Test fun unreachableModelKeepsTheBatchAndRetriesLater() = runTest {
        val e = Env(this)
        e.model.error = ModelError.Network()
        e.post(count = 12)
        assertEquals(1, e.model.calls.size)
        assertEquals(12, e.runner.state.value.pending)
        assertEquals(1, e.runner.state.value.feed.getValue("com.shop").failed)
        assertEquals(LearnStatus.Waiting, e.runner.state.value.status)
        assertFalse(e.runner.requestActive)
        e.post()
        assertEquals(1, e.model.calls.size)
        wait(LearnTuning.failureHoldMs(1))
        e.post()
        assertEquals(2, e.model.calls.size)
        assertEquals(14, e.runner.state.value.pending)
        // The second failure pauses for 5 minutes
        wait(LearnTuning.failureHoldMs(1))
        e.post()
        assertEquals(2, e.model.calls.size)
        // Connected: the same batch (the oldest 12) is sent and digested
        e.model.error = null
        e.model.reply = { newTopic("n1") }
        wait(LearnTuning.failureHoldMs(2))
        e.post()
        assertEquals(3, e.model.calls.size)
        assertEquals(e.model.input(0).substringAfter("Notifications"), e.model.input(2).substringAfter("Notifications"))
        assertEquals(listOf("Hiking"), e.store.data.topics.map { it.label })
        assertEquals(4, e.runner.state.value.pending)
        assertEquals(12, e.runner.state.value.feed.getValue("com.shop").distilled)
    }

    // Building the model (which decrypts the key) fails: not a problem with this batch, so it is kept; also pause for a while so that every notice does not trigger another error
    @Test fun modelBuildFailureKeepsTheBatchAndHolds() = runTest {
        val e = Env(this)
        e.buildFails = true
        e.post(count = 12)
        assertEquals(1, e.builds)
        assertTrue(e.model.calls.isEmpty())
        assertEquals(12, e.runner.state.value.pending)
        assertEquals(1, e.runner.state.value.feed.getValue("com.shop").failed)
        assertEquals(LearnStatus.Waiting, e.runner.state.value.status)
        e.post(count = 5)
        assertEquals(1, e.builds)
        e.buildFails = false
        e.model.reply = { newTopic("n1") }
        wait(LearnTuning.failureHoldMs(1))
        e.post()
        assertEquals(2, e.builds)
        assertEquals(1, e.model.calls.size)
        assertEquals(6, e.runner.state.value.pending)
    }

    // The user opens the digest page: no longer paused, and anything due is tried once right away (probably just changed a setting)
    @Test fun openingThePageLiftsTheHold() = runTest {
        val e = Env(this)
        e.model.error = ModelError.Network()
        e.post(count = 12)
        assertEquals(1, e.model.calls.size)
        e.model.error = null
        e.model.reply = { newTopic("n1") }
        e.runner.open()
        runCurrent()
        assertEquals(2, e.model.calls.size)
        assertEquals(0, e.runner.state.value.pending)
        assertEquals(LearnStatus.Idle, e.runner.state.value.status)
    }

    // Turn the digest off and on again: counting starts from scratch, without the previous pause
    @Test fun switchingOffForgetsTheHold() = runTest {
        val e = Env(this)
        e.model.error = ModelError.Server(500)
        e.post(count = 12)
        assertEquals(1, e.model.calls.size)
        e.on = false
        e.runner.clear(); e.runner.poke()
        e.on = true
        e.runner.poke()
        e.model.error = null
        e.post(count = 12)
        assertEquals(2, e.model.calls.size)
    }

    @Test fun timeoutCountsAsFailure() = runTest {
        val e = Env(this)
        e.model.gate = CompletableDeferred()
        e.post(count = 12)
        wait(LearnTuning.TIMEOUT_MS)
        assertEquals(1, e.runner.state.value.feed.getValue("com.shop").failed)
        assertEquals(0, e.runner.state.value.buffered)
        assertEquals(1, e.model.calls.size)
    }

    @Test fun budgetExhaustedIsQuietAndKeepsEvents() = runTest {
        val e = Env(this)
        e.model.error = ModelError.ProactiveBudgetExceeded(1, 1)
        e.post(count = 12)
        assertEquals(1, e.model.calls.size)
        assertEquals(LearnStatus.BudgetUsedUp, e.runner.state.value.status)
        assertEquals(12, e.runner.state.value.pending)
        // No more sending that day
        e.post()
        e.busy.value = true; runCurrent(); e.busy.value = false; runCurrent()
        assertEquals(1, e.model.calls.size)
        // No sending either when the ledger reaches its limit
        val f = Env(this)
        // The request-count limit follows the token limit; the digest is counted as a whole
        f.calls = ProactiveBudget.callLimit(ProactiveBudget.DEFAULT_DAILY_LIMIT)
        f.post(count = 12)
        assertTrue(f.model.calls.isEmpty())
        assertEquals(LearnStatus.BudgetUsedUp, f.runner.state.value.status)
    }

    @Test fun consentMismatchStops() = runTest {
        val e = Env(this)
        e.effective = TriageTarget("p2", "Other", "m2")
        e.post(count = 12)
        assertEquals(LearnStatus.NeedsConsent, e.runner.state.value.status)
        assertTrue(e.model.calls.isEmpty())
        // The model was switched mid-send: the result is not used and the events stay
        e.effective = target
        e.model.gate = CompletableDeferred()
        e.runner.poke(); runCurrent()
        assertEquals(1, e.model.calls.size)
        e.effective = TriageTarget("p2", "Other", "m2")
        e.model.reply = { newTopic("n1") }
        e.model.gate!!.complete(Unit)
        runCurrent()
        assertTrue(e.store.data.topics.isEmpty())
        assertEquals(12, e.runner.state.value.pending)
        assertEquals(LearnStatus.NeedsConsent, e.runner.state.value.status)
    }

    // At the gate check the model was the one consented to, but by the time the model is built the config was changed to another: do not send, the events stay pending digest
    @Test fun targetChangedBetweenTheGateAndTheBuildSendsNothing() = runTest {
        val e = Env(this)
        e.built = target.copy(providerId = "p2")
        e.post(count = LearnTuning.DUE_COUNT)
        assertTrue("The text was not sent", e.model.calls.isEmpty())
        assertFalse(e.runner.requestActive)
        val s = e.runner.state.value
        assertEquals(LearnStatus.NeedsConsent, s.status)
        assertEquals(LearnTuning.DUE_COUNT, s.pending)
        assertEquals(0, s.feed.getValue("com.shop").batches)
        e.built = null
        e.runner.poke()
        runCurrent()
        assertEquals(1, e.model.calls.size)
    }

    @Test fun optedOutAppIsNeverSent() = runTest {
        val e = Env(this)
        e.optOut += "com.chat"
        e.post(pkg = "com.chat", count = 20)
        assertEquals(0, e.runner.state.value.buffered)
        e.post(pkg = "com.shop", count = 5)
        // Collected first, then turned off: what was collected is removed
        e.optOut += "com.shop"
        e.runner.poke(); runCurrent()
        assertEquals(0, e.runner.state.value.buffered)
        wait(3_600_000)
        e.post(pkg = "com.chat")
        assertTrue(e.model.calls.isEmpty())
    }

    @Test fun switchOffClearsAndCapturesNothing() = runTest {
        val e = Env(this)
        e.post(count = 3)
        e.on = false
        e.runner.clear(); e.runner.poke(); runCurrent()
        assertEquals(LearnStatus.Off, e.runner.state.value.status)
        assertEquals(0, e.runner.state.value.buffered)
        e.post(count = 12)
        assertEquals(0, e.runner.state.value.buffered)
        assertTrue(e.model.calls.isEmpty())
    }

    // The pool has more topics than there are slots shown to the model: the topic this batch's app has confirmed itself is shown to the model even if weak (so the model can cite it if it infers the same thing again,
    // otherwise it could only start another with a similar name); other apps' batches are still picked by strength only, and it is not their turn
    @Test fun theAppsOwnTopicsAreShownToTheModelEvenWhenWeak() = runTest {
        val e = Env(this)
        val today = 20_000L
        val old = start - 5 * LearnTuning.DAY_MS
        e.store.data = TopicPoolData(topics =
            (0 until LearnTuning.EXISTING_MAX + 10).map {
                ObservedTopic("kn$it", TopicKind.Interest, "News $it", start, start, mapOf("com.news" to listOf(today - 2, today - 1, today)))
            } + ObservedTopic("kshop", TopicKind.Shopping, "Tents", old, old, mapOf("com.shop" to listOf(today - 5))))
        e.post(count = 12)
        val lines = e.model.input(0).lines()
        assertEquals(LearnTuning.EXISTING_MAX, lines.count { it.contains("] kind: ") })
        // Ranked first (the topic name is on the line after that, in the untrusted block)
        assertEquals("Tents", lines[lines.indexOfFirst { it.contains("] kind: ") } + 1])
        e.post(pkg = "com.other", count = 12)
        assertEquals(listOf("com.shop", "com.other"), e.model.packages())
        assertFalse(e.model.input(1).contains("Tents"))
    }

    @Test fun lateOutcomeReachesTheTopic() = runTest {
        val e = Env(this)
        e.model.reply = { newTopic("n1") }
        e.post(count = 12)
        e.runner.removed("k1", NotificationListenerService.REASON_CLICK)
        e.runner.removed("k2", NotificationListenerService.REASON_CANCEL_ALL)
        assertEquals(1, e.store.data.topics.single().opened)
        assertEquals(2, e.store.saves)
    }

    // After 'sensitive-category inference' is turned off, notices that had been filed under sensitive topics and are opened later: not added on
    @Test fun lateOutcomeSkipsSensitiveTopicsWhenTheSwitchIsOff() = runTest {
        val e = Env(this)
        e.sensitive = true
        e.model.reply = { """{"signals":[{"ids":["n1","n2"],"new":{"kind":"interest","label":"Diabetes","sensitive":true}}]}""" }
        e.post(count = 12)
        assertTrue(e.store.data.topics.single().sensitive)
        e.sensitive = false
        val saves = e.store.saves
        e.runner.removed("k1", NotificationListenerService.REASON_CLICK)
        assertEquals(0, e.store.data.topics.single().opened)
        assertEquals(saves, e.store.saves)
        // Turn the switch on again: ones opened afterwards are added as usual
        e.sensitive = true
        e.runner.removed("k2", NotificationListenerService.REASON_CLICK)
        assertEquals(1, e.store.data.topics.single().opened)
    }

    @Test fun unreadablePoolIsNotOverwritten() = runTest {
        val e = Env(this)
        e.store.failLoad = true
        e.post(count = 12)
        assertEquals(LearnStatus.StoreUnavailable, e.runner.state.value.status)
        assertTrue(e.model.calls.isEmpty())
        assertEquals(0, e.store.saves)
        assertEquals(12, e.runner.state.value.pending)
        e.store.failLoad = false
        e.post()
        assertEquals(1, e.model.calls.size)
    }

    @Test fun sensitiveSwitch() = runTest {
        val e = Env(this)
        val flagged = """{"signals":[{"ids":["n1"],"new":{"kind":"interest","label":"Diabetes","sensitive":true}}]}"""
        e.model.reply = { flagged }
        e.post(count = 12)
        assertTrue(e.model.input(0).contains("Sensitive topics: not allowed"))
        assertTrue(e.store.data.topics.isEmpty())
        e.sensitive = true
        e.post(count = 12)
        assertTrue(e.model.input(1).contains("Sensitive topics: allowed"))
        assertTrue(e.store.data.topics.single().sensitive)
        // Turn off and choose delete: deleted and saved
        e.sensitive = false
        val saves = e.store.saves
        e.runner.deleteSensitive()
        assertTrue(e.store.data.topics.isEmpty())
        assertEquals(saves + 1, e.store.saves)
    }

    // ---- Contacts and relationships ----

    private val aliceReply =
        """{"signals":[{"ids":["n1","n2"],"new":{"kind":"interest","label":"Hiking"}}],"contacts":[{"ids":["n1","n2","n3"],"type":"person","relation":"friend","name":"Mallory"}]}"""

    @Test fun contactsRideOnTheSameSingleRequest() = runTest {
        val e = Env(this)
        e.model.reply = { aliceReply }
        e.chat("0|com.chat|7|null|1", "Alice", count = 6)
        e.chat("0|com.chat|8|null|1", "Promo", count = 6)
        // Same as in the first part: 12 items, only one request is sent
        assertEquals(1, e.model.calls.size)
        assertTrue(e.model.input(0).lines().contains("Contacts: on"))
        val c = e.contacts.data.contacts.single()
        // The name comes from the notification title, not from the model
        assertEquals("Alice", c.name)
        assertEquals("com.chat", c.packageName)
        assertEquals(listOf(e.store.data.topics.single().id), c.topics)
        val f = e.runner.state.value.feed.getValue("com.chat")
        assertEquals(1, f.contactsAccepted)
        assertEquals(0, f.contactDroppedTotal)
        assertEquals(listOf("Alice"), e.runner.contactsView.value.contacts.map { it.name })
        // Only the hash of the key and title, not the original key
        assertFalse(c.id.contains("com.chat") || c.id.contains("Alice"))
    }

    // Topics are saved before contacts: the moment a contact is saved, the topic it links to is already in the saved topic pool
    @Test fun topicsAreSavedBeforeTheContactsThatLinkToThem() = runTest {
        val e = Env(this)
        val order = ArrayList<String>()
        var danglingAtSave: Set<String>? = null
        e.store.onSave = { order += "topics" }
        e.contacts.onSave = {
            order += "contacts"
            val saved = e.store.data.topics.map { it.id }.toSet()
            danglingAtSave = e.contacts.data.contacts.flatMap { it.topics }.toSet() - saved
        }
        e.model.reply = { aliceReply }
        e.chat("0|com.chat|7|null|1", "Alice", count = 6)
        e.chat("0|com.chat|8|null|1", "Promo", count = 6)
        assertEquals(listOf("topics", "contacts"), order)
        assertEquals(emptySet<String>(), danglingAtSave)
        assertEquals(1, e.contacts.data.contacts.single().topics.size)
    }

    @Test fun optedOutAppRecordsNoContacts() = runTest {
        val e = Env(this)
        e.optOut += "com.chat"
        e.model.reply = { aliceReply }
        e.chat("a", "Alice", count = 20)
        wait(3_600_000)
        e.post(pkg = "com.chat")
        assertTrue(e.model.calls.isEmpty())
        assertEquals(0, e.contacts.saves)
    }

    @Test fun consentMismatchDiscardsContactsToo() = runTest {
        val e = Env(this)
        e.model.gate = CompletableDeferred()
        e.model.reply = { aliceReply }
        e.chat("a", "Alice", count = 12)
        e.effective = TriageTarget("p2", "Other", "m2")
        e.model.gate!!.complete(Unit)
        runCurrent()
        assertTrue(e.contacts.data.contacts.isEmpty())
        assertTrue(e.store.data.topics.isEmpty())
        assertEquals(12, e.runner.state.value.pending)
    }

    @Test fun pageActionsOnContacts() = runTest {
        val e = Env(this)
        e.model.reply = { aliceReply }
        e.chat("a", "Alice", count = 12)
        val id = e.contacts.data.contacts.single().id
        e.runner.setContactRelation(id, ContactRelation.Family)
        assertEquals(ContactRelation.Family, e.contacts.data.contacts.single().userRelation)
        // Delete a topic: the link on the contact is removed too
        e.runner.deleteTopic(e.store.data.topics.single().id)
        assertTrue(e.contacts.data.contacts.single().topics.isEmpty())
        // Delete a contact: the same conversation is no longer recorded
        e.runner.deleteContact(id)
        assertTrue(e.contacts.data.contacts.isEmpty())
        assertEquals(1, e.runner.contactsView.value.blocked)
        e.chat("a", "Alice", count = 12)
        assertTrue(e.contacts.data.contacts.isEmpty())
        assertEquals(1, e.runner.state.value.feed.getValue("com.chat").contactDropped[ContactDrop.Blocked])
        e.runner.allowDeletedContacts()
        assertEquals(0, e.runner.contactsView.value.blocked)
        e.chat("a", "Alice", count = 12)
        assertEquals(1, e.contacts.data.contacts.size)
        // Clearing one app's, or clear all: contacts are removed too, but this does not block
        e.runner.clearApp("com.chat")
        assertTrue(e.contacts.data.contacts.isEmpty())
        assertEquals(0, e.runner.contactsView.value.blocked)
        e.chat("a", "Alice", count = 12)
        assertEquals(1, e.contacts.data.contacts.size)
        e.runner.clearAll()
        assertTrue(e.contacts.data.contacts.isEmpty())
        assertTrue(e.store.data.topics.isEmpty())
        assertEquals(0, e.runner.contactsView.value.blocked)
    }

    // Merging one topic into another on the topics page: only the merged-into one is saved and the evidence moves over; links on contacts point to it; notices that had been filed under the merged-away one
    // and are opened later count toward it; if the model proposes the merged-away name again, no new one is started. Merging is not deleting: it does not go into 'do not record again' and no pending deletion is recorded
    @Test fun mergingATopicMovesItsEvidenceLinksAndName() = runTest {
        val e = Env(this)
        e.model.reply = { aliceReply }
        repeat(12) { e.runner.capture(NoticeRecord("a$it", "com.chat", e.now(), "Alice", "message $it")) }
        runCurrent()
        val hiking = e.store.data.topics.single().id
        assertEquals(listOf(hiking), e.contacts.data.contacts.single().topics)
        e.model.reply = { newTopic("n1", label = "Trails") }
        e.post(count = 12)
        val trails = e.store.data.topics.single { it.label == "Trails" }.id
        e.runner.mergeTopic(hiking, trails)
        val merged = e.store.data.topics.single()
        assertEquals(trails, merged.id)
        assertEquals("Trails", merged.label)
        assertEquals(setOf("com.chat", "com.shop"), merged.evidence.keys)
        assertEquals(listOf(trails), e.runner.topics.value.map { it.id })
        assertEquals(listOf(trails), e.contacts.data.contacts.single().topics)
        assertEquals(listOf(trails), e.runner.contactsView.value.contacts.single().topics)
        assertTrue(e.store.data.blocked.isEmpty())
        assertEquals(0, e.runner.topicsBlocked.value)
        // Both saved: nothing is recorded as still to redo
        assertTrue(e.purges.topicPurges.isEmpty())
        assertTrue(e.purges.contactPurges.isEmpty())
        // The chat notice filed under 'Hiking' is only opened now
        e.runner.removed("a0", NotificationListenerService.REASON_CLICK)
        assertEquals(1, e.store.data.topics.single().opened)
        // The model proposes 'Hiking' again: counted toward 'Trails'
        e.model.reply = { newTopic("n1") }
        e.post(count = 12)
        assertEquals(listOf("Trails"), e.store.data.topics.map { it.label })
        assertFalse(LearnDrop.Blocked in e.runner.state.value.feed.getValue("com.shop").dropped)
        // Another process: what is stored is the merged result, and the name is still recognised
        assertEquals(1, e.store.data.merged.size)
        val again = newProcess(e)
        again.open()
        assertEquals(listOf(trails), again.topics.value.map { it.id })
        // The same one, already gone: do nothing and do not save
        val saves = e.store.saves
        e.runner.mergeTopic(trails, trails)
        e.runner.mergeTopic(hiking, trails)
        assertEquals(saves, e.store.saves)
    }

    /** Two topics 'Hiking' (linked to Alice's conversation in a chat app) and 'Trails'. Returns the ids of both. */
    private fun TestScope.hikingAndTrails(e: Env): Pair<String, String> {
        e.model.reply = { aliceReply }
        repeat(12) { e.runner.capture(NoticeRecord("a$it", "com.chat", e.now(), "Alice", "message $it")) }
        runCurrent()
        e.model.reply = { newTopic("n1", label = "Trails") }
        e.post(count = 12)
        val hiking = e.store.data.topics.single { it.label == "Hiking" }.id
        assertEquals(listOf(hiking), e.contacts.data.contacts.single().topics)
        return hiking to e.store.data.topics.single { it.label == "Trails" }.id
    }

    // The merge was not saved (storage full and the like), then the user deleted the merged result, which was not saved either, and the process died. On the next read both topics are still in the file,
    // and both the merge and the delete must be redone - redoing only the delete would bring the merged-away one back with its evidence, and its name would not be in 'do not record again'
    @Test fun anUnsavedMergeIsRedoneBeforeTheDeleteThatFollowedIt() = runTest {
        val e = Env(this)
        val (hiking, trails) = hikingAndTrails(e)
        e.store.failSave = true
        e.runner.mergeTopic(hiking, trails)
        e.runner.deleteTopic(trails)
        assertEquals(2, e.store.data.topics.size)
        assertEquals(2, e.purges.topicPurges.size)
        e.store.failSave = false
        val again = newProcess(e)
        again.open()
        assertTrue(again.topics.value.isEmpty())
        assertTrue(e.store.data.topics.isEmpty())
        // Both names are in 'do not record again'
        assertEquals(setOf(TopicPool.fingerprint("Hiking"), TopicPool.fingerprint("Trails")), e.store.data.blocked.toSet())
        assertTrue(e.purges.topicPurges.isEmpty())
        // Contacts no longer link to them
        assertTrue(e.contacts.data.contacts.single().topics.isEmpty())
    }

    // Only the merge was not saved and the process died: redone on the next read without the user merging again; the merged-away name is still recognised
    @Test fun anUnsavedMergeIsRedoneWhenThePoolLoadsAgain() = runTest {
        val e = Env(this)
        val (hiking, trails) = hikingAndTrails(e)
        e.store.failSave = true
        e.runner.mergeTopic(hiking, trails)
        assertEquals(2, e.store.data.topics.size)
        e.store.failSave = false
        val again = newProcess(e)
        again.open()
        assertEquals(listOf(trails), e.store.data.topics.map { it.id })
        assertEquals(setOf("com.chat", "com.shop"), e.store.data.topics.single().evidence.keys)
        assertEquals(mapOf(TopicPool.fingerprint("Hiking") to trails), e.store.data.merged)
        assertTrue(e.store.data.blocked.isEmpty())
        assertEquals(listOf(trails), e.contacts.data.contacts.single().topics)
        assertTrue(e.purges.topicPurges.isEmpty())
        // Once saved it is no longer remembered: another process does not redo it and does not save extra
        val saves = e.store.saves
        newProcess(e).open()
        assertEquals(saves, e.store.saves)
    }

    // At the moment of the merge the contacts file could not be read (keystore briefly unavailable), while the topics were merged and saved as usual. Once the contacts are readable:
    // links to the merged-away topic are re-pointed to the one merged into, and are not removed as links pointing at nothing
    @Test fun contactLinksFollowAMergeMadeWhileContactsWereUnreadable() = runTest {
        val e = Env(this)
        val (hiking, trails) = hikingAndTrails(e)
        e.contacts.failLoad = true
        val later = newProcess(e)
        later.open()
        later.mergeTopic(hiking, trails)
        assertEquals(listOf(trails), e.store.data.topics.map { it.id })
        assertEquals(listOf(hiking), e.contacts.data.contacts.single().topics)
        assertEquals(1, e.purges.contactPurges.size)
        e.contacts.failLoad = false
        later.open()
        assertEquals(listOf(trails), e.contacts.data.contacts.single().topics)
        assertEquals(listOf(trails), later.contactsView.value.contacts.single().topics)
        assertTrue(e.purges.contactPurges.isEmpty())
    }

    // The contacts were changed but not saved and the process died: redone on the next read
    @Test fun contactLinksFollowAMergeWhoseContactSaveFailed() = runTest {
        val e = Env(this)
        val (hiking, trails) = hikingAndTrails(e)
        e.contacts.failSave = true
        e.runner.mergeTopic(hiking, trails)
        assertEquals(listOf(trails), e.store.data.topics.map { it.id })
        assertEquals(listOf(hiking), e.contacts.data.contacts.single().topics)
        e.contacts.failSave = false
        val again = newProcess(e)
        again.open()
        assertEquals(listOf(trails), e.contacts.data.contacts.single().topics)
        assertTrue(e.purges.contactPurges.isEmpty())
    }

    // A merge must be recorded on both the topics and the contacts. The process dies after recording (neither file was changed yet): on the next read both are redone, and links on contacts are re-pointed
    @Test fun aMergeRecordedJustBeforeTheProcessDiedIsRedoneOnBothStores() = runTest {
        class Died : Error("process death")
        val e = Env(this)
        val (hiking, trails) = hikingAndTrails(e)
        e.purges.afterTopicWrite = { throw Died() }
        try {
            e.runner.mergeTopic(hiking, trails)
            org.junit.Assert.fail("the injected death should interrupt the merge")
        } catch (_: Died) {}
        assertEquals(2, e.store.data.topics.size)
        assertEquals(listOf(hiking), e.contacts.data.contacts.single().topics)
        val again = newProcess(e)
        again.open()
        assertEquals(listOf(trails), e.store.data.topics.map { it.id })
        assertEquals(listOf(trails), e.contacts.data.contacts.single().topics)
        assertTrue(e.purges.topicPurges.isEmpty())
        assertTrue(e.purges.contactPurges.isEmpty())
    }

    // 'Delete' and 'merge into another' on the same name: whichever was done later counts, also when redone after an unsaved change and process death:
    // first delete 'Tea' (interest), then merge another one with the same name (shopping) into 'Drinks': 'Tea' counts as merged away and is not in 'do not record again'
    @Test fun unsavedDeletesAndMergesAreRedoneInTheOrderTheUserMadeThem() = runTest {
        fun topic(id: String, kind: TopicKind, label: String) = ObservedTopic(id, kind, label, start, start, mapOf("com.shop" to listOf(20_000L)))
        val tea = TopicPool.fingerprint("Tea")
        val e = Env(this)
        e.store.data = TopicPoolData(topics = listOf(
            topic("k1", TopicKind.Interest, "Tea"), topic("k3", TopicKind.Shopping, "Tea"), topic("k4", TopicKind.Routine, "Drinks")))
        e.runner.open()
        e.store.failSave = true
        e.runner.deleteTopic("k1")
        e.runner.mergeTopic("k3", "k4")
        assertEquals(0, e.runner.topicsBlocked.value)
        e.store.failSave = false
        newProcess(e).open()
        assertEquals(listOf("k4"), e.store.data.topics.map { it.id })
        assertEquals("k4", e.store.data.merged[tea])
        assertFalse(tea in e.store.data.blocked)
        // The other way round: merge one away first, then delete another with the same name: 'Tea' is no longer recorded
        val f = Env(this)
        f.store.data = TopicPoolData(topics = listOf(
            topic("k1", TopicKind.Interest, "Tea"), topic("k3", TopicKind.Shopping, "Tea"), topic("k4", TopicKind.Routine, "Drinks")))
        f.runner.open()
        f.store.failSave = true
        f.runner.mergeTopic("k3", "k4")
        f.runner.deleteTopic("k1")
        f.store.failSave = false
        newProcess(f).open()
        assertEquals(listOf("k4"), f.store.data.topics.map { it.id })
        assertTrue(f.store.data.merged.isEmpty())
        assertTrue(tea in f.store.data.blocked)
    }

    // Two topics with the same name are merged into two different targets one after the other: the name counts toward the target merged later, and redoing forwards or backwards must both come out right
    @Test fun theLaterOfTwoSameNameMergesWinsAfterAReplay() = runTest {
        fun topic(id: String, kind: TopicKind, label: String) = ObservedTopic(id, kind, label, start, start, mapOf("com.shop" to listOf(20_000L)))
        for (reverse in listOf(false, true)) {
            val e = Env(this)
            e.store.data = TopicPoolData(topics = listOf(
                topic("k1", TopicKind.Interest, "Tea"), topic("k2", TopicKind.Interest, "Coffee"),
                topic("k3", TopicKind.Shopping, "Tea"), topic("k4", TopicKind.Shopping, "Drinks")))
            e.runner.open()
            e.store.failSave = true
            val ops = listOf("k1" to "k2", "k3" to "k4").let { if (reverse) it.reversed() else it }
            ops.forEach { (from, into) -> e.runner.mergeTopic(from, into) }
            e.store.failSave = false
            newProcess(e).open()
            assertEquals("reverse=$reverse", ops.last().second, e.store.data.merged[TopicPool.fingerprint("Tea")])
        }
    }

    // The target is a topic just digested and not yet saved (storage full and the like): do not merge then. The marker holds only the two ids; once the process dies the target is not in the file,
    // so this merge cannot be redone; if it merged, the user would see it merged, but after a restart the merged-away one would come back and the target would be gone
    @Test fun aMergeIntoATopicThatIsNotSavedYetIsNotDone() = runTest {
        val e = Env(this)
        e.model.reply = { newTopic("n1") }
        e.post(count = 12)
        val hiking = e.store.data.topics.single().id
        e.store.failSave = true
        e.model.reply = { newTopic("n1", label = "Trails") }
        e.post(count = 12)
        val trails = e.runner.topics.value.single { it.label == "Trails" }.id
        assertEquals(listOf(hiking), e.store.data.topics.map { it.id })
        e.runner.mergeTopic(hiking, trails)
        // Not merged: both are still there and nothing is recorded
        assertEquals(setOf(hiking, trails), e.runner.topics.value.map { it.id }.toSet())
        assertTrue(e.purges.topicPurges.isEmpty())
        assertTrue(e.purges.contactPurges.isEmpty())
        // Once it can be saved: save the topic pool first, then merge
        e.store.failSave = false
        e.runner.mergeTopic(hiking, trails)
        assertEquals(listOf(trails), e.store.data.topics.map { it.id })
        assertEquals(listOf(trails), e.runner.topics.value.map { it.id })
        assertTrue(e.purges.topicPurges.isEmpty())
    }

    // Two merges in a row, neither saved: redo them in order, following through to the last one merged into
    @Test fun unsavedMergesInARowEndUpOnTheLastTopic() = runTest {
        val e = Env(this)
        val (hiking, trails) = hikingAndTrails(e)
        e.model.reply = { newTopic("n1", label = "Camping") }
        e.post(count = 12)
        val camping = e.store.data.topics.single { it.label == "Camping" }.id
        e.store.failSave = true
        e.contacts.failSave = true
        e.runner.mergeTopic(hiking, trails)
        e.runner.mergeTopic(trails, camping)
        assertEquals(3, e.store.data.topics.size)
        e.store.failSave = false
        e.contacts.failSave = false
        val again = newProcess(e)
        again.open()
        assertEquals(listOf(camping), e.store.data.topics.map { it.id })
        assertEquals(mapOf(TopicPool.fingerprint("Hiking") to camping, TopicPool.fingerprint("Trails") to camping), e.store.data.merged)
        assertEquals(listOf(camping), e.contacts.data.contacts.single().topics)
        assertTrue(e.purges.topicPurges.isEmpty())
        assertTrue(e.purges.contactPurges.isEmpty())
    }

    // The user merged away a topic the in-flight request is going to cite: the reply still cites the merged-away one, it is counted toward the one merged into and is not dropped as 'deleted'
    @Test fun aReplyCitingATopicMergedMeanwhileCountsOnTheOther() = runTest {
        val e = Env(this)
        e.model.reply = { newTopic("n1") }
        e.post(count = 12)
        e.model.reply = { newTopic("n1", label = "Trails") }
        e.post(count = 12)
        val hiking = e.store.data.topics.single { it.label == "Hiking" }.id
        val trails = e.store.data.topics.single { it.label == "Trails" }.id
        wait(LearnTuning.DAY_MS)
        e.model.gate = CompletableDeferred()
        e.post(count = 12)
        assertEquals(3, e.model.calls.size)
        // Which position 'Hiking' has among the topics shown to the model this time
        val lines = e.model.input(2).lines()
        val ref = lines[lines.indexOf("Hiking") - 1].substringAfter("[").substringBefore("]")
        e.model.reply = { """{"signals":[{"ids":["n1"],"topic":"$ref"}]}""" }
        e.runner.mergeTopic(hiking, trails)
        e.model.gate!!.complete(Unit)
        runCurrent()
        val t = e.store.data.topics.single()
        assertEquals(trails, t.id)
        assertEquals(2, t.days)
        assertFalse(LearnDrop.NotApplied in e.runner.state.value.feed.getValue("com.shop").dropped)
    }

    @Test fun unreadableContactStoreDoesNotBlockTopics() = runTest {
        val e = Env(this)
        e.contacts.failLoad = true
        e.model.reply = { aliceReply }
        e.chat("a", "Alice", count = 12)
        assertEquals(1, e.model.calls.size)
        assertTrue(e.model.input(0).lines().contains("Contacts: off"))
        assertEquals(1, e.store.data.topics.size)
        assertEquals(0, e.contacts.saves)
        e.runner.open()
        assertEquals(0, e.contacts.saves)
    }

    private fun seededTopics() = TopicPoolData(topics = listOf(
        ObservedTopic("ka", TopicKind.Interest, "Hiking", 1L, start, mapOf("com.shop" to listOf(20_000L), "com.chat" to listOf(20_000L))),
        ObservedTopic("kb", TopicKind.Interest, "Diabetes", 1L, start, mapOf("com.chat" to listOf(20_000L)), sensitive = true),
    ))

    private fun seededContacts() = ContactPoolData(contacts = listOf(
        ObservedContact("c1", "com.chat", "Alice", 1L, start, relationVotes = mapOf(ContactRelation.Partner to listOf(20_000L)), days = listOf(20_000L)),
        ObservedContact("c2", "com.mail", "Bob", 1L, start, days = listOf(20_000L)),
    ))

    // On 'clear all' all four stores are unreadable: delete the files too instead of doing nothing (an unreadable store has no other way out)
    @Test fun clearAllWorksWhenNothingCanBeRead() = runTest {
        val e = Env(this)
        e.digest = true
        e.store.data = seededTopics(); e.store.brokenCopies = 1
        e.contacts.data = seededContacts(); e.contacts.brokenCopies = 2
        e.digestStore.data = DigestData(days = listOf(DayDigest(20_000, start, listOf(DigestLine("A line", apps = listOf("com.shop"))))))
        e.journal.data = NoticeJournalData(sinceMs = start, entries = listOf(NoticeEntry("com.shop", start, "t", text = "x")))
        e.store.failLoad = true; e.contacts.failLoad = true; e.digestStore.failLoad = true; e.journal.failLoad = true
        e.purges.topicPurges = setOf("com.old"); e.purges.contactPurges = setOf("com.old")
        e.runner.clearAll()
        assertEquals(1, e.store.wipes)
        assertEquals(1, e.contacts.wipes)
        assertEquals(1, e.digestStore.wipes)
        assertEquals(1, e.journal.wipes)
        assertTrue(e.digestStore.data.days.isEmpty())
        assertEquals(null, e.journal.data)
        assertEquals(0, e.store.brokenCopies)
        assertEquals(0, e.contacts.brokenCopies)
        assertTrue(e.store.data.topics.isEmpty())
        assertTrue(e.contacts.data.contacts.isEmpty())
        // All cleared, so the remembered pending deletions need not be done
        assertEquals(emptySet<String>(), e.purges.topicPurges)
        assertEquals(emptySet<String>(), e.purges.contactPurges)
        // Works as usual afterwards: no need to wait until readable
        e.model.reply = { newTopic("n1") }
        e.post(count = 12)
        assertEquals(listOf("Hiking"), e.store.data.topics.map { it.label })
    }

    // 'Clear all' is readable but cannot be saved: the file still has the old content and would be read back on the next start - delete the file
    @Test fun clearAllDeletesTheFileWhenTheEmptyPoolCannotBeSaved() = runTest {
        val e = Env(this)
        e.store.data = seededTopics()
        e.contacts.data = seededContacts()
        e.runner.open()
        e.store.failSave = true; e.contacts.failSave = true
        e.runner.clearAll()
        assertEquals(1, e.store.wipes)
        assertEquals(1, e.contacts.wipes)
        assertTrue(e.store.data.topics.isEmpty())
        assertTrue(e.contacts.data.contacts.isEmpty())
        assertTrue(e.runner.topics.value.isEmpty())
    }

    // When turning off 'sensitive-category inference' and deleting, the store is unreadable: record it and delete first once readable (still remembered if the process dies: recorded in LearnPurges)
    @Test fun sensitiveDeleteIsMadeUpWhenTheStoresCanBeReadAgain() = runTest {
        val e = Env(this)
        e.store.data = seededTopics()
        e.contacts.data = seededContacts()
        e.store.failLoad = true; e.contacts.failLoad = true
        e.runner.deleteSensitive()
        assertEquals(2, e.store.data.topics.size)
        assertEquals(setOf(LearnRunner.PURGE_SENSITIVE), e.purges.topicPurges)
        assertEquals(setOf(LearnRunner.PURGE_SENSITIVE), e.purges.contactPurges)
        // Another process (new LearnRunner, same record): the pending deletion is done as soon as it is readable, before any other operation
        e.store.failLoad = false; e.contacts.failLoad = false
        val again = LearnRunner(
            TriageHooks(target = { target }, model = { null }, tokensToday = { 0 }, callsToday = { 0 },
                usageVersion = { MutableStateFlow(0L) }, busy = MutableStateFlow(false)),
            on = { true }, consent = { null }, budgetLimit = { 1 }, language = { "English" }, eligible = { true }, sensitive = { false },
            store = e.store, contactStore = e.contacts, purges = e.purges, clock = { e.now() },
        )
        again.open()
        assertEquals(listOf("Hiking"), e.store.data.topics.map { it.label })
        assertTrue(e.contacts.data.contacts.none { ContactRelation.Partner in it.relationVotes })
        assertEquals(2, e.contacts.data.contacts.size)
        assertEquals(emptySet<String>(), e.purges.topicPurges)
        assertEquals(emptySet<String>(), e.purges.contactPurges)
    }

    // 'Clear this app's' is the same; when only one store is unreadable, the readable one is cleared on the spot
    @Test fun clearAppIsMadeUpForTheStoreThatCouldNotBeRead() = runTest {
        val e = Env(this)
        e.store.data = seededTopics()
        e.contacts.data = seededContacts()
        e.contacts.failLoad = true
        e.runner.clearApp("com.chat")
        assertEquals(mapOf("Hiking" to setOf("com.shop")), e.store.data.topics.associate { it.label to it.evidence.keys })
        assertEquals(emptySet<String>(), e.purges.topicPurges)
        assertEquals(setOf("com.chat"), e.purges.contactPurges)
        assertEquals(2, e.contacts.data.contacts.size)
        e.contacts.failLoad = false
        e.runner.open()
        assertEquals(listOf("Bob"), e.contacts.data.contacts.map { it.name })
        assertEquals(emptySet<String>(), e.purges.contactPurges)
    }

    // Deleted but not saved: still remembered (the process dies at this point, and the next read redoes it)
    @Test fun aPurgeThatCouldNotBeSavedStaysPending() = runTest {
        val e = Env(this)
        e.store.data = seededTopics()
        e.contacts.data = seededContacts()
        e.store.failSave = true; e.contacts.failSave = true
        e.runner.clearApp("com.chat")
        assertEquals(setOf("com.chat"), e.purges.topicPurges)
        assertEquals(setOf("com.chat"), e.purges.contactPurges)
        assertEquals(listOf("Hiking"), e.runner.topics.value.map { it.label })
        assertEquals(listOf("Bob"), e.runner.contactsView.value.contacts.map { it.name })
        // The file still has the old content
        assertEquals(2, e.store.data.topics.size)
        assertEquals(2, e.contacts.data.contacts.size)
    }

    // Deleted, not saved at the time, later saved: no longer remembered. Otherwise the next start would delete again and take what was collected after that too
    @Test fun aPurgeIsNotRepeatedOnceItReachedTheDisk() = runTest {
        val e = Env(this)
        e.store.data = seededTopics()
        e.contacts.data = seededContacts()
        e.store.failSave = true; e.contacts.failSave = true
        e.runner.clearApp("com.chat")
        // Saving works again; this app then collects new topics and contacts
        e.store.failSave = false; e.contacts.failSave = false
        e.model.reply = { aliceReply }
        e.chat("a", "Alice", count = 12)
        assertEquals(emptySet<String>(), e.purges.topicPurges)
        assertEquals(emptySet<String>(), e.purges.contactPurges)
        assertEquals(setOf("com.shop", "com.chat"), e.store.data.topics.single().evidence.keys)
        assertEquals(setOf("Alice", "Bob"), e.contacts.data.contacts.map { it.name }.toSet())
        // Open in another process: the newly collected ones are still there
        val again = LearnRunner(
            TriageHooks(target = { target }, model = { null }, tokensToday = { 0 }, callsToday = { 0 },
                usageVersion = { MutableStateFlow(0L) }, busy = MutableStateFlow(false)),
            on = { true }, consent = { null }, budgetLimit = { 1 }, language = { "English" }, eligible = { true }, sensitive = { false },
            store = e.store, contactStore = e.contacts, purges = e.purges, clock = { e.now() },
        )
        again.open()
        assertEquals(setOf("com.shop", "com.chat"), e.store.data.topics.single().evidence.keys)
        assertEquals(setOf("Alice", "Bob"), e.contacts.data.contacts.map { it.name }.toSet())
    }

    // 'Clear' tapped again for the same app in the same process: deleted again (new things may have accumulated in memory since the last time)
    @Test fun askingAgainPurgesAgain() = runTest {
        val e = Env(this)
        e.runner.open()
        e.model.reply = { aliceReply }
        e.chat("a", "Alice", count = 12)
        e.runner.clearApp("com.chat")
        assertTrue(e.store.data.topics.isEmpty())
        e.chat("a", "Alice", count = 12)
        assertEquals(1, e.store.data.topics.size)
        e.runner.clearApp("com.chat")
        assertTrue(e.store.data.topics.isEmpty())
        assertTrue(e.contacts.data.contacts.isEmpty())
        assertEquals(emptySet<String>(), e.purges.topicPurges)
    }

    // The user deleted something: the set-aside old file left when unreadable (it may still hold what was just deleted) is deleted too
    @Test fun deletionsDropTheSetAsideCopies() = runTest {
        val e = Env(this)
        e.store.data = seededTopics()
        e.contacts.data = seededContacts()
        fun copies() { e.store.brokenCopies = 1; e.contacts.brokenCopies = 1 }
        fun gone() = e.store.brokenCopies == 0 && e.contacts.brokenCopies == 0
        copies(); e.runner.open(); assertFalse("Just opening the page does not delete", gone())
        e.runner.deleteTopic("ka"); assertTrue(gone())
        copies(); e.runner.deleteContact("c2"); assertTrue(gone())
        copies(); e.runner.clearApp("com.chat"); assertTrue(gone())
        copies(); e.runner.deleteSensitive(); assertTrue(gone())
        copies(); e.runner.clearAll(); assertTrue(gone())
    }

    // ---- Notice journal (raw notices, used by the 'daily message digest') ----

    private fun TestScope.lockAndUnlock(e: Env) {
        e.locked.value = true; runCurrent(); e.locked.value = false; runCurrent()
    }

    // Recorded only when the 'daily message digest' is on, and only for the apps the digest collects
    @Test fun journalTakesOnlyWhatLearningTakesAndOnlyWhenDigestIsOn() = runTest {
        val e = Env(this)
        e.post(pkg = "com.shop")
        assertEquals(0, e.runner.state.value.journal)
        e.digest = true
        e.optOut += "com.bank"
        e.post(pkg = "com.shop", count = 2)
        e.post(pkg = "com.bank")
        assertEquals(2, e.runner.state.value.journal)
        // With the digest off, nothing is recorded
        e.on = false
        e.post(pkg = "com.shop")
        e.on = true
        lockAndUnlock(e)
        assertEquals(listOf("text 2", "text 3"), e.journal.texts)
    }

    // Saved without a timer: on lock; once 20 segments have piled up; when the watch stops
    @Test fun journalIsSavedOnLockAndEveryTwentyEntries() = runTest {
        val e = Env(this)
        e.digest = true
        e.post(pkg = "com.a", count = 3)
        assertEquals(0, e.journal.saves)
        e.locked.value = true; runCurrent()
        assertEquals(1, e.journal.saves)
        assertEquals(3, e.journal.texts.size)
        e.locked.value = false; runCurrent()
        // Nothing new: unlocking does not save again
        assertEquals(1, e.journal.saves)
        // One app without 12 items sends no request, so alternate apps and look only at saving
        (1..LearnRunner.JOURNAL_FLUSH_EVERY).forEach { e.post(pkg = "com.b${it % 4}") }
        assertEquals(2, e.journal.saves)
        assertEquals(3 + LearnRunner.JOURNAL_FLUSH_EVERY, e.journal.texts.size)
    }

    // Expired ones must be deleted even if no new notice arrives (at the next lock or unlock)
    @Test fun journalExpiresWithoutNewNotifications() = runTest {
        val e = Env(this)
        e.digest = true
        e.post(pkg = "com.a", count = 2)
        lockAndUnlock(e)
        assertEquals(2, e.journal.texts.size)
        wait(NoticeJournal.KEEP_MS + 60_000)
        assertEquals(2, e.journal.texts.size)
        lockAndUnlock(e)
        assertEquals(0, e.journal.texts.size)
        assertEquals(0, e.runner.state.value.journal)
    }

    // Another process: carries on from what was saved last time; the same notice re-posted unchanged is not recorded twice
    @Test fun journalSurvivesARestartWithoutDuplicates() = runTest {
        val e = Env(this)
        e.digest = true
        e.runner.capture(NoticeRecord("k", "com.chat", e.now(), "Parents group", "Meeting tomorrow", sender = "Mr Smith", group = true))
        e.runner.capture(NoticeRecord("g", "com.gone", e.now(), "Other", "Other"))
        lockAndUnlock(e)
        val again = LearnRunner(
            TriageHooks(target = { target }, model = { null }, tokensToday = { 0 }, callsToday = { 0 },
                usageVersion = { MutableStateFlow(0L) }, busy = MutableStateFlow(false)),
            on = { true }, consent = { TriageConsent.of(target) }, budgetLimit = { 1 }, language = { "English" }, eligible = { true }, sensitive = { false },
            store = e.store, digest = { true }, journalStore = e.journal, clock = { e.now() },
        )
        again.capture(NoticeRecord("k", "com.chat", e.now() + 5, "Parents group", "Meeting tomorrow", sender = "Mr Smith", group = true))
        again.capture(NoticeRecord("k", "com.chat", e.now() + 9, "Parents group", "Got it", sender = "Ms Jones", group = true))
        assertEquals(3, again.state.value.journal)
        // Clearing another app's: there is a change, so save once (this instance is not watching, so no lock triggers a save)
        again.clearApp("com.gone")
        assertEquals(listOf("Mr Smith" to "Meeting tomorrow", "Ms Jones" to "Got it"), e.journal.data!!.entries.map { it.sender to it.text })
    }

    /** Another process: the same files, the same remembered pending deletions, a new instance. */
    private fun newProcess(e: Env) = LearnRunner(
        TriageHooks(target = { target }, model = { null }, tokensToday = { 0 }, callsToday = { 0 },
            usageVersion = { MutableStateFlow(0L) }, busy = MutableStateFlow(false)),
        on = { true }, consent = { TriageConsent.of(target) }, budgetLimit = { 1 }, language = { "English" },
        eligible = { it !in e.optOut }, sensitive = { false },
        store = e.store, contactStore = e.contacts, purges = e.purges,
        digest = { true }, journalStore = e.journal, digestStore = e.digestStore, clock = { e.now() }, zone = { ZoneOffset.UTC },
    )

    private fun rawApps(e: Env) = e.journal.data?.entries.orEmpty().map { it.packageName }

    // When the app is no longer digested and the raw notices are unreadable: record it and delete first once readable. Otherwise if the app is allowed again later, the old raw notices would come back
    @Test fun revokedAppsRawTextIsRemovedOnceTheJournalLoadsAgain() = runTest {
        val e = Env(this)
        e.journal.data = NoticeJournalData(sinceMs = e.now() - 2_000, entries = listOf(
            NoticeEntry("com.a", e.now() - 1_000, "Old chat", text = "Raw text from before the revoke"),
            NoticeEntry("com.b", e.now() - 900, "Other", text = "Another app's"),
        ))
        e.digest = true
        e.journal.failLoad = true
        e.optOut += "com.a"
        e.runner.forgetApps(setOf("com.a"))
        assertEquals(setOf("com.a"), e.purges.journalPurges)
        assertEquals("Unreadable, so not wiped whole", 0, e.journal.wipes)
        // Later readable, and this app is allowed again
        e.journal.failLoad = false
        e.optOut -= "com.a"
        val view = e.runner.notices(e.now() - 10_000, e.now() + 1, LearnLevel.Balanced) { SourceTier.High }!!
        assertEquals(listOf("com.b"), view.entries.map { it.packageName })
        assertEquals(listOf("com.b"), rawApps(e))
        assertTrue("Once saved it is no longer remembered", e.purges.journalPurges.isEmpty())
        // Notices that arrive after allowing it again are recorded and kept as usual: another process will not drop them with the last pending deletion
        e.runner.capture(NoticeRecord("n1", "com.a", e.now(), "New chat", "After allowing again"))
        lockAndUnlock(e)
        val again = newProcess(e)
        assertEquals(listOf("com.b", "com.a"), again.notices(e.now() - 10_000, e.now() + 1, LearnLevel.Balanced) { SourceTier.High }!!.entries.map { it.packageName })
    }

    // Deleted but not saved and the process died: the file still has the old content. The remembered pending deletion is redone on the next read
    @Test fun revokedAppsRawTextStaysDeletedAfterAFailedSaveAndARestart() = runTest {
        val e = Env(this)
        e.digest = true
        e.post(pkg = "com.a", count = 2)
        e.post(pkg = "com.b", count = 1)
        lockAndUnlock(e)
        assertEquals(3, rawApps(e).size)
        e.journal.failSave = true
        e.optOut += "com.a"
        e.runner.forgetApps(setOf("com.a"))
        assertEquals("Not saved: the file still has three", 3, rawApps(e).size)
        assertEquals(setOf("com.a"), e.purges.journalPurges)
        e.journal.failSave = false
        e.optOut -= "com.a"
        val again = newProcess(e)
        assertEquals(listOf("com.b"), again.notices(e.now() - 10_000, e.now() + 1, LearnLevel.Balanced) { SourceTier.High }!!.entries.map { it.packageName })
        assertEquals(listOf("com.b"), rawApps(e))
        assertTrue(e.purges.journalPurges.isEmpty())
    }

    // When 'clear this app's' finds the raw notices unreadable: delete the whole file; if even deleting fails, remember this app and redo it once readable
    @Test fun clearingAnAppWhileTheJournalCanNeitherBeReadNorDeletedIsReplayedLater() = runTest {
        val e = Env(this)
        e.journal.data = NoticeJournalData(sinceMs = e.now() - 2_000, entries = listOf(
            NoticeEntry("com.a", e.now() - 1_000, "Old chat", text = "To be cleared"),
            NoticeEntry("com.b", e.now() - 900, "Other", text = "Another app's"),
        ))
        e.digest = true
        e.journal.failLoad = true
        e.journal.failWipe = true
        e.runner.clearApp("com.a")
        // When unreadable it would delete the whole file; if that cannot be deleted, what is remembered is 'clear all'
        assertEquals(setOf(":all"), e.purges.journalPurges)
        e.journal.failLoad = false
        e.journal.failWipe = false
        assertTrue(newProcess(e).notices(e.now() - 10_000, e.now() + 1, LearnLevel.Balanced) { SourceTier.High }!!.entries.isEmpty())
        assertTrue(e.journal.data!!.entries.isEmpty())
        assertTrue(e.purges.journalPurges.isEmpty())
        // If it can be deleted, the whole file is deleted and nothing is left to redo
        val e2 = Env(this)
        e2.journal.data = NoticeJournalData(sinceMs = e2.now() - 2_000, entries = listOf(NoticeEntry("com.a", e2.now() - 1_000, "Old chat", text = "To be cleared")))
        e2.digest = true
        e2.journal.failLoad = true
        e2.runner.clearApp("com.a")
        assertEquals(1, e2.journal.wipes)
        assertTrue(e2.purges.journalPurges.isEmpty())
    }

    // The page needs to know which apps still have raw notices kept (package names only): an app with only raw notices and nothing digested yet must also be clearable on its own
    @Test fun stateListsTheAppsThatStillHaveRawText() = runTest {
        val e = Env(this)
        e.digest = true
        e.post(pkg = "com.a", count = 2)
        e.post(pkg = "com.b", count = 1)
        assertEquals(setOf("com.a", "com.b"), e.runner.state.value.journalApps)
        e.runner.clearApp("com.a")
        assertEquals(setOf("com.b"), e.runner.state.value.journalApps)
        // Another process, not watching: when the content page opens, the raw notices are read and the page still lists them
        lockAndUnlock(e)
        val again = newProcess(e)
        assertEquals(emptySet<String>(), again.state.value.journalApps)
        again.open()
        assertEquals(setOf("com.b"), again.state.value.journalApps)
    }

    // On clear all, one store is unreadable and its file cannot be deleted either: it must not count as cleared. Record 'clear all' and clear it once readable
    @Test fun clearAllThatCouldNotWipeAFileIsFinishedWhenItLoadsAgain() = runTest {
        val e = Env(this)
        e.digest = true
        e.store.data = TopicPoolData(topics = listOf(ObservedTopic("k1", TopicKind.Interest, "hiking", 1L, start).on("com.a" to listOf(20_000L, 19_999L))))
        e.contacts.data = ContactPoolData(contacts = listOf(ObservedContact("c1", "com.a", "Alex", 1L, start, days = listOf(20_000L))))
        e.journal.data = NoticeJournalData(sinceMs = e.now() - 2_000, entries = listOf(NoticeEntry("com.a", e.now() - 1_000, "Chat", text = "Raw text")))
        e.digestStore.data = DigestData(days = listOf(DayDigest(20_000, start, listOf(DigestLine("A line", apps = listOf("com.a"))))))
        e.store.failLoad = true; e.store.failWipe = true
        e.contacts.failLoad = true; e.contacts.failWipe = true
        e.journal.failLoad = true; e.journal.failWipe = true
        e.digestStore.failLoad = true; e.digestStore.failWipe = true
        e.runner.clearAll()
        assertEquals(setOf(":all"), e.purges.topicPurges)
        assertEquals(setOf(":all"), e.purges.contactPurges)
        assertEquals(setOf(":all"), e.purges.journalPurges)
        assertEquals(setOf(":all"), e.purges.digestPurges)
        // Storage works again, another process: everything is cleared when read, saved, and no longer remembered
        e.store.failLoad = false; e.store.failWipe = false
        e.contacts.failLoad = false; e.contacts.failWipe = false
        e.journal.failLoad = false; e.journal.failWipe = false
        e.digestStore.failLoad = false; e.digestStore.failWipe = false
        val again = newProcess(e)
        again.open()
        assertTrue(again.topics.value.isEmpty())
        assertTrue(again.contactsView.value.contacts.isEmpty())
        assertTrue(again.digestDays.value.isEmpty())
        assertEquals(0, again.state.value.journal)
        assertTrue(e.store.data.topics.isEmpty())
        assertTrue(e.contacts.data.contacts.isEmpty())
        assertTrue(e.journal.data!!.entries.isEmpty())
        assertTrue(e.digestStore.data.days.isEmpty())
        for (left in listOf(e.purges.topicPurges, e.purges.contactPurges, e.purges.journalPurges, e.purges.digestPurges)) assertTrue(left.isEmpty())
    }

    // A single contact deleted but not saved (already empty in memory, still in the file), then clear all: even if memory is empty the file must be cleared, not just the pending deletion crossed out
    @Test fun clearAllAfterAnUnsavedContactDeleteStillCleansTheFile() = runTest {
        fun seeded() = Env(this).also {
            it.contacts.data = ContactPoolData(contacts = listOf(ObservedContact("c1", "com.a", "Alex", 1L, start, days = listOf(20_000L))))
        }
        // Storage is already fine at clear time: save the empty one and stop remembering
        seeded().let { e ->
            e.contacts.failSave = true
            e.runner.deleteContact("c1")
            assertEquals(setOf(":contact:c1"), e.purges.contactPurges)
            assertEquals("Not saved, still in the file", 1, e.contacts.data.contacts.size)
            e.contacts.failSave = false
            e.runner.clearAll()
            assertTrue(e.contacts.data.contacts.isEmpty())
            assertTrue(e.purges.contactPurges.isEmpty())
            val again = newProcess(e)
            again.open()
            assertTrue(again.contactsView.value.contacts.isEmpty())
        }
        // Still cannot be saved at clear time: fall back to deleting the file
        seeded().let { e ->
            e.contacts.failSave = true
            e.runner.deleteContact("c1")
            e.runner.clearAll()
            assertEquals(1, e.contacts.wipes)
            assertTrue(e.contacts.data.contacts.isEmpty())
            assertTrue(e.purges.contactPurges.isEmpty())
        }
        // At clear time neither saving nor deleting works: the pending deletion must not be lost, record it as 'clear all'; clear after storage works again
        seeded().let { e ->
            e.contacts.failSave = true
            e.runner.deleteContact("c1")
            e.contacts.failWipe = true
            e.runner.clearAll()
            assertEquals(setOf(":all"), e.purges.contactPurges)
            assertEquals(1, e.contacts.data.contacts.size)
            e.contacts.failSave = false
            e.contacts.failWipe = false
            val again = newProcess(e)
            again.open()
            assertTrue(again.contactsView.value.contacts.isEmpty())
            assertTrue(e.contacts.data.contacts.isEmpty())
            assertTrue(e.purges.contactPurges.isEmpty())
        }
    }

    // On the first clear all the contacts were neither saved nor deleted; after storage works again, clear once more in the same process: memory has long been empty, but this time the file must really be cleared
    @Test fun aSecondClearAllFinishesWhatTheFirstCouldNot() = runTest {
        val e = Env(this)
        e.contacts.data = ContactPoolData(contacts = listOf(ObservedContact("c1", "com.a", "Alex", 1L, start, days = listOf(20_000L))))
        e.contacts.failSave = true
        e.contacts.failWipe = true
        e.runner.clearAll()
        assertEquals(setOf(":all"), e.purges.contactPurges)
        assertEquals(1, e.contacts.data.contacts.size)
        e.contacts.failSave = false
        e.contacts.failWipe = false
        e.runner.clearAll()
        assertTrue(e.contacts.data.contacts.isEmpty())
        assertTrue(e.purges.contactPurges.isEmpty())
    }

    // Contacts stored by notification key in the past: when read, those with the same name are merged into one and saved; remembered unsaved deletions (recorded with the old ids) are redone first, and deleted ones do not come back through the merge
    @Test fun storedContactsAreMergedByConversationNameWhenLoaded() = runTest {
        fun old(key: String, title: String) = com.ganguydhrubo.aira.core.proactive.ContactIdentity.of(
            "com.chat", key, title, com.ganguydhrubo.aira.core.proactive.ContactIdStrategy.KeyAndTitle)!!.id
        val e = Env(this)
        e.contacts.data = ContactPoolData(contacts = listOf(
            ObservedContact(old("k1", "Parents group"), "com.chat", "Parents group", 1L, start, days = listOf(19_998L)),
            ObservedContact(old("k2", "Parents group"), "com.chat", "Parents group", 1L, start, days = listOf(19_999L)),
            ObservedContact(old("k3", "Parents group"), "com.chat", "Parents group", 1L, start, days = listOf(20_000L)),
            ObservedContact(old("k4", "Deleted group"), "com.chat", "Deleted group", 1L, start, days = listOf(20_000L)),
            ObservedContact(old("k5", "Deleted group"), "com.chat", "Deleted group", 1L, start, days = listOf(19_999L)),
        ))
        e.purges.contactPurges = setOf(":contact:" + old("k4", "Deleted group"))
        e.runner.open()
        val shown = e.runner.contactsView.value.contacts
        assertEquals(listOf("Parents group"), shown.map { it.name })
        assertEquals(listOf(19_998L, 19_999L, 20_000L), shown.single().days)
        assertTrue(shown.single().established)
        // Saved: the file also has the single merged one, and the remembered deletion is crossed out
        assertEquals(1, e.contacts.data.contacts.size)
        assertTrue(e.contacts.data.contacts.single().id.startsWith("t"))
        assertTrue(e.purges.contactPurges.isEmpty())
        // Read again in another process: nothing is changed any more
        val saves = e.contacts.saves
        val again = newProcess(e)
        again.open()
        assertEquals(1, again.contactsView.value.contacts.size)
        assertEquals(saves, e.contacts.saves)
    }

    // After the identity change was not saved (storage full and the like), the user deleted the converted one, which was not saved either, and the process died. The next read gets the file from before the change:
    // the remembered deletion must count, and those with the same name must not return by changing identity again
    @Test fun aDeleteMadeAfterAnUnsavedMigrationStillHolds() = runTest {
        fun old(key: String, title: String) = com.ganguydhrubo.aira.core.proactive.ContactIdentity.of(
            "com.chat", key, title, com.ganguydhrubo.aira.core.proactive.ContactIdStrategy.KeyAndTitle)!!.id
        val e = Env(this)
        e.contacts.data = ContactPoolData(contacts = listOf(
            ObservedContact(old("k1", "Parents group"), "com.chat", "Parents group", 1L, start, days = listOf(19_999L)),
            ObservedContact(old("k2", "Parents group"), "com.chat", "Parents group", 1L, start, days = listOf(20_000L)),
        ))
        e.contacts.failSave = true
        e.runner.open()
        val merged = e.runner.contactsView.value.contacts.single()
        assertTrue(merged.id.startsWith("t"))
        e.runner.deleteContact(merged.id)
        assertEquals(2, e.contacts.data.contacts.size)
        assertEquals(1, e.purges.contactPurges.size)
        e.contacts.failSave = false
        val again = newProcess(e)
        again.open()
        assertTrue(again.contactsView.value.contacts.isEmpty())
        assertTrue(e.contacts.data.contacts.isEmpty())
        assertTrue(merged.id in e.contacts.data.blocked)
        assertTrue(e.purges.contactPurges.isEmpty())
    }

    // Clear all finishes normally: no remembered pending deletion (earlier remembered ones are crossed out too)
    @Test fun clearAllLeavesNoPendingDeletionsWhenItWorked() = runTest {
        val e = Env(this)
        e.digest = true
        e.post(pkg = "com.a", count = 2)
        e.purges.topicPurges = setOf(":topic:k9")
        e.purges.digestPurges = setOf("com.gone")
        e.purges.journalPurges = setOf("com.gone")
        e.runner.clearAll()
        for (left in listOf(e.purges.topicPurges, e.purges.contactPurges, e.purges.journalPurges, e.purges.digestPurges)) assertTrue(left.toString(), left.isEmpty())
    }

    // A notification key recognised as a repeatedly re-posted status display (navigation announcements and the like): its items just collected and not yet digested are removed, and so are those in the raw notices; other keys are left alone
    @Test fun aKeyRecognisedAsAStatusDisplayLosesWhatItJustAdded() = runTest {
        val e = Env(this)
        e.digest = true
        // An ordinary notice on the same key an hour ago (many apps share one notification key for all pushes): it must not be dropped with them
        e.runner.capture(NoticeRecord("nav", "com.maps", e.now(), "New reviews for places you often visit", "Tap to see"))
        wait(3_600_000L)
        val burst = e.now()
        repeat(3) { i -> e.runner.capture(NoticeRecord("nav", "com.maps", burst + i * 2_000L, "${300 - i * 10} m ahead, turn right", "Some Road")) }
        e.runner.capture(NoticeRecord("promo", "com.maps", burst + 9, "Nearby offers", "Discount voucher credited"))
        runCurrent()
        assertEquals(5, e.runner.state.value.journal)
        e.runner.dropLive("nav", "com.maps", burst + 6_000L - 60_000L)
        assertEquals(listOf("New reviews for places you often visit", "Nearby offers"), e.journal.data!!.entries.map { it.title })
        assertEquals(2, e.runner.state.value.journal)
        // Nothing happens when there is nothing with this key
        val saves = e.journal.saves
        e.runner.dropLive("nothing", "com.maps", 0)
        assertEquals(saves, e.journal.saves)
    }

    // When a key is recognised as a status display, the request writing a partial digest for this app is cancelled: otherwise when the reply comes back, lines written from the raw notices just removed would still enter the digest.
    // Other apps' requests are left alone
    @Test fun aNotesRequestInFlightIsCancelledWhenItsAppTurnsOutToPostAStatusDisplay() = runTest {
        val e = Env(this)
        e.digest = true
        e.post(pkg = "com.maps", count = 19)
        e.model.gate = CompletableDeferred()
        e.model.notesReply = { oneNote }
        e.post(pkg = "com.maps")
        assertTrue(e.runner.requestActive)
        e.runner.dropLive("x", "com.other", 0)
        assertTrue(e.runner.requestActive)
        e.runner.dropLive("k20", "com.maps", e.now() - 60_000L)
        assertFalse(e.runner.requestActive)
        e.model.gate!!.complete(Unit)
        runCurrent()
        assertTrue(e.digestStore.data.notes.isEmpty())
        assertEquals(19, e.runner.state.value.journal)
    }

    // When a status display is recognised, the topic-digest request in flight carries the items it just collected: cancel it and remove those items. Otherwise when the reply comes back, topics digested from them would still be saved;
    // if the lock cancels it once more, they go back to pending digest and are sent to the model again after unlocking
    @Test fun aLearnRequestInFlightIsCancelledWhenItCarriesAStatusDisplay() = runTest {
        val e = Env(this)
        repeat(9) { i -> e.runner.capture(NoticeRecord("normal-$i", "com.maps", e.now(), "Normal notice $i", "Normal content $i")) }
        e.model.gate = CompletableDeferred()
        e.model.reply = { """{"signals":[{"ids":["n10"],"new":{"kind":"routine","label":"Navigation announcements"}}]}""" }
        repeat(3) { i -> e.runner.capture(NoticeRecord("nav", "com.maps", e.now() + i * 2_000L, "Navigation", "NAV_TEXT_$i")) }
        runCurrent()
        assertEquals(1, e.model.calls.size)
        assertTrue(e.runner.requestActive)
        assertTrue(e.model.input(0).contains("NAV_TEXT_0"))
        e.runner.dropLive("nav", "com.maps", e.now() - 60_000L)
        runCurrent()
        assertFalse(e.runner.requestActive)
        assertEquals(1, e.model.cancelled)
        assertEquals(9, e.runner.state.value.pending)
        e.model.gate!!.complete(Unit)
        runCurrent()
        assertTrue(e.store.data.topics.isEmpty())
        // The rest is sent again as usual (after expiry), without those items
        e.model.gate = null
        e.model.reply = { """{"signals":[]}""" }
        wait(LearnTuning.DUE_AGE_MS + 1)
        e.post(pkg = "com.other")
        val resent = e.model.calls.indices.first { it > 0 && e.model.packages()[it] == "com.maps" }
        assertTrue(e.model.input(resent).contains("Normal content 0"))
        assertFalse(e.model.input(resent).contains("NAV_TEXT"))
        // Other keys, and earlier events of this key, in flight are not cancelled
        val f = Env(this)
        f.model.gate = CompletableDeferred()
        f.post(pkg = "com.maps", count = 12)
        assertTrue(f.runner.requestActive)
        f.runner.dropLive("nav", "com.maps", f.now() - 60_000L)
        f.runner.dropLive("k1", "com.maps", f.now() + 1)
        assertTrue(f.runner.requestActive)
    }

    // At the moment a status display is recognised the raw notices cannot be read (keystore briefly unavailable): record it and remove that stretch first once readable, before choosing a batch.
    // Otherwise they would still count as not digested and the next partial digest would send them to the model again. Ordinary notices later on the same key are left alone
    @Test fun aStatusDisplaysRawTextIsRemovedOnceTheJournalLoadsAgain() = runTest {
        val e = Env(this)
        e.digest = true
        val since = start - 60_000L
        val keyId = com.ganguydhrubo.aira.core.proactive.NoticeDedup.idOf("nav")
        e.journal.data = NoticeJournalData(sinceMs = start - 3_600_000L, entries = listOf(
            NoticeEntry("com.maps", start - 3_000_000L, "Earlier normal notice", text = "Same key", keyId = keyId),
            NoticeEntry("com.maps", start - 30_000L, "Navigation", text = "300 m ahead, turn right", keyId = keyId),
            NoticeEntry("com.maps", start - 20_000L, "Navigation", text = "200 m ahead, turn right", keyId = keyId),
            NoticeEntry("com.maps", start - 10_000L, "Nearby offers", text = "Other key", keyId = "other"),
            NoticeEntry("com.maps", start + 600_000L, "Later normal notice", text = "Same key", keyId = keyId),
        ))
        e.journal.failLoad = true
        e.runner.dropLive("nav", "com.maps", since)
        assertEquals(1, e.purges.journalPurges.size)
        assertEquals(5, e.journal.data!!.entries.size)
        e.journal.failLoad = false
        e.runner.open()
        assertEquals(listOf("Earlier normal notice", "Nearby offers", "Later normal notice"), e.journal.data!!.entries.map { it.title })
        assertTrue(e.purges.journalPurges.isEmpty())
    }

    // Raw notices were removed but not saved and the process died: the file still has the old content and the next read redoes it
    @Test fun aStatusDisplaysRawTextRemovalSurvivesAFailedSave() = runTest {
        val e = Env(this)
        e.digest = true
        wait(60_000L)
        repeat(3) { i -> e.runner.capture(NoticeRecord("nav", "com.maps", e.now() - 6_000L + i * 2_000L, "${300 - i * 10} m ahead, turn right", "Some Road")) }
        e.runner.capture(NoticeRecord("promo", "com.maps", e.now() - 9, "Nearby offers", "Discount voucher credited"))
        runCurrent()
        lockAndUnlock(e)
        assertEquals(4, e.journal.data!!.entries.size)
        e.journal.failSave = true
        e.runner.dropLive("nav", "com.maps", e.now() - 60_000L)
        assertEquals(4, e.journal.data!!.entries.size)
        assertEquals(1, e.purges.journalPurges.size)
        e.journal.failSave = false
        val again = newProcess(e)
        again.open()
        assertEquals(listOf("Nearby offers"), e.journal.data!!.entries.map { it.title })
        assertTrue(e.purges.journalPurges.isEmpty())
    }

    // Every clearing path must take the raw notices away too (the same kind as 'removing queued ones after disabling an app')
    @Test fun journalFollowsEveryPurgePath() = runTest {
        fun Env.seed(): Env {
            digest = true
            post(pkg = "com.a", count = 2)
            post(pkg = "com.b", count = 1)
            return this
        }
        fun apps(e: Env) = e.journal.data?.entries.orEmpty().map { it.packageName }
        // Untick, disable in 'App access', 'do not digest from it': in all cases this app is no longer digested, and then look again
        Env(this).seed().let { e ->
            e.optOut += "com.a"
            e.runner.forgetApps(setOf("com.a"))
            assertEquals(listOf("com.b"), apps(e))
            assertEquals(1, e.runner.state.value.journal)
        }
        // Clear this app's
        Env(this).seed().let { e ->
            e.runner.clearApp("com.a")
            assertEquals(listOf("com.b"), apps(e))
        }
        // Clear all
        Env(this).seed().let { e ->
            lockAndUnlock(e)
            assertEquals(3, apps(e).size)
            e.runner.clearAll()
            assertEquals(emptyList<String>(), apps(e))
            assertEquals(0, e.runner.state.value.journal)
        }
        // Turn off the 'daily message digest'
        Env(this).seed().let { e ->
            lockAndUnlock(e)
            e.digest = false
            e.runner.poke()
            assertEquals(emptyList<String>(), apps(e))
            assertTrue(e.journal.wipes > 0)
            assertEquals(0, e.runner.state.value.journal)
        }
        // Turn off the digest, turn off the proactive feature (both go through clear)
        Env(this).seed().let { e ->
            lockAndUnlock(e)
            e.on = false
            e.runner.clear()
            assertEquals(emptyList<String>(), apps(e))
            assertEquals(0, e.runner.state.value.journal)
        }
    }

    // The journal is briefly unreadable: do not record or save (do not overwrite with an empty one); 'clear all' and 'clear this app's' still delete the file
    @Test fun unreadableJournalIsNeverOverwrittenButCanStillBeWiped() = runTest {
        val e = Env(this)
        e.digest = true
        e.post(pkg = "com.a", count = 2)
        lockAndUnlock(e)
        val saved = e.journal.data
        // Another process, unreadable at this point
        e.journal.failLoad = true
        val again = LearnRunner(
            TriageHooks(target = { target }, model = { null }, tokensToday = { 0 }, callsToday = { 0 },
                usageVersion = { MutableStateFlow(0L) }, busy = MutableStateFlow(false)),
            on = { true }, consent = { TriageConsent.of(target) }, budgetLimit = { 1 }, language = { "English" }, eligible = { true }, sensitive = { false },
            store = e.store, digest = { true }, journalStore = e.journal, clock = { e.now() },
        )
        val saves = e.journal.saves
        again.capture(NoticeRecord("x", "com.a", e.now(), "t", "new"))
        again.poke()
        assertEquals(saves, e.journal.saves)
        assertEquals(saved, e.journal.data)
        again.clearApp("com.a")
        assertEquals(null, e.journal.data)
        e.journal.data = saved
        again.clearAll()
        assertEquals(null, e.journal.data)
    }

    // ---- Level 1 of the daily message digest: partial digests ----

    private val oneNote = """{"notes":[{"ids":["e1","e2"],"text":"Your order has shipped"}]}"""

    // An app has piled up 20 segments not yet digested: send one batch (only this app, no tools), record the lines and their basis, and do not send this batch again
    @Test fun notesBatchIsSentWhenDueAndStoredWithItsGrounds() = runTest {
        val e = Env(this)
        e.digest = true
        e.model.notesReply = { oneNote }
        e.post(pkg = "com.shop", count = LearnTuning.NOTES_DUE_COUNT - 1)
        // The topic-digest batch (12 items) was sent first; the partial digest still needs one more segment
        assertEquals(listOf(false), e.model.calls.indices.map(e.model::isNotes))
        e.post(pkg = "com.shop")
        assertEquals(listOf(false, true), e.model.calls.indices.map(e.model::isNotes))
        assertTrue(e.model.tools.last().isEmpty())
        assertEquals(LearnTuning.NOTES_BATCH_MAX, Regex("\\[e\\d+] time:").findAll(e.model.input(1)).count())
        val note = e.digestStore.data.notes.single()
        assertEquals("Your order has shipped", note.text)
        assertEquals("com.shop", note.packageName)
        assertEquals(2, note.count)
        assertEquals(listOf("Your order has shipped"), e.runner.digestNotes.value.map { it.text })
        // These 20 segments are marked as done (the raw notices stay) and are not sent again
        assertEquals(LearnTuning.NOTES_DUE_COUNT, e.journal.data!!.entries.count { it.noted })
        e.busy.value = true; runCurrent(); e.busy.value = false; runCurrent()
        assertEquals(2, e.model.calls.size)
        assertEquals(LearnStatus.Waiting, e.runner.state.value.status)
    }

    // If fewer than 20 segments have piled up, the oldest one is still sent after two hours (looked at only when something happens, no timer)
    @Test fun notesBatchIsSentWhenItsOldestEntryIsOldEnough() = runTest {
        val e = Env(this)
        e.digest = true
        e.model.notesReply = { oneNote }
        e.post(pkg = "com.a", count = 3)
        wait(LearnTuning.NOTES_DUE_AGE_MS)
        assertTrue(e.model.calls.none { e.model.isNotes(e.model.calls.indexOf(it)) })
        // The topic-digest batch (past 30 minutes) is sent first, and after it comes back the partial digest follows
        e.post(pkg = "com.other")
        assertEquals(listOf("com.a" to false, "com.a" to true), e.model.calls.indices.map { e.model.packages()[it] to e.model.isNotes(it) })
        assertEquals(1, e.digestStore.data.notes.size)
    }

    // Reply unreadable: this batch counts as done (the same batch is not sent again), pause for a while; never connected: kept, and after a pause the same batch is sent again
    @Test fun notesFailuresFollowTheSameRulesAsLearning() = runTest {
        val e = Env(this)
        e.digest = true
        e.model.reply = { """{"signals":[]}""" }
        e.model.notesReply = { "I cannot do that." }
        e.post(pkg = "com.a", count = 20)
        assertEquals(1, e.model.calls.indices.count(e.model::isNotes))
        assertEquals(20, e.journal.data!!.entries.count { it.noted })
        assertTrue(e.digestStore.data.notes.isEmpty())
        assertEquals(LearnStatus.Waiting, e.runner.state.value.status)
        // Not connected
        val f = Env(this)
        f.digest = true
        f.model.reply = { """{"signals":[]}""" }
        f.post(pkg = "com.a", count = 19)
        f.model.error = ModelError.Network()
        f.post(pkg = "com.a")
        val notesCalls = { f.model.calls.indices.count(f.model::isNotes) }
        assertEquals(1, notesCalls())
        assertEquals(0, f.journal.data?.entries.orEmpty().count { it.noted })
        f.model.error = null
        f.model.notesReply = { oneNote }
        f.busy.value = true; runCurrent(); f.busy.value = false; runCurrent()
        assertEquals("Nothing sent while paused", 1, notesCalls())
        wait(LearnTuning.failureHoldMs(1))
        f.busy.value = true; runCurrent(); f.busy.value = false; runCurrent()
        assertEquals(2, notesCalls())
        assertEquals(listOf("Your order has shipped"), f.digestStore.texts)
    }

    // Lock: the partial digest being sent is cancelled, that batch stays, and it is sent again after unlocking
    @Test fun lockCancelsTheNotesRequestAndKeepsTheBatch() = runTest {
        val e = Env(this)
        e.digest = true
        e.post(pkg = "com.a", count = 19)
        e.model.gate = CompletableDeferred()
        e.model.notesReply = { oneNote }
        e.post(pkg = "com.a")
        assertTrue(e.runner.requestActive)
        e.locked.value = true; runCurrent()
        assertFalse(e.runner.requestActive)
        assertTrue(e.digestStore.data.notes.isEmpty())
        e.model.gate = null
        e.locked.value = false; runCurrent()
        assertEquals(listOf("Your order has shipped"), e.digestStore.texts)
    }

    // All the clearing paths take the piled-up lines away; turning the switch off does not (it only deletes the raw notices); a result that comes back for a request cleared in flight must not bring back what was cleared
    @Test fun notesFollowEveryPurgePath() = runTest {
        fun seeded(): Env = Env(this).also { e ->
            e.digest = true
            e.model.notesReply = { oneNote }
            e.post(pkg = "com.a", count = 20)
            e.post(pkg = "com.b", count = 20)
            assertEquals(listOf("com.a", "com.b"), e.digestStore.data.notes.map { it.packageName })
        }
        fun apps(e: Env) = e.digestStore.data.notes.map { it.packageName }
        seeded().let { e -> e.optOut += "com.a"; e.runner.forgetApps(setOf("com.a")); assertEquals(listOf("com.b"), apps(e)); assertEquals(1, e.runner.digestNotes.value.size) }
        seeded().let { e -> e.runner.clearApp("com.a"); assertEquals(listOf("com.b"), apps(e)) }
        seeded().let { e -> e.runner.clearAll(); assertEquals(emptyList<String>(), apps(e)); assertTrue(e.runner.digestNotes.value.isEmpty()) }
        // Turn off the 'daily message digest', turn off the main switch: raw notices are deleted, lines already written stay (still visible and deletable on the page)
        seeded().let { e ->
            e.digest = false; e.runner.poke()
            assertEquals(listOf("com.a", "com.b"), apps(e)); assertEquals(0, e.digestStore.wipes); assertEquals(null, e.journal.data)
            assertEquals(2, e.runner.digestNotes.value.size)
        }
        seeded().let { e ->
            e.on = false; e.runner.clear()
            assertEquals(listOf("com.a", "com.b"), apps(e)); assertEquals(0, e.digestStore.wipes); assertEquals(null, e.journal.data)
        }
        seeded().let { e ->
            val id = e.digestStore.data.notes.first().id
            e.runner.deleteNote(id)
            assertEquals(listOf("com.b"), apps(e))
        }
        // Cleared while in flight
        val e = Env(this)
        e.digest = true
        e.post(pkg = "com.a", count = 19)
        e.model.gate = CompletableDeferred()
        e.model.notesReply = { oneNote }
        e.post(pkg = "com.a")
        assertTrue(e.runner.requestActive)
        e.runner.clearAll()
        assertFalse(e.runner.requestActive)
        e.model.gate!!.complete(Unit)
        runCurrent()
        assertTrue(e.digestStore.data.notes.isEmpty())
        assertEquals(null, e.journal.data)
    }

    // Opening a partial-digest line on the page gives the notices of that period and that app that are still stored; those past two days are gone; after the 'daily message digest' is turned off it says 'off'
    @Test fun aNotesRawNotificationsCanBeLookedUpWhileTheyLast() = runTest {
        val e = Env(this)
        e.digest = true
        e.model.notesReply = { oneNote }
        e.post(pkg = "com.shop", count = 20)
        val note = e.digestStore.data.notes.single()
        val found = e.runner.rawFor(note) as RawNotices.Found
        assertTrue(found.entries.isNotEmpty())
        assertTrue(found.entries.all { it.packageName == "com.shop" && it.atMs in note.fromMs..note.toMs })
        wait(NoticeJournal.KEEP_MS + 1)
        assertEquals(RawNotices.Found(emptyList()), e.runner.rawFor(note))
        e.digest = false
        assertEquals(RawNotices.Off, e.runner.rawFor(note))
        e.digest = true
        e.on = false
        assertEquals(RawNotices.Off, e.runner.rawFor(note))
    }

    // ---- Level 2 of the daily message digest: day digests ----

    private val oneLine = """{"lines":[{"ids":["s1"],"text":"Your order has shipped, arriving today"}]}"""
    private fun TestScope.nudge(e: Env) { e.busy.value = true; runCurrent(); e.busy.value = false; runCurrent() }

    /** An environment where there is one partial-digest line today. */
    private fun TestScope.withANote(): Env = Env(this).also { e ->
        e.digest = true
        e.model.notesReply = { oneNote }
        e.model.dayReply = { oneLine }
        e.post(pkg = "com.shop", count = 20)
        assertEquals(listOf("learn", "notes"), e.model.kinds)
    }

    // After a day is over (looked at only when something happens) that day's lines are combined into one; the request contains only the lines and the app names; once done it is not redone
    @Test fun dayDigestIsMadeOnceTheDayIsOver() = runTest {
        val e = withANote()
        nudge(e)
        assertFalse("Not made automatically on the same day", "day" in e.model.kinds)
        wait(LearnTuning.DAY_MS)
        assertFalse("No timer", "day" in e.model.kinds)
        nudge(e)
        assertEquals("day", e.model.kinds.last())
        val input = e.model.input(e.model.calls.lastIndex)
        assertTrue(input, "[s1] app: App shop" in input && "Your order has shipped" in input)
        assertFalse("No raw notices", "text 1" in input || "title 1" in input)
        assertTrue(e.model.tools.last().isEmpty())
        val d = e.digestStore.data.days.single()
        assertEquals(20_000L, d.day)
        assertFalse(d.partial)
        assertEquals(listOf("Your order has shipped, arriving today"), d.lines.map { it.text })
        assertEquals(listOf("com.shop"), d.lines.single().apps)
        assertEquals(listOf(20_000L), e.runner.digestDays.value.map { it.day })
        val calls = e.model.calls.size
        nudge(e)
        assertEquals(calls, e.model.calls.size)
    }

    // The one-sentence overview given by the model together with the lines is stored for the page; the task cannot get it (the notification-reading tool and the part brought into the task take only from the lines)
    @Test fun theBriefIsStoredForThePageAndNeverGivenToTasks() = runTest {
        val e = withANote()
        e.model.dayReply = { """{"lines":[{"ids":["s1"],"text":"Your order has shipped"}],"brief":"Overview for the page only"}""" }
        e.runner.digestToday()
        runCurrent()
        assertEquals("Overview for the page only", e.digestStore.data.days.single().brief)
        assertEquals("Overview for the page only", e.runner.digestDays.value.single().brief)
        val tier = { _: String -> SourceTier.High }
        val given = e.runner.digests(DigestLevel.Day, LearnLevel.Aggressive, tier)!!
        assertEquals(listOf("Your order has shipped"), given.digests.single().lines.map { it.text })
        assertFalse("Overview for the page only" in e.runner.observed(LearnLevel.Aggressive, tier).orEmpty())
        // On redo the model did not give one: the previous one is not kept
        e.model.dayReply = { """{"lines":[{"ids":["s1"],"text":"Your order has shipped"}]}""" }
        e.runner.digestToday()
        runCurrent()
        assertEquals("", e.digestStore.data.days.single().brief)
    }

    private val fiveNotes = """{"notes":[""" + (1..5).joinToString(",") { """{"ids":["e$it"],"text":"Event $it"}""" } + "]}"

    // Once today's lines have piled up, without the user tapping: when something happens, a 'so far' one is made automatically; no new lines, or not long enough since the last one, and it is not made again; after the day is over the complete one is redone
    @Test fun todaysDigestIsMadeWithoutBeingAskedOnceEnoughNotesHaveGathered() = runTest {
        val e = Env(this)
        e.digest = true
        e.model.notesReply = { fiveNotes }
        e.model.dayReply = { oneLine }
        e.post(pkg = "com.shop", count = 20)
        assertEquals("Nobody tapped, it made one itself", "day", e.model.kinds.last())
        val d = e.digestStore.data.days.single()
        assertTrue(d.partial)
        assertEquals(20_000L, d.day)
        // No new lines: not redone even when something happens (even if long enough since the last one)
        nudge(e)
        wait(LearnTuning.TODAY_AUTO_INTERVAL_MS)
        nudge(e)
        assertEquals(e.model.kinds.toString(), 1, e.model.kinds.count { it == "day" })
        // After the day is over: redo the complete one
        wait(LearnTuning.DAY_MS)
        nudge(e)
        assertEquals("day", e.model.kinds.last())
        assertFalse(e.digestStore.data.days.single { it.day == 20_000L }.partial)
    }

    // The replies of several automatic attempts today were all unreadable: no more automatic tries; but this does not count against 'the complete one for that day', which is still made after the day is over
    @Test fun unreadableAutomaticDigestsDoNotUseUpTheFullDigestsTries() = runTest {
        val e = Env(this)
        e.digest = true
        e.model.notesReply = { fiveNotes }
        e.model.dayReply = { "I cannot do that." }
        e.post(pkg = "com.shop", count = 20)
        repeat(8) {
            nudge(e)
            wait(LearnTuning.FAILURE_HOLD_MS.last())
        }
        assertEquals(LearnTuning.DAY_TRIES_MAX, e.model.kinds.count { it == "day" })
        assertTrue(e.digestStore.data.days.isEmpty())
        e.model.dayReply = { oneLine }
        wait(LearnTuning.DAY_MS)
        nudge(e)
        val d = e.digestStore.data.days.single()
        assertEquals(20_000L, d.day)
        assertFalse("The complete one was still made", d.partial)
    }

    // The user deleted today's one: it is not automatically made again (even when new lines come)
    @Test fun aDeletedTodayIsNotMadeAgainByItself() = runTest {
        val e = Env(this)
        e.digest = true
        e.model.notesReply = { fiveNotes }
        e.model.dayReply = { oneLine }
        e.post(pkg = "com.shop", count = 20)
        assertTrue(e.digestStore.data.days.single().partial)
        e.runner.deleteDay(20_000L)
        runCurrent()
        val days = e.model.kinds.count { it == "day" }
        wait(LearnTuning.TODAY_AUTO_INTERVAL_MS)
        e.post(pkg = "com.shop", count = 20)
        nudge(e)
        assertEquals(days, e.model.kinds.count { it == "day" })
    }

    // When the model is built it states which kind of request will be sent: long replies (partial, day, week, month digests) must not share one short limit with judging
    @Test fun everyRequestSaysWhichKindItIsWhenTheModelIsBuilt() = runTest {
        val e = withANote()
        assertEquals(listOf(ProactiveCall.Learn, ProactiveCall.Notes), e.asked)
        e.model.weekReply = { weekLine }
        e.model.monthReply = { monthLine }
        e.runner.digestMonth()
        runCurrent()
        assertEquals(listOf("day", "week", "month"), e.model.kinds.takeLast(3))
        assertEquals(listOf(ProactiveCall.Day, ProactiveCall.Span, ProactiveCall.Span), e.asked.takeLast(3))
    }

    // The user taps 'digest today so far': one marked 'so far' is made right away; after the day is over the complete one is redone
    @Test fun todayOnDemandIsPartialAndIsRedoneAfterTheDay() = runTest {
        val e = withANote()
        e.runner.digestToday()
        runCurrent()
        assertEquals("day", e.model.kinds.last())
        assertTrue(e.digestStore.data.days.single().partial)
        // Only another tap makes it again; tapping when there are no lines today sends no request
        val calls = e.model.calls.size
        nudge(e)
        assertEquals(calls, e.model.calls.size)
        e.model.dayReply = { """{"lines":[{"ids":["s1"],"text":"A complete one"}]}""" }
        wait(LearnTuning.DAY_MS)
        nudge(e)
        val d = e.digestStore.data.days.single()
        assertFalse(d.partial)
        assertEquals(listOf("A complete one"), d.lines.map { it.text })
        val empty = Env(this)
        empty.digest = true
        empty.runner.digestToday()
        runCurrent()
        assertTrue(empty.model.calls.isEmpty())
    }

    // That day still has notices without a partial digest: do the partial digest first, then the day digest
    @Test fun dayDigestWaitsForTheDaysNotes() = runTest {
        val e = withANote()
        e.post(pkg = "com.mail", count = 3)
        wait(LearnTuning.DAY_MS)
        nudge(e)
        val after = e.model.kinds.drop(2)
        assertEquals("day", after.last())
        assertTrue(after.toString(), after.indexOf("notes") in 0 until after.lastIndex)
        assertTrue("[s2]" in e.model.input(e.model.calls.lastIndex))
    }

    // The reply is always unreadable: at most 3 tries for the same day in one process; not reaching the model does not count
    @Test fun unreadableDayDigestIsTriedAFewTimesOnly() = runTest {
        val e = withANote()
        e.model.dayReply = { "I cannot do that." }
        wait(LearnTuning.DAY_MS)
        repeat(8) {
            nudge(e)
            wait(LearnTuning.FAILURE_HOLD_MS.last())
        }
        assertEquals(LearnTuning.DAY_TRIES_MAX, e.model.kinds.count { it == "day" })
        assertTrue(e.digestStore.data.days.isEmpty())
    }

    // Clearing paths: clearing this app's and clear all take the day digests away; turning off the 'daily message digest' does not; a request cleared in flight is not written back; a single day can be deleted
    @Test fun dayDigestFollowsThePurgePaths() = runTest {
        fun TestScope.made(): Env = withANote().also { e ->
            wait(LearnTuning.DAY_MS)
            nudge(e)
            assertEquals(1, e.digestStore.data.days.single().lines.size)
        }
        made().let { e -> e.runner.clearApp("com.shop"); assertTrue(e.digestStore.data.days.single().lines.isEmpty()) }
        made().let { e -> e.digest = false; e.runner.poke(); assertEquals(1, e.digestStore.data.days.single().lines.size); assertEquals(1, e.runner.digestDays.value.size) }
        made().let { e -> e.runner.clearAll(); assertTrue(e.digestStore.data.days.isEmpty()) }
        // (in this test several environments share one virtual clock, so this one's day is not the first day)
        made().let { e ->
            e.runner.deleteDay(e.digestStore.data.days.single().day)
            // What is left is only the 'deleted' marker: no lines, so readers see nothing
            assertTrue(e.runner.digestDays.value.isEmpty())
            assertTrue(e.digestStore.data.days.single().let { it.removed && it.lines.isEmpty() })
        }
        val e = withANote()
        e.model.gate = CompletableDeferred()
        e.runner.digestToday()
        runCurrent()
        assertTrue(e.runner.requestActive)
        e.runner.clearAll()
        assertFalse(e.runner.requestActive)
        e.model.gate!!.complete(Unit)
        runCurrent()
        assertTrue(e.digestStore.data.days.isEmpty() && e.digestStore.data.notes.isEmpty())
    }

    // Yesterday's digest was already made, and last night's notices were only caught up afterwards: after they are written as lines, yesterday is redone once, only once
    @Test fun aDayIsRedoneOnceWhenLateNotesArrive() = runTest {
        val e = withANote()
        wait(LearnTuning.DAY_MS)
        nudge(e)
        assertEquals(1, e.model.kinds.count { it == "day" })
        e.model.dayReply = { """{"lines":[{"ids":["s1","s2"],"text":"Together with the ones caught up later"}]}""" }
        // Caught up a while later: the posting time is yesterday
        wait(60_000)
        repeat(20) { i -> e.runner.capture(NoticeRecord("late$i", "com.mail", e.now() - LearnTuning.DAY_MS + i, "title", "late $i")) }
        runCurrent()
        nudge(e)
        assertEquals(2, e.model.kinds.count { it == "day" })
        assertEquals(listOf("Together with the ones caught up later"), e.digestStore.data.days.single { it.day == 20_000L }.lines.map { it.text })
        val calls = e.model.calls.size
        nudge(e)
        assertEquals(calls, e.model.calls.size)
    }

    // While the day digest is in flight, one of the apps is no longer digested: the request is cancelled and that app's lines appear in no line; afterwards it is redone with the rest
    @Test fun purgingAnAppCancelsTheDayRequestInFlight() = runTest {
        val e = withANote()
        e.post(pkg = "com.mail", count = 20)
        assertEquals(listOf("com.shop", "com.mail"), e.digestStore.data.notes.map { it.packageName })
        e.model.dayReply = { """{"lines":[{"ids":["s1","s2"],"text":"One line combining two apps"}]}""" }
        e.model.gate = CompletableDeferred()
        e.runner.digestToday()
        runCurrent()
        assertTrue(e.runner.requestActive)
        e.optOut += "com.mail"
        e.runner.forgetApps(setOf("com.mail"))
        assertFalse(e.runner.requestActive)
        e.model.gate!!.complete(Unit)
        runCurrent()
        assertTrue(e.digestStore.data.days.isEmpty())
        // Asked again: only one app's lines are left, and the merged line cites a second line that no longer exists, so the whole line is dropped
        e.model.gate = null
        e.runner.digestToday()
        runCurrent()
        val last = e.model.input(e.model.calls.lastIndex)
        assertTrue("[s1]" in last && "[s2]" !in last)
        assertTrue(e.digestStore.data.days.single().lines.isEmpty())
    }

    // ---- The part brought into the task: picked by aggressiveness and source tier ----

    private fun ObservedTopic.on(vararg apps: Pair<String, List<Long>>) = copy(evidence = apps.toMap())

    // Topics and contacts that should have faded long ago (no new digest for a long time, content page never opened, not yet tidied away) are not brought into the task; contacts whose relationship the user set are still brought
    @Test fun observedLeavesOutWhatShouldAlreadyBeForgotten() = runTest {
        val e = Env(this)
        val long = start - 70L * LearnTuning.DAY_MS
        val oldDays = listOf(19_928L, 19_929L, 19_930L)
        e.store.data = TopicPoolData(topics = listOf(
            ObservedTopic("old", TopicKind.Interest, "Very old topic", long, long).on("com.high" to oldDays),
            ObservedTopic("new", TopicKind.Interest, "Recent topic", 1L, start).on("com.high" to listOf(20_000L, 19_999L)),
        ))
        e.contacts.data = ContactPoolData(contacts = listOf(
            ObservedContact("c1", "com.high", "Person long out of contact", long, long, days = oldDays),
            ObservedContact("c2", "com.high", "Person set by user", long, long, days = oldDays, userRelation = ContactRelation.Friend),
            ObservedContact("c3", "com.high", "Recent person", 1L, start, days = listOf(19_998L, 19_999L, 20_000L)),
        ))
        assertTrue(e.store.data.topics.first().retention(e.now()) < LearnTuning.FORGET_BELOW)
        assertTrue(e.contacts.data.contacts.first().retention(e.now()) < LearnTuning.FORGET_BELOW)
        val text = e.runner.observed(LearnLevel.Balanced) { SourceTier.High }!!
        for (yes in listOf("Recent topic", "Recent person", "Person set by user")) assertTrue(yes, yes in text)
        for (no in listOf("Very old topic", "Person long out of contact")) assertFalse(no, no in text)
        // Only not brought: the pool is untouched, and nothing is saved for this (tidying still happens when a new digest is accepted or the content page is opened)
        assertEquals(2, e.store.data.topics.size)
        assertEquals(0, e.store.saves)
        // Only the faded ones left: the whole section is absent
        e.store.data = TopicPoolData(topics = e.store.data.topics.take(1))
        e.contacts.data = ContactPoolData(contacts = e.contacts.data.contacts.take(1))
        val alone = Env(this).also { it.store.data = e.store.data; it.contacts.data = e.contacts.data }
        assertEquals(null, alone.runner.observed(LearnLevel.Balanced) { SourceTier.High })
    }

    @Test fun observedFollowsTheLevelAndTheSourceTier() = runTest {
        val e = Env(this)
        e.digest = true
        e.store.data = TopicPoolData(topics = listOf(
            ObservedTopic("k1", TopicKind.Interest, "hiking", 1L, start).on("com.high" to listOf(20_000L, 19_999L)),
            ObservedTopic("k2", TopicKind.Shopping, "running shoes", 1L, start).on("com.mid" to listOf(20_000L, 19_999L)),
            ObservedTopic("k3", TopicKind.Follow, "Only one day", 1L, start).on("com.high" to listOf(20_000L)),
            ObservedTopic("k4", TopicKind.Interest, "medical checkup", 1L, start, sensitive = true).on("com.high" to listOf(20_000L, 19_999L)),
            ObservedTopic("k5", TopicKind.Service, "Not digested", 1L, start).on("com.low" to listOf(20_000L, 19_999L)),
        ))
        e.contacts.data = ContactPoolData(contacts = listOf(
            ObservedContact("c1", "com.high", "Alex", 1L, start, days = listOf(19_998L, 19_999L, 20_000L), userRelation = ContactRelation.Friend),
            ObservedContact("c2", "com.mid", "Samir", 1L, start, days = listOf(19_998L, 19_999L, 20_000L)),
            ObservedContact("c3", "com.high", "Not yet established", 1L, start, days = listOf(20_000L)),
        ))
        e.digestStore.data = DigestData(days = listOf(
            DayDigest(20_000, start, listOf(DigestLine("High-tier line", apps = listOf("com.high")), DigestLine("Mid-tier line", apps = listOf("com.mid")),
                DigestLine("Both tiers combined", apps = listOf("com.high", "com.mid")))),
            DayDigest(19_999, start, listOf(DigestLine("Yesterday high-tier", apps = listOf("com.high"))), leftOut = 9),
        ))
        e.optOut += "com.low"
        val tier: (String) -> SourceTier = { when (it) { "com.high" -> SourceTier.High; "com.low" -> SourceTier.Low; else -> SourceTier.Mid } }

        // Most conservative level: nothing is brought
        assertEquals(null, e.runner.observed(LearnLevel.Conservative, tier))

        // Balanced: only sources at 'high'; topics need enough days; sensitive ones are not brought while the switch is off
        val balanced = e.runner.observed(LearnLevel.Balanced, tier)!!
        for (yes in listOf("High-tier line", "Yesterday high-tier", "hiking", "Alex (friend, set by the user)")) assertTrue(yes, yes in balanced)
        // Yesterday's one had 9 lines that did not fit: the title says so; today's has no omissions, so it does not say
        assertTrue("Yesterday (9 notes did not fit when this was written, so it is not everything):" in balanced)
        assertFalse("Today so far (" in balanced && "did not fit" in balanced.substringBefore("Yesterday"))
        for (no in listOf("Mid-tier line", "Both tiers combined", "running shoes", "Only one day", "medical checkup", "Not digested", "Samir", "Not yet established")) assertFalse(no, no in balanced)

        // Aggressive: 'medium' is brought too, a topic counts after one day; 'low' (not digested) is still not brought
        val aggressive = e.runner.observed(LearnLevel.Aggressive, tier)!!
        for (yes in listOf("Mid-tier line", "Both tiers combined", "running shoes", "Only one day", "Samir")) assertTrue(yes, yes in aggressive)
        for (no in listOf("medical checkup", "Not digested", "Not yet established")) assertFalse(no, no in aggressive)

        // Sensitive ones are brought only when 'sensitive-category inference' is on
        e.sensitive = true
        assertTrue("medical checkup" in e.runner.observed(LearnLevel.Balanced, tier)!!)

        // With the 'daily message digest' off: digest lines are not brought, topics and contacts still are; with the digest off: nothing is brought
        e.digest = false
        val noDigest = e.runner.observed(LearnLevel.Balanced, tier)!!
        assertFalse("High-tier line" in noDigest)
        assertTrue("hiking" in noDigest)
        e.on = false
        assertEquals(null, e.runner.observed(LearnLevel.Aggressive, tier))
    }

    // 'App access' is unreadable: raw notices, lines and topics are all still there, but nothing new is collected, nothing is sent, nothing is brought into the task; once readable it goes on as before
    @Test fun suspendedKeepsEverythingButCollectsSendsAndCarriesNothing() = runTest {
        val e = Env(this)
        e.digest = true
        e.model.notesReply = { oneNote }
        e.store.data = TopicPoolData(topics = listOf(
            ObservedTopic("k1", TopicKind.Interest, "hiking", 1L, start).on("com.high" to listOf(20_000L, 19_999L)),
        ))
        e.digestStore.data = DigestData(days = listOf(
            DayDigest(19_999, start, listOf(DigestLine("Yesterday's line", apps = listOf("com.high")))),
        ))
        e.post(pkg = "com.high", count = 20)
        val tier: (String) -> SourceTier = { SourceTier.High }
        val from = start
        val to = start + LearnTuning.DAY_MS
        assertTrue("Yesterday's line" in e.runner.observed(LearnLevel.Aggressive, tier)!!)
        assertEquals(20, e.runner.notices(from, to, LearnLevel.Aggressive, tier)!!.entries.size)
        assertTrue(e.runner.digests(DigestLevel.Day, LearnLevel.Aggressive, tier)!!.digests.isNotEmpty())
        val journal = e.journal.texts
        val notes = e.digestStore.texts
        val calls = e.model.calls.size

        e.suspended = true
        e.runner.poke()
        runCurrent()
        assertEquals(LearnStatus.Suspended, e.runner.state.value.status)
        assertEquals(null, e.runner.observed(LearnLevel.Aggressive, tier))
        assertEquals(null, e.runner.notices(from, to, LearnLevel.Aggressive, tier))
        assertEquals(null, e.runner.digests(DigestLevel.Day, LearnLevel.Aggressive, tier))
        // Notices arriving in the meantime are not collected (raw notices not recorded either), and a manual digest request is not sent
        e.post(pkg = "com.high", count = 20)
        e.runner.digestToday()
        wait(LearnTuning.DAY_MS / 2)
        assertEquals(calls, e.model.calls.size)
        assertEquals(journal, e.journal.texts)
        assertEquals(notes, e.digestStore.texts)
        assertEquals(0, e.journal.wipes)
        assertEquals(0, e.digestStore.wipes)
        assertEquals(0, e.store.wipes)
        assertEquals(1, e.store.data.topics.size)

        e.suspended = false
        e.runner.poke()
        runCurrent()
        // What carries on is only what was already queued (the few items not yet a full batch that are now due for the topic digest);
        // 'Digest today so far' tapped while paused does not count, and is not re-sent once readable
        assertEquals(listOf("learn"), e.model.kinds.drop(calls))
        assertTrue("Yesterday's line" in e.runner.observed(LearnLevel.Aggressive, tier)!!)
        assertEquals(journal.size, e.runner.notices(from - LearnTuning.DAY_MS, to + LearnTuning.DAY_MS, LearnLevel.Aggressive, tier)!!.entries.size)
    }

    // The task reads notices: only raw notices and lines of apps whose tier qualifies; none when the 'daily message digest' is off or at the most conservative level
    @Test fun noticesForTasksFollowTheLevelAndTier() = runTest {
        val e = Env(this)
        e.digest = true
        e.model.notesReply = { oneNote }
        e.post(pkg = "com.high", count = 20)
        e.post(pkg = "com.mid", count = 20)
        val tier: (String) -> SourceTier = { if (it == "com.high") SourceTier.High else SourceTier.Mid }
        val from = start
        val to = start + LearnTuning.DAY_MS
        assertEquals(null, e.runner.notices(from, to, LearnLevel.Conservative, tier))
        val balanced = e.runner.notices(from, to, LearnLevel.Balanced, tier)!!
        assertEquals(setOf("com.high"), balanced.entries.map { it.packageName }.toSet())
        assertEquals(20, balanced.entries.size)
        assertEquals(listOf("com.high"), balanced.notes.map { it.packageName })
        // Another app also has notices but its tier does not qualify: give a count, so the reader can say 'another app's were not looked at'
        assertEquals(1, balanced.withheldApps)
        val aggressive = e.runner.notices(from, to, LearnLevel.Aggressive, tier)!!
        assertEquals(40, aggressive.entries.size)
        assertEquals(2, aggressive.notes.size)
        assertEquals(0, aggressive.withheldApps)
        assertFalse(aggressive.notesUnavailable)
        // Outside the time range: not given
        assertTrue(e.runner.notices(to, to + LearnTuning.DAY_MS, LearnLevel.Aggressive, tier)!!.entries.isEmpty())
        // The digest store is unreadable right now (another process): raw notices are still given, lines are empty, and it can say 'unreadable'
        e.digestStore.failLoad = true
        val unreadable = restarted(e).notices(from, to, LearnLevel.Aggressive, tier)!!
        assertEquals(40, unreadable.entries.size)
        assertTrue(unreadable.notes.isEmpty())
        assertTrue(unreadable.notesUnavailable)
        e.digestStore.failLoad = false
        e.digest = false
        assertEquals(null, e.runner.notices(from, to, LearnLevel.Aggressive, tier))
    }

    // ---- Level 3 (week) and level 4 (month) of the daily message digest ----
    // The first day of the test (epoch day 20000) is Friday 2024-10-04: this week runs from 9-30 (19996) to 10-06 and counts toward October; next Monday is 20003; 11-01 is 20028

    private val weekLine = """{"lines":[{"ids":["d1"],"text":"Order shipped on Oct 4"}],"brief":"This week: orders shipped"}"""
    private val monthLine = """{"lines":[{"ids":["d1"],"text":"Early October: your order arrived"}],"brief":"This month: orders arrived"}"""

    /** An environment with a partial digest on Friday and Friday's day digest made on Saturday. */
    private fun TestScope.withADay(): Env = withANote().also { e ->
        e.model.weekReply = { weekLine }
        e.model.monthReply = { monthLine }
        wait(LearnTuning.DAY_MS)
        nudge(e)
        assertEquals("day", e.model.kinds.last())
    }

    // After a week is over (looked at only when something happens) the day digests of that week's days are combined into one: the request contains only the day-digest lines, each saying which day it is from; once done it is not redone
    @Test fun weekDigestIsMadeOnceTheWeekIsOver() = runTest {
        val e = withADay()
        wait(LearnTuning.DAY_MS)
        nudge(e)
        assertFalse("Sunday: this week is not over yet", "week" in e.model.kinds)
        wait(LearnTuning.DAY_MS)
        assertFalse("No timer", "week" in e.model.kinds)
        nudge(e)
        assertEquals("week", e.model.kinds.last())
        val input = e.model.input(e.model.calls.lastIndex)
        assertTrue(input, "Week: 2024-09-30 (Mon) to 2024-10-06 (Sun)" in input)
        assertTrue(input, "[d1] date: 2024-10-04 (Fri), apps: App shop" in input && "Your order has shipped, arriving today" in input)
        assertFalse("No raw notices", "text 1" in input || "title 1" in input)
        assertTrue(e.model.tools.last().isEmpty())
        val w = e.digestStore.data.weeks.single()
        assertEquals(19_996L, w.start)
        assertFalse(w.partial)
        // The one-sentence overview given by the model with it is stored too
        assertEquals("This week: orders shipped", w.brief)
        val line = w.lines.single()
        assertEquals("Order shipped on Oct 4", line.text)
        assertEquals(listOf(20_000L), line.days)
        assertEquals(listOf("com.shop"), line.apps)
        assertEquals(e.digestStore.data.notes.map { it.id }, line.notes)
        assertEquals(listOf(19_996L), e.runner.digestWeeks.value.map { it.start })
        val calls = e.model.calls.size
        nudge(e)
        assertEquals(calls, e.model.calls.size)
        assertTrue(e.digestStore.data.months.isEmpty())
    }

    // After a month is over, the week digests ending in that month are combined into one; the input is only the week-digest lines
    @Test fun monthDigestIsMadeOnceTheMonthIsOver() = runTest {
        val e = withADay()
        wait(2 * LearnTuning.DAY_MS)
        nudge(e)
        assertEquals("week", e.model.kinds.last())
        wait(20 * LearnTuning.DAY_MS)
        nudge(e)
        assertFalse("October is not over yet", "month" in e.model.kinds)
        wait(5 * LearnTuning.DAY_MS)
        nudge(e)
        assertEquals("month", e.model.kinds.last())
        val input = e.model.input(e.model.calls.lastIndex)
        assertTrue(input, "Month: 2024-10" in input)
        assertTrue(input, "[d1] week: 2024-09-30 (Mon) to 2024-10-06 (Sun), apps: App shop" in input && "Order shipped on Oct 4" in input)
        assertFalse("No day-digest lines", "arriving today" in input)
        val m = e.digestStore.data.months.single()
        assertEquals("This month: orders arrived", m.brief)
        assertEquals(19_997L, m.start)
        assertFalse(m.partial)
        assertEquals(listOf(19_996L), m.lines.single().weeks)
        assertEquals(listOf(20_000L), m.lines.single().days)
        assertEquals(listOf(19_997L), e.runner.digestMonths.value.map { it.start })
        val calls = e.model.calls.size
        nudge(e)
        assertEquals(calls, e.model.calls.size)
    }

    // The user taps 'digest this week so far': if today has new lines, today so far is made first, then this week; both are marked 'so far' and each is redone complete after it is over
    @Test fun weekOnDemandDoesTodayFirstAndIsRedoneAfterTheWeek() = runTest {
        val e = withANote()
        e.model.weekReply = { weekLine }
        e.runner.digestWeek()
        runCurrent()
        assertEquals(listOf("day", "week"), e.model.kinds.takeLast(2))
        assertTrue(e.digestStore.data.days.single().partial)
        assertTrue(e.digestStore.data.weeks.single().partial)
        // Tap again: today has no new lines, so only this week is redone
        e.runner.digestWeek()
        runCurrent()
        assertEquals(listOf("day", "week", "week"), e.model.kinds.takeLast(3))
        // Without a tap it does not make them by itself
        val calls = e.model.calls.size
        nudge(e)
        assertEquals(calls, e.model.calls.size)
        wait(3 * LearnTuning.DAY_MS)
        nudge(e)
        assertEquals(listOf("day", "week"), e.model.kinds.takeLast(2))
        assertFalse(e.digestStore.data.days.single().partial)
        assertFalse(e.digestStore.data.weeks.single().partial)
        // Tapping when this week has nothing sends no request
        val empty = Env(this)
        empty.digest = true
        empty.runner.digestWeek()
        empty.runner.digestMonth()
        runCurrent()
        assertTrue(empty.model.calls.isEmpty())
    }

    // The user taps 'digest this month so far': today, this week, this month in turn, all marked 'so far'
    @Test fun monthOnDemandDoesTodayAndTheWeekFirst() = runTest {
        val e = withANote()
        e.model.weekReply = { weekLine }
        e.model.monthReply = { monthLine }
        e.runner.digestMonth()
        runCurrent()
        assertEquals(listOf("day", "week", "month"), e.model.kinds.takeLast(3))
        val m = e.digestStore.data.months.single()
        assertTrue(m.partial)
        assertEquals(19_997L, m.start)
        assertEquals("Early October: your order arrived", m.lines.single().text)
    }

    // The day digests of this week have nothing worth saying: the model is not asked and it is recorded as done right away (otherwise the level above would keep waiting for it); the same for the month
    @Test fun aWeekWithNothingToMergeIsRecordedWithoutAModelCall() = runTest {
        val e = withANote()
        e.model.dayReply = { """{"lines":[]}""" }
        wait(LearnTuning.DAY_MS)
        nudge(e)
        assertTrue(e.digestStore.data.days.single().lines.isEmpty())
        wait(2 * LearnTuning.DAY_MS)
        nudge(e)
        assertFalse("week" in e.model.kinds)
        val w = e.digestStore.data.weeks.single()
        assertTrue(w.lines.isEmpty() && !w.partial)
        wait(25 * LearnTuning.DAY_MS)
        nudge(e)
        assertFalse("month" in e.model.kinds)
        assertTrue(e.digestStore.data.months.single().lines.isEmpty())
    }

    // This week still has notices without a partial digest: do the partial digest first, then that day's day digest, and the week last
    @Test fun weekDigestWaitsForTheWeeksNotesAndDays() = runTest {
        val e = withADay()
        // A few came on Saturday, not yet a full batch
        e.post(pkg = "com.mail", count = 3)
        e.model.dayReply = { """{"lines":[{"ids":["s1"],"text":"Saturday's mail"}]}""" }
        e.model.weekReply = { """{"lines":[{"ids":["d1","d2"],"text":"Two days of events"}]}""" }
        wait(2 * LearnTuning.DAY_MS)
        nudge(e)
        assertEquals(listOf("notes", "day", "week"), e.model.kinds.takeLast(3))
        val input = e.model.input(e.model.calls.lastIndex)
        assertTrue(input, "[d1] date: 2024-10-04 (Fri)" in input && "[d2] date: 2024-10-05 (Sat)" in input)
        assertEquals(listOf(20_000L, 20_001L), e.digestStore.data.weeks.single().lines.single().days)
    }

    // On Monday early the previous week's digest was made, and Sunday night's notices were only caught up afterwards: after Sunday's day digest is made, the previous week is redone once
    @Test fun aWeekIsRedoneOnceWhenOneOfItsDaysIsDoneLater() = runTest {
        val e = withADay()
        wait(2 * LearnTuning.DAY_MS)
        nudge(e)
        assertEquals(1, e.model.kinds.count { it == "week" })
        e.model.dayReply = { """{"lines":[{"ids":["s1"],"text":"Caught up from Sunday night"}]}""" }
        e.model.weekReply = { """{"lines":[{"ids":["d1","d2"],"text":"The redone week"}]}""" }
        wait(60_000)
        // The posting time is Sunday
        repeat(20) { i -> e.runner.capture(NoticeRecord("late$i", "com.mail", e.now() - LearnTuning.DAY_MS + i, "title", "late $i")) }
        runCurrent()
        nudge(e)
        assertEquals(listOf("notes", "day", "week"), e.model.kinds.filter { it != "learn" }.takeLast(3))
        val w = e.digestStore.data.weeks.single()
        assertEquals(listOf("The redone week"), w.lines.map { it.text })
        assertEquals(listOf(20_000L, 20_002L), w.lines.single().days)
        val calls = e.model.calls.size
        nudge(e)
        assertEquals(calls, e.model.calls.size)
    }

    // The reply is always unreadable: at most 3 tries for the same week in one process, and no more after that
    @Test fun unreadableWeekDigestIsTriedAFewTimesOnly() = runTest {
        val e = withADay()
        e.model.weekReply = { "I cannot do that." }
        wait(2 * LearnTuning.DAY_MS)
        repeat(8) {
            nudge(e)
            wait(LearnTuning.FAILURE_HOLD_MS.last())
        }
        assertEquals(LearnTuning.SPAN_TRIES_MAX, e.model.kinds.count { it == "week" })
        assertTrue(e.digestStore.data.weeks.isEmpty())
    }

    // Clearing paths: clearing this app's, turning off the 'daily message digest', and clear all take week and month digests away; a single week or month can be deleted; deleting a partial-digest line removes lines at every level that rest on it
    @Test fun spanDigestsFollowThePurgeAndDeletePaths() = runTest {
        fun TestScope.made(): Env = withANote().also { e ->
            e.model.weekReply = { weekLine }
            e.model.monthReply = { monthLine }
            e.runner.digestMonth()
            runCurrent()
            assertEquals(1, e.digestStore.data.weeks.single().lines.size)
            assertEquals(1, e.digestStore.data.months.single().lines.size)
        }
        made().let { e ->
            e.runner.clearApp("com.shop")
            assertTrue(e.digestStore.data.weeks.single().lines.isEmpty() && e.digestStore.data.months.single().lines.isEmpty())
        }
        // Turn off the 'daily message digest': week and month digests stay
        made().let { e ->
            e.digest = false
            e.runner.poke()
            assertEquals(1, e.digestStore.data.weeks.single().lines.size)
            assertEquals(1, e.digestStore.data.months.single().lines.size)
            assertEquals(1, e.runner.digestWeeks.value.size)
        }
        made().let { e -> e.runner.clearAll(); assertTrue(e.digestStore.data.weeks.isEmpty() && e.digestStore.data.months.isEmpty()) }
        made().let { e ->
            e.runner.deleteNote(e.digestStore.data.notes.single().id)
            assertTrue(e.digestStore.data.days.single().lines.isEmpty())
            assertTrue(e.digestStore.data.weeks.single().lines.isEmpty() && e.digestStore.data.months.single().lines.isEmpty())
        }
        made().let { e ->
            val week = e.digestStore.data.weeks.single().start
            e.runner.deleteSpan(SpanKind.Week, week)
            assertTrue(e.runner.digestWeeks.value.isEmpty())
            assertTrue(e.digestStore.data.weeks.single().let { it.removed && it.lines.isEmpty() })
            assertTrue("Lines in the month digest based on this week are removed too", e.digestStore.data.months.single().lines.isEmpty())
            val month = e.digestStore.data.months.single().start
            e.runner.deleteSpan(SpanKind.Month, month)
            assertTrue(e.runner.digestMonths.value.isEmpty())
            assertEquals(setOf(SpanKind.Week to week, SpanKind.Month to month), e.runner.digestRemoved.value)
        }
    }

    // While the week digest is in flight: clear all, and the result is not written back; one of the apps is no longer digested, and the request is cancelled
    @Test fun purgesCancelASpanRequestInFlight() = runTest {
        val e = withANote()
        e.model.weekReply = { weekLine }
        e.runner.digestToday()
        runCurrent()
        e.model.gate = CompletableDeferred()
        e.runner.digestWeek()
        runCurrent()
        assertEquals("week", e.model.kinds.last())
        assertTrue(e.runner.requestActive)
        e.optOut += "com.shop"
        e.runner.forgetApps(setOf("com.shop"))
        assertFalse(e.runner.requestActive)
        e.model.gate!!.complete(Unit)
        runCurrent()
        assertTrue(e.digestStore.data.weeks.isEmpty())
        val f = withANote()
        f.model.weekReply = { weekLine }
        f.runner.digestToday()
        runCurrent()
        f.model.gate = CompletableDeferred()
        f.runner.digestWeek()
        runCurrent()
        assertTrue(f.runner.requestActive)
        f.runner.clearAll()
        assertFalse(f.runner.requestActive)
        f.model.gate!!.complete(Unit)
        runCurrent()
        assertTrue(f.digestStore.data.weeks.isEmpty() && f.digestStore.data.days.isEmpty())
    }

    // 'This month so far': when today's week only ends next month, this week counts toward next month and is not put into this month - only today so far is made, no week or month
    @Test fun monthOnDemandLeavesOutAWeekThatEndsNextMonth() = runTest {
        val e = Env(this)
        e.digest = true
        e.model.notesReply = { oneNote }
        e.model.dayReply = { oneLine }
        e.model.weekReply = { weekLine }
        e.model.monthReply = { monthLine }
        // 10-30 Wednesday: this week ends on 11-03
        wait(26 * LearnTuning.DAY_MS)
        e.post(pkg = "com.shop", count = 20)
        e.runner.digestMonth()
        runCurrent()
        assertEquals("day", e.model.kinds.last())
        assertFalse("week" in e.model.kinds || "month" in e.model.kinds)
        assertTrue(e.digestStore.data.days.single().partial)
        assertTrue(e.digestStore.data.weeks.isEmpty() && e.digestStore.data.months.isEmpty())
        // A tap that had nothing to do is not kept: it will not later produce one for this month by itself
        nudge(e)
        assertFalse("week" in e.model.kinds || "month" in e.model.kinds)
    }

    // The part brought into the task: the digests of the week and month that just ended (the complete ones) are brought too, again only lines whose basis apps all qualify; a 'so far' one does not count as last week
    @Test fun observedCarriesLastWeekAndLastMonth() = runTest {
        val e = Env(this)
        e.digest = true
        // Today is 20000 (2024-10-04 Friday): last week starts from 19989 (9-23), last month is September (covering 8-26 to 9-29)
        val lastWeek = 19_989L
        val sept = java.time.LocalDate.of(2024, 9, 1).toEpochDay()
        e.digestStore.data = DigestData(
            weeks = listOf(
                SpanDigest(lastWeek, start, listOf(DigestLine("Last week high-tier line", apps = listOf("com.high")), DigestLine("Last week mid-tier line", apps = listOf("com.mid")))),
                SpanDigest(19_996L, start, listOf(DigestLine("This week so far", apps = listOf("com.high"))), partial = true),
            ),
            months = listOf(SpanDigest(sept, start, listOf(DigestLine("September high-tier line", apps = listOf("com.high"))))),
        )
        val tier: (String) -> SourceTier = { if (it == "com.high") SourceTier.High else SourceTier.Mid }
        val balanced = e.runner.observed(LearnLevel.Balanced, tier)!!
        assertTrue(balanced, "Last week (2024-09-23 to 2024-09-29):" in balanced && "Last week high-tier line" in balanced)
        assertTrue(balanced, "Last month (2024-08-26 to 2024-09-29):" in balanced && "September high-tier line" in balanced)
        for (no in listOf("Last week mid-tier line", "This week so far")) assertFalse(no, no in balanced)
        assertTrue("Last week mid-tier line" in e.runner.observed(LearnLevel.Aggressive, tier)!!)
        // The last-week one is still only a 'so far' one (not yet redone after the week ended): not brought
        e.runner.clearAll()
        e.digestStore.data = DigestData(weeks = listOf(SpanDigest(lastWeek, start, listOf(DigestLine("Half-done", apps = listOf("com.high"))), partial = true)))
        val f = Env(this).also { it.digest = true; it.digestStore.data = e.digestStore.data }
        assertEquals(null, f.runner.observed(LearnLevel.Balanced, tier))
    }

    // The task reads stored digests: newest first at every level, only lines whose basis apps all qualify, one that yields no lines is not listed, and lines not given have a count; the conditions are the same as for reading raw notices
    @Test fun digestsForTasksFollowTheLevelAndTier() = runTest {
        val e = Env(this)
        e.digest = true
        val oct = java.time.LocalDate.of(2024, 10, 1).toEpochDay()
        e.digestStore.data = DigestData(
            days = listOf(
                DayDigest(19_999, start, listOf(DigestLine("Yesterday high-tier", apps = listOf("com.high")), DigestLine("Yesterday both tiers", apps = listOf("com.high", "com.mid"))), leftOut = 4),
                DayDigest(20_000, start, listOf(DigestLine("Today mid-tier", apps = listOf("com.mid"))), partial = true),
            ),
            weeks = listOf(SpanDigest(19_989, start, listOf(DigestLine("Last week high-tier", apps = listOf("com.high"))))),
            months = listOf(SpanDigest(oct, start, listOf(DigestLine("October high-tier", apps = listOf("com.high"))), partial = true)),
        )
        val tier: (String) -> SourceTier = { if (it == "com.high") SourceTier.High else SourceTier.Mid }
        assertEquals(null, e.runner.digests(DigestLevel.Day, LearnLevel.Conservative, tier))
        val days = e.runner.digests(DigestLevel.Day, LearnLevel.Balanced, tier)!!
        assertEquals(listOf(19_999L), days.digests.map { it.start })
        assertEquals(listOf("Yesterday high-tier"), days.digests.single().lines.map { it.text })
        // Lines left out when it was made are also given to the reader
        assertEquals(4, days.digests.single().leftOut)
        assertEquals(2, days.withheldLines)
        val all = e.runner.digests(DigestLevel.Day, LearnLevel.Aggressive, tier)!!
        assertEquals(listOf(20_000L, 19_999L), all.digests.map { it.start })
        assertEquals(listOf(true, false), all.digests.map { it.partial })
        assertEquals(0, all.withheldLines)
        val week = e.runner.digests(DigestLevel.Week, LearnLevel.Balanced, tier)!!.digests.single()
        assertEquals(19_989L to 19_995L, week.start to week.end)
        // Month digest: what is given is the days it actually covers (October 2024 covers 9-30 to 10-27)
        val month = e.runner.digests(DigestLevel.Month, LearnLevel.Balanced, tier)!!.digests.single()
        assertEquals(java.time.LocalDate.of(2024, 9, 30).toEpochDay() to java.time.LocalDate.of(2024, 10, 27).toEpochDay(), month.start to month.end)
        assertTrue(month.partial)
        e.digest = false
        assertEquals(null, e.runner.digests(DigestLevel.Week, LearnLevel.Aggressive, tier))
    }

    // ---- Deleted means no more automatic making ----

    // Delete yesterday's day digest: it is not made again - even if that day still has lines, and even if that day's notices are caught up later; on Monday it is not used for the week digest either
    @Test fun aDeletedDayDigestIsNotMadeAgain() = runTest {
        val e = withADay()
        e.runner.deleteDay(20_000)
        assertTrue(e.runner.digestDays.value.isEmpty())
        val days = e.model.kinds.count { it == "day" }
        nudge(e)
        assertEquals(days, e.model.kinds.count { it == "day" })
        // Friday's notices are caught up again (posting time Friday) and written as lines: Friday's day digest is still not made
        repeat(20) { i -> e.runner.capture(NoticeRecord("late$i", "com.mail", start + 20 * 3_600_000L + i, "title", "late $i")) }
        runCurrent()
        nudge(e)
        assertEquals("notes", e.model.kinds.filter { it != "learn" }.last())
        assertEquals(days, e.model.kinds.count { it == "day" })
        wait(2 * LearnTuning.DAY_MS)
        nudge(e)
        assertFalse("week" in e.model.kinds)
        assertTrue(e.runner.digestWeeks.value.isEmpty())
    }

    // Delete last week's week digest: it is not made again - even when Sunday night's notices are later caught up and Sunday's day digest is made, it is not redone with it; the month digest does not take it as input either
    @Test fun aDeletedWeekDigestIsNotMadeAgain() = runTest {
        val e = withADay()
        wait(2 * LearnTuning.DAY_MS)
        nudge(e)
        assertEquals(1, e.model.kinds.count { it == "week" })
        e.runner.deleteSpan(SpanKind.Week, 19_996)
        assertTrue(e.runner.digestWeeks.value.isEmpty())
        assertEquals(setOf(SpanKind.Week to 19_996L), e.runner.digestRemoved.value)
        nudge(e)
        e.model.dayReply = { """{"lines":[{"ids":["s1"],"text":"Caught up from Sunday night"}]}""" }
        wait(60_000)
        repeat(20) { i -> e.runner.capture(NoticeRecord("late$i", "com.mail", e.now() - LearnTuning.DAY_MS + i, "title", "late $i")) }
        runCurrent()
        nudge(e)
        assertEquals("day", e.model.kinds.filter { it != "learn" }.last())
        assertEquals(1, e.model.kinds.count { it == "week" })
        wait(26 * LearnTuning.DAY_MS)
        nudge(e)
        assertFalse("month" in e.model.kinds)
        assertTrue(e.digestStore.data.months.isEmpty())
    }

    // Delete this week's 'so far' one: it does not reappear by itself, and is not made automatically when this week is over; only tapping again makes it again, and afterwards it is completed at the weekend as usual
    @Test fun aDeletedCurrentWeekComesBackOnlyWhenAskedAgain() = runTest {
        val e = withANote()
        e.model.weekReply = { weekLine }
        e.runner.digestWeek()
        runCurrent()
        assertEquals(1, e.model.kinds.count { it == "week" })
        e.runner.deleteSpan(SpanKind.Week, 19_996)
        nudge(e)
        wait(3 * LearnTuning.DAY_MS)
        nudge(e)
        assertEquals(1, e.model.kinds.count { it == "week" })
        assertTrue(e.runner.digestWeeks.value.isEmpty())
        // It is already the next week: the deleted week has no button to tap. Start another environment to look at 'tap again'
        val f = withANote()
        f.model.weekReply = { weekLine }
        val thisWeek = DigestPool.weekOf(f.now() / LearnTuning.DAY_MS)
        f.runner.digestWeek()
        runCurrent()
        f.runner.deleteSpan(SpanKind.Week, thisWeek)
        assertEquals(setOf(SpanKind.Week to thisWeek), f.runner.digestRemoved.value)
        f.runner.digestWeek()
        runCurrent()
        assertEquals(2, f.model.kinds.count { it == "week" })
        assertTrue(f.runner.digestRemoved.value.isEmpty())
        assertTrue(f.runner.digestWeeks.value.single().partial)
    }

    // Tapped 'digest this week so far' and deleted before it was sent: that tap is void and will not appear later
    @Test fun deletingClearsAQueuedTap() = runTest {
        val e = withANote()
        e.model.weekReply = { weekLine }
        e.model.monthReply = { monthLine }
        e.runner.digestToday()
        runCurrent()
        e.busy.value = true
        runCurrent()
        e.runner.digestMonth()
        runCurrent()
        assertFalse("week" in e.model.kinds || "month" in e.model.kinds)
        e.runner.deleteSpan(SpanKind.Week, 19_996)
        e.runner.deleteSpan(SpanKind.Month, 19_997)
        e.busy.value = false
        runCurrent()
        assertFalse("week" in e.model.kinds || "month" in e.model.kinds)
    }

    // A topic deleted by the user alone: if the model later proposes one with the same name it is not accepted, the page shows a count, and the discard reason is recorded; after allowing it again it can be learned again. Clear all does not count
    @Test fun aDeletedTopicIsNotLearnedAgain() = runTest {
        val e = Env(this)
        e.model.reply = { newTopic("n1", "n2") }
        e.post(count = LearnTuning.DUE_COUNT)
        e.runner.deleteTopic(e.store.data.topics.single().id)
        assertEquals(1, e.runner.topicsBlocked.value)
        assertEquals(1, e.store.data.blocked.size)
        e.post(count = LearnTuning.DUE_COUNT)
        assertEquals(2, e.model.calls.size)
        assertTrue(e.store.data.topics.isEmpty())
        assertEquals(1, e.runner.state.value.feed.getValue("com.shop").dropped[LearnDrop.Blocked])
        e.runner.allowDeletedTopics()
        assertEquals(0, e.runner.topicsBlocked.value)
        assertTrue(e.store.data.blocked.isEmpty())
        e.post(count = LearnTuning.DUE_COUNT)
        assertEquals(listOf("Hiking"), e.store.data.topics.map { it.label })
        // Clear all is a fresh start: not recorded
        e.runner.clearAll()
        assertEquals(0, e.runner.topicsBlocked.value)
        e.post(count = LearnTuning.DUE_COUNT)
        assertEquals(listOf("Hiking"), e.store.data.topics.map { it.label })
    }

    // After this week's digest was deleted, tap 'digest this month so far': this week's is not made again as a side effect; this month has no other week to use, so nothing is made
    @Test fun monthOnDemandDoesNotBringBackADeletedWeek() = runTest {
        val e = withANote()
        e.model.weekReply = { weekLine }
        e.model.monthReply = { monthLine }
        e.runner.digestWeek()
        runCurrent()
        assertEquals(1, e.model.kinds.count { it == "week" })
        e.runner.deleteSpan(SpanKind.Week, 19_996)
        e.runner.digestMonth()
        runCurrent()
        assertEquals(1, e.model.kinds.count { it == "week" })
        assertFalse("month" in e.model.kinds)
        assertEquals(setOf(SpanKind.Week to 19_996L), e.runner.digestRemoved.value)
        assertTrue(e.runner.digestWeeks.value.isEmpty() && e.runner.digestMonths.value.isEmpty())
        // After today's day digest was deleted, tap 'digest this week so far': likewise today's is not made again
        val f = withANote()
        f.model.weekReply = { weekLine }
        f.runner.digestToday()
        runCurrent()
        val today = f.now() / LearnTuning.DAY_MS
        f.runner.deleteDay(today)
        val days = f.model.kinds.count { it == "day" }
        f.runner.digestWeek()
        runCurrent()
        assertEquals(days, f.model.kinds.count { it == "day" })
        assertFalse("week" in f.model.kinds)
        assertTrue(f.runner.digestDays.value.isEmpty())
    }

    // ---- While the switch is off: what was digested is kept, and clearing, deleting and expiry still work ----

    /** An environment with one line, day, week and month digest each. */
    private fun TestScope.withEveryLevel(): Env = withANote().also { e ->
        e.model.weekReply = { weekLine }
        e.model.monthReply = { monthLine }
        e.runner.digestMonth()
        runCurrent()
        assertEquals(1, e.digestStore.data.months.single().lines.size)
    }

    // Turn off the main switch (the consent goes with it): requests are cancelled, raw notices and what was not processed are cleared; lines and digests at every level stay, and no request is sent any more
    @Test fun turningTheFeatureOffKeepsWhatWasDistilled() = runTest {
        val e = withEveryLevel()
        e.post(pkg = "com.shop", count = 3)
        assertTrue(e.journal.data!!.entries.isNotEmpty())
        e.on = false
        e.consent = null
        e.runner.clear()
        assertEquals(null, e.journal.data)
        assertEquals(1, e.digestStore.data.notes.size)
        assertEquals(1, e.digestStore.data.days.single().lines.size)
        assertEquals(1, e.digestStore.data.weeks.single().lines.size)
        assertEquals(1, e.digestStore.data.months.single().lines.size)
        assertEquals(0, e.digestStore.wipes)
        val calls = e.model.calls.size
        e.runner.digestToday(); e.runner.digestWeek(); e.runner.digestMonth()
        e.post(pkg = "com.shop", count = 20)
        nudge(e)
        assertEquals(calls, e.model.calls.size)
        // While off, nothing is brought into the task and the tools cannot read it either
        val high: (String) -> SourceTier = { SourceTier.High }
        assertEquals(null, e.runner.observed(LearnLevel.Aggressive, high))
        assertEquals(null, e.runner.digests(DigestLevel.Day, LearnLevel.Aggressive, high))
    }

    // While off (main switch off, or 'daily message digest' off): clearing an app, setting it to no longer digest, deleting a single one, clear all all still remove lines at every level
    @Test fun purgesAndDeletesWorkWhileSwitchedOff() = runTest {
        for (off in listOf<(Env) -> Unit>({ it.on = false; it.consent = null; it.runner.clear() }, { it.digest = false; it.runner.poke() })) {
            withEveryLevel().let { e ->
                off(e)
                e.runner.clearApp("com.shop")
                assertTrue(e.digestStore.data.notes.isEmpty())
                assertTrue(e.digestStore.data.days.single().lines.isEmpty())
                assertTrue(e.digestStore.data.weeks.single().lines.isEmpty() && e.digestStore.data.months.single().lines.isEmpty())
            }
            withEveryLevel().let { e ->
                off(e)
                e.optOut += "com.shop"
                e.runner.forgetApps(setOf("com.shop"))
                assertTrue(e.digestStore.data.notes.isEmpty())
                assertTrue(e.digestStore.data.weeks.single().lines.isEmpty() && e.digestStore.data.months.single().lines.isEmpty())
            }
            withEveryLevel().let { e ->
                off(e)
                e.runner.deleteNote(e.digestStore.data.notes.single().id)
                assertTrue(e.digestStore.data.days.single().lines.isEmpty())
                assertTrue(e.digestStore.data.weeks.single().lines.isEmpty() && e.digestStore.data.months.single().lines.isEmpty())
            }
            withEveryLevel().let { e ->
                off(e)
                e.runner.deleteSpan(SpanKind.Week, e.digestStore.data.weeks.single().start)
                assertTrue(e.runner.digestWeeks.value.isEmpty())
                assertTrue(e.digestStore.data.months.single().lines.isEmpty())
            }
            withEveryLevel().let { e ->
                off(e)
                e.runner.clearAll()
                assertTrue(e.digestStore.data.notes.isEmpty() && e.digestStore.data.days.isEmpty() && e.digestStore.data.weeks.isEmpty() && e.digestStore.data.months.isEmpty())
            }
        }
    }

    // While off the retention period still counts: when the page opens, expired lines and digests are deleted anyway
    @Test fun expiryStillRunsWhileSwitchedOff() = runTest {
        val e = withEveryLevel()
        e.digest = false
        e.runner.poke()
        wait((LearnTuning.NOTES_KEEP_DAYS + 2) * LearnTuning.DAY_MS)
        e.runner.open()
        assertTrue(e.digestStore.data.notes.isEmpty())
        assertEquals(1, e.digestStore.data.days.size)
        wait(LearnTuning.DAYS_KEEP * LearnTuning.DAY_MS)
        e.runner.open()
        assertTrue(e.digestStore.data.days.isEmpty())
        assertEquals(1, e.digestStore.data.weeks.size)
    }

    // Main switch on, but the user has not consented to sending notices to the model (opened when no model was configured): the digest collects nothing and raw notices are not written to disk;
    // collection starts only after consent. If consent was given and only the model changed so it awaits reconfirmation: still collected, not sent
    @Test fun nothingIsGatheredForLearningBeforeConsent() = runTest {
        val e = Env(this)
        e.digest = true
        e.consent = null
        e.post(pkg = "com.shop", count = 20)
        assertEquals(0, e.runner.state.value.pending)
        assertEquals(null, e.journal.data)
        assertTrue(e.model.calls.isEmpty())
        e.consent = TriageConsent.of(target)
        e.runner.poke()
        e.model.notesReply = { oneNote }
        e.post(pkg = "com.shop", count = 20)
        assertEquals(listOf("learn", "notes"), e.model.kinds)
        // The model changed: the consent record is still there but does not match the current model. Not sent, but collection carries on
        val f = Env(this)
        f.digest = true
        f.effective = TriageTarget("other", "Other", "m2")
        f.post(pkg = "com.shop", count = 20)
        assertTrue(f.model.calls.isEmpty())
        assertEquals(20, f.runner.state.value.pending)
        assertEquals(LearnStatus.NeedsConsent, f.runner.state.value.status)
    }

    // ---- Clearing must be thorough, and an unreadable store must not cause wrongful deletion ----

    // When the list of which apps to read is unreadable, every app is 'not qualified': nothing more is collected or sent, but stored raw notices and digests at every level are not deleted at all.
    // If the user then ticks only one app back, what other apps piled up stays - only those named (unticked, set to low, disabled) are deleted
    @Test fun onlyNamedAppsAreForgotten() = runTest {
        val e = withEveryLevel()
        e.post(pkg = "com.shop", count = 3)
        lockAndUnlock(e)
        val journal = e.journal.data!!.entries.size
        // The list is unreadable: com.shop suddenly 'does not qualify'
        e.optOut += "com.shop"
        e.runner.poke()
        assertEquals(1, e.digestStore.data.notes.size)
        assertEquals(1, e.digestStore.data.days.single().lines.size)
        assertEquals(1, e.digestStore.data.weeks.single().lines.size)
        assertEquals(1, e.digestStore.data.months.single().lines.size)
        assertEquals(journal, e.journal.data!!.entries.size)
        val calls = e.model.calls.size
        e.post(pkg = "com.shop", count = 20)
        assertEquals(calls, e.model.calls.size)
        // The user ticked another app back (the list is readable from now on and does not contain com.shop): com.shop's digests are still there
        e.runner.forgetApps(emptySet())
        e.runner.poke()
        assertEquals(1, e.digestStore.data.months.single().lines.size)
        // Only those named are deleted
        e.runner.forgetApps(setOf("com.shop"))
        assertTrue(e.digestStore.data.notes.isEmpty())
        assertTrue(e.digestStore.data.days.single().lines.isEmpty())
        assertTrue(e.digestStore.data.weeks.single().lines.isEmpty() && e.digestStore.data.months.single().lines.isEmpty())
        assertTrue(e.journal.data!!.entries.isEmpty())
        // Naming when the digest store is unreadable: record it and redo it once readable
        val f = Env(this)
        f.digestStore.data = DigestData(days = listOf(DayDigest(19_990, start, listOf(DigestLine("Shopping line", apps = listOf("com.shop"))))))
        f.digestStore.failLoad = true
        f.runner.forgetApps(setOf("com.shop"))
        assertEquals(setOf("com.shop"), f.purges.digestPurges)
        f.digestStore.failLoad = false
        f.runner.open()
        assertTrue(f.digestStore.data.days.single().lines.isEmpty())
        assertTrue(f.purges.digestPurges.isEmpty())
    }

    // 'Clear everything from an app': the batch it is sending is cancelled and the reply does not add the topics back; its items in the buffer not yet sent are removed too and will not be sent to the model later
    @Test fun clearingAnAppStopsItsBatchAndDropsItsPendingEvents() = runTest {
        val e = Env(this)
        e.model.reply = { newTopic("n1", "n2") }
        e.model.gate = CompletableDeferred()
        e.post(pkg = "com.shop", count = LearnTuning.DUE_COUNT + 5)
        e.post(pkg = "com.other", count = 2)
        assertTrue(e.runner.requestActive)
        assertEquals(listOf("com.shop"), e.model.packages())
        e.runner.clearApp("com.shop")
        assertFalse(e.runner.requestActive)
        e.model.gate!!.complete(Unit)
        runCurrent()
        assertTrue(e.store.data.topics.isEmpty())
        // Only the two items of the other app are left
        assertEquals(2, e.runner.state.value.pending)
        e.model.gate = null
        wait(LearnTuning.DUE_AGE_MS + 1)
        e.post(pkg = "com.other")
        assertEquals(listOf("com.shop", "com.other"), e.model.packages())
        assertFalse(e.model.input(1).contains("com.shop"))
    }

    // 'Clear all': the batch being sent is cancelled, the result is not written back, and the buffer is emptied
    @Test fun clearingEverythingStopsTheBatchAndEmptiesTheBuffer() = runTest {
        val e = Env(this)
        e.model.reply = { newTopic("n1", "n2") }
        e.model.gate = CompletableDeferred()
        e.post(pkg = "com.shop", count = LearnTuning.DUE_COUNT + 5)
        assertTrue(e.runner.requestActive)
        e.runner.clearAll()
        assertFalse(e.runner.requestActive)
        e.model.gate!!.complete(Unit)
        runCurrent()
        assertTrue(e.store.data.topics.isEmpty())
        assertEquals(0, e.runner.state.value.pending)
        e.model.gate = null
        wait(LearnTuning.DUE_AGE_MS + 1)
        nudge(e)
        assertEquals(1, e.model.calls.size)
    }

    // When 'clear everything from an app' finds the digest store unreadable (keystore briefly unavailable): do not delete the whole file (it holds month digests kept for two years), record it;
    // redo it once readable, and once done and saved it is no longer remembered - things collected afterwards are unaffected
    @Test fun clearingAnAppWhileDigestsAreUnreadableIsDoneLaterNotByWipingEverything() = runTest {
        val e = Env(this)
        e.digest = true
        e.digestStore.data = DigestData(
            days = listOf(DayDigest(19_990, start, listOf(DigestLine("Shopping line", apps = listOf("com.shop")), DigestLine("Chat line", apps = listOf("com.chat"))))),
            months = listOf(SpanDigest(19_967, start, listOf(DigestLine("The two combined", apps = listOf("com.shop", "com.chat")), DigestLine("Chat only", apps = listOf("com.chat"))))),
        )
        e.digestStore.failLoad = true
        e.runner.clearApp("com.shop")
        assertEquals(0, e.digestStore.wipes)
        assertEquals(setOf("com.shop"), e.purges.digestPurges)
        assertEquals(2, e.digestStore.data.days.single().lines.size)
        e.digestStore.failLoad = false
        e.runner.open()
        assertEquals(listOf("Chat line"), e.digestStore.data.days.single().lines.map { it.text })
        assertEquals(listOf("Chat only"), e.digestStore.data.months.single().lines.map { it.text })
        assertTrue(e.purges.digestPurges.isEmpty())
        // On clear all, the remembered ones are cleared too
        val f = Env(this)
        f.digestStore.failLoad = true
        f.runner.clearApp("com.shop")
        assertEquals(setOf("com.shop"), f.purges.digestPurges)
        f.runner.clearAll()
        assertTrue(f.purges.digestPurges.isEmpty())
    }

    // ---- Deleted but not saved: remember it, redo it on the next read, and stop remembering only once saved ----

    /** The same store, the same remembered deletions, another process. */
    private fun restarted(e: Env) = LearnRunner(
        TriageHooks(target = { target }, model = { null }, tokensToday = { 0 }, callsToday = { 0 },
            usageVersion = { MutableStateFlow(0L) }, busy = e.busy),
        on = { true }, consent = { TriageConsent.of(target) }, budgetLimit = { ProactiveBudget.DEFAULT_DAILY_LIMIT },
        language = { "English" }, eligible = { true }, sensitive = { false }, store = e.store,
        contactStore = e.contacts, purges = e.purges, digest = { true }, journalStore = e.journal,
        digestStore = e.digestStore, clock = { e.now() }, zone = { ZoneOffset.UTC },
    )

    private fun seedDigests(e: Env) {
        val at = e.now()
        e.digestStore.data = DigestData(
            notes = listOf(
                DigestNote("d1", "com.shop", 20_000L, at, at, 1, text = "Shop line", madeAtMs = at),
                DigestNote("d2", "com.mail", 20_000L, at, at, 1, text = "Mail line", madeAtMs = at),
            ),
            days = listOf(
                DayDigest(20_000, at, listOf(DigestLine("Today's shop", notes = listOf("d1"), apps = listOf("com.shop")), DigestLine("Today's mail", notes = listOf("d2"), apps = listOf("com.mail")))),
                DayDigest(19_999, at, listOf(DigestLine("Yesterday's mail", apps = listOf("com.mail")))),
            ),
            weeks = listOf(SpanDigest(19_992, at, listOf(DigestLine("Last week's mail", apps = listOf("com.mail"))))),
            months = listOf(SpanDigest(19_967, at, listOf(DigestLine("Last month's mail", apps = listOf("com.mail"))))),
        )
        e.runner.open()
    }

    // Clearing an app's, setting it to not read or low: the digest is readable but the deletion was not saved, and that must be remembered too (not only when unreadable)
    @Test fun purgingAnAppIsRememberedWhenTheDigestCannotBeSaved() = runTest {
        for (viaTier in listOf(false, true)) {
            val e = Env(this)
            seedDigests(e)
            e.digestStore.failSave = true
            if (viaTier) e.runner.forgetApps(setOf("com.shop")) else e.runner.clearApp("com.shop")
            assertTrue("$viaTier", "com.shop" in e.purges.digestPurges)
            // It can no longer be seen in this run; the file still has the old content
            assertEquals(listOf("Mail line"), e.runner.digestNotes.value.map { it.text })
            assertEquals(2, e.digestStore.data.notes.size)
            // Another process: redone on read, and no longer remembered once saved
            e.digestStore.failSave = false
            val again = restarted(e)
            again.open()
            assertEquals(listOf("Mail line"), again.digestNotes.value.map { it.text })
            assertEquals(listOf("Mail line"), e.digestStore.data.notes.map { it.text })
            assertTrue(e.digestStore.data.days.none { d -> d.lines.any { "com.shop" in it.apps } })
            assertFalse("com.shop" in e.purges.digestPurges)
        }
    }

    // Deleting a single line, day, week or month digest: not saved and the process died again, so it must not come back on the next start
    @Test fun singleDigestDeletesSurviveAFailedSaveAndARestart() = runTest {
        val e = Env(this)
        seedDigests(e)
        e.digestStore.failSave = true
        e.runner.deleteNote("d1")
        e.runner.deleteDay(19_999)
        e.runner.deleteSpan(SpanKind.Week, 19_992)
        e.runner.deleteSpan(SpanKind.Month, 19_967)
        assertEquals(setOf(":note:d1", ":day:19999", ":week:19992", ":month:19967"), e.purges.digestPurges)
        assertEquals(listOf("d2"), e.runner.digestNotes.value.map { it.id })
        // Nothing is missing from the file
        assertEquals(2, e.digestStore.data.notes.size)
        assertEquals(1, e.digestStore.data.weeks.single().lines.size)

        e.digestStore.failSave = false
        val again = restarted(e)
        again.open()
        assertEquals(listOf("d2"), again.digestNotes.value.map { it.id })
        assertEquals(listOf(20_000L), again.digestDays.value.map { it.day })
        // The day-digest lines that rested on that line are removed too (same as deleting on the spot)
        assertEquals(listOf("Today's mail"), again.digestDays.value.single().lines.map { it.text })
        assertTrue(again.digestWeeks.value.isEmpty())
        assertTrue(again.digestMonths.value.isEmpty())
        // The deleted day, week and month keep a 'deleted' marker: they are not automatically made again
        assertTrue(e.digestStore.data.days.single { it.day == 19_999L }.removed)
        assertTrue(e.digestStore.data.weeks.single().removed)
        assertTrue(e.digestStore.data.months.single().removed)
        assertEquals(emptySet<String>(), e.purges.digestPurges)
    }

    // After not being saved, saved the next time in this process: no longer remembered - so it will not later delete what was collected after that
    @Test fun aLaterSuccessfulSaveSettlesTheRememberedDeletes() = runTest {
        val e = Env(this)
        seedDigests(e)
        e.digestStore.failSave = true
        e.runner.clearApp("com.shop")
        e.runner.deleteNote("d2")
        assertEquals(setOf("com.shop", ":note:d2"), e.purges.digestPurges)
        // The same deletion tapped again (nothing left to delete): it just saves once more
        e.digestStore.failSave = false
        e.runner.deleteNote("d2")
        assertEquals(emptySet<String>(), e.purges.digestPurges)
        assertTrue(e.digestStore.data.notes.isEmpty())
        // This app then collects new ones: another process will not delete them
        e.digestStore.data = e.digestStore.data.copy(notes = listOf(DigestNote("d9", "com.shop", 20_000L, e.now(), e.now(), 1, text = "New line", madeAtMs = e.now())))
        val again = restarted(e)
        again.open()
        assertEquals(listOf("d9"), again.digestNotes.value.map { it.id })
    }

    // Nothing to delete means no recording and no saving: at start, apps disabled in 'App access' are cleared whole once more, and that must not write preferences and files every time
    @Test fun forgettingAppsWithNothingStoredWritesNothing() = runTest {
        val e = Env(this)
        seedDigests(e)
        val writes = e.purges.writes
        val attempts = e.digestStore.saveAttempts
        e.runner.forgetApps(setOf("com.blocked", "com.other"))
        assertEquals(writes, e.purges.writes)
        assertEquals(attempts, e.digestStore.saveAttempts)
    }

    // Deleting a single topic or contact: not saved and the process died again, so it must not come back on the next start; the topic's name is still recorded in 'do not learn again'
    @Test fun singleTopicAndContactDeletesSurviveAFailedSaveAndARestart() = runTest {
        val e = Env(this)
        e.store.data = seededTopics()
        e.contacts.data = seededContacts()
        e.runner.open()
        val topic = e.runner.topics.value.first()
        val contact = e.runner.contactsView.value.contacts.first()
        e.store.failSave = true
        e.contacts.failSave = true
        e.runner.deleteTopic(topic.id)
        e.runner.deleteContact(contact.id)
        assertEquals(setOf(":topic:${topic.id}"), e.purges.topicPurges)
        assertEquals(setOf(":contact:${contact.id}"), e.purges.contactPurges)
        assertTrue(e.store.data.topics.any { it.id == topic.id })
        assertTrue(e.contacts.data.contacts.any { it.id == contact.id })

        e.store.failSave = false
        e.contacts.failSave = false
        val again = restarted(e)
        again.open()
        assertTrue(again.topics.value.none { it.id == topic.id })
        assertTrue(again.contactsView.value.contacts.none { it.id == contact.id })
        assertTrue(e.store.data.topics.none { it.id == topic.id })
        assertTrue(e.contacts.data.contacts.none { it.id == contact.id })
        assertEquals(1, e.store.data.blocked.size)
        assertEquals(1, e.contacts.data.blocked.size)
        assertEquals(emptySet<String>(), e.purges.topicPurges)
        assertEquals(emptySet<String>(), e.purges.contactPurges)
        // Other topics and contacts are all still there
        assertEquals(seededTopics().topics.size - 1, e.store.data.topics.size)
    }

    // ---- Partial-digest lines not saved: raw notices must not be marked 'done' first ----

    // When the lines are not saved, the raw notices still stay queued (if they were marked 'done' and saved: after a restart there would be no lines and the raw notices would not be digested again, so this batch would be lost);
    // the lines in memory are rolled back; if saving keeps failing no more requests are sent; once saving works it is digested again, and this time it sticks
    @Test fun notesAreNotMarkedDoneUntilTheyAreSaved() = runTest {
        val e = Env(this)
        e.digest = true
        // Saving starts to fail at the moment the request comes back
        e.model.notesReply = { e.digestStore.failSave = true; oneNote }
        fun notesCalls() = e.model.kinds.count { it == "notes" }

        e.post(count = LearnTuning.NOTES_DUE_COUNT)
        assertEquals(1, notesCalls())
        // The file has no lines; no raw notice is marked done; and memory keeps no lines of this batch either
        assertTrue(e.digestStore.data.notes.isEmpty())
        assertEquals(0, e.journal.data!!.entries.count { it.noted })
        assertTrue(e.runner.digestNotes.value.isEmpty())
        assertEquals(LearnTuning.NOTES_DUE_COUNT, e.runner.state.value.journal)

        // Saving keeps failing: even after the pause ends nothing is sent (save first, and if it cannot be saved, do not send)
        wait(LearnTuning.FAILURE_HOLD_MS.last() + 1)
        e.runner.poke()
        runCurrent()
        wait(LearnTuning.NOTES_DUE_AGE_MS)
        e.runner.poke()
        runCurrent()
        assertEquals(1, notesCalls())
        assertEquals(LearnStatus.StoreUnavailable, e.runner.state.value.status)
        assertEquals(0, e.journal.data!!.entries.count { it.noted })

        // Saving works: this batch is digested once, and this time both the lines and 'done' are written to disk
        e.model.notesReply = { oneNote }
        e.digestStore.failSave = false
        e.runner.poke()
        runCurrent()
        assertEquals(2, notesCalls())
        assertEquals(listOf("Your order has shipped"), e.digestStore.data.notes.map { it.text })
        assertEquals(LearnTuning.NOTES_DUE_COUNT, e.journal.data!!.entries.count { it.noted })
        // Another process: the lines are there, and this batch of raw notices is no longer queued
        val again = restarted(e)
        again.open()
        assertEquals(1, again.digestNotes.value.size)
    }

    // While the digest store has a deletion that was not saved, no partial-digest request is sent (the result could not be kept); once saving works, the deletion is written first, then the request is sent
    @Test fun noNotesRequestWhileADeleteIsStillUnsaved() = runTest {
        val e = Env(this)
        e.digest = true
        e.model.notesReply = { oneNote }
        val at = e.now()
        e.digestStore.data = DigestData(notes = listOf(DigestNote("old", "com.gone", 20_000L, at, at, 1, text = "Line from the app to clear", madeAtMs = at)))
        e.runner.open()
        e.digestStore.failSave = true
        e.runner.clearApp("com.gone")
        assertEquals(setOf("com.gone"), e.purges.digestPurges)
        e.post(count = LearnTuning.NOTES_DUE_COUNT)
        assertEquals(0, e.model.kinds.count { it == "notes" })
        assertEquals(LearnStatus.StoreUnavailable, e.runner.state.value.status)
        assertEquals(setOf("com.gone"), e.purges.digestPurges)
        e.digestStore.failSave = false
        e.runner.poke()
        runCurrent()
        assertEquals(1, e.model.kinds.count { it == "notes" })
        assertEquals(emptySet<String>(), e.purges.digestPurges)
        assertEquals(listOf("com.shop"), e.digestStore.data.notes.map { it.packageName })
    }

    // The day digest result was not saved: do not resend the request, and save it first the next time something happens
    @Test fun aDayDigestThatCouldNotBeSavedIsWrittenLaterWithoutAskingAgain() = runTest {
        val e = Env(this)
        e.digest = true
        e.model.notesReply = { oneNote }
        e.model.dayReply = { """{"lines":[{"ids":["s1"],"text":"Today's line"}]}""" }
        e.post(count = LearnTuning.NOTES_DUE_COUNT)
        assertEquals(1, e.digestStore.data.notes.size)
        e.digestStore.failSave = true
        e.runner.digestToday()
        runCurrent()
        assertEquals(1, e.model.kinds.count { it == "day" })
        assertTrue(e.digestStore.data.days.isEmpty())
        assertEquals(1, e.runner.digestDays.value.size)
        // Saving works: the next time something happens (even if no digest is to be made) it is saved, without asking the model again
        e.digestStore.failSave = false
        e.runner.poke()
        runCurrent()
        assertEquals(listOf("Today's line"), e.digestStore.data.days.single().lines.map { it.text })
        assertEquals(1, e.model.kinds.count { it == "day" })
    }

    // While a partial-digest request is in flight, the user cleared another app's, and it happened not to be saved; then the lines were not saved either and must be rolled back:
    // what is rolled back is the state 'after the clearing', and that clearing is still remembered and still counts
    @Test fun backingOutNotesKeepsADeleteMadeWhileTheRequestWasInFlight() = runTest {
        val e = Env(this)
        e.digest = true
        e.model.notesReply = { oneNote }
        val at = e.now()
        e.digestStore.data = DigestData(notes = listOf(DigestNote("old", "com.gone", 20_000L, at, at, 1, text = "Line from the app to clear", madeAtMs = at)))
        e.runner.open()
        e.model.gate = CompletableDeferred()
        e.post(count = LearnTuning.NOTES_DUE_COUNT)
        // The topic-digest batch is sent first; let it through and leave the partial-digest request in flight
        while (e.model.kinds.lastOrNull() != "notes") {
            e.model.gate!!.complete(Unit)
            e.model.gate = CompletableDeferred()
            runCurrent()
        }
        assertTrue(e.runner.requestActive)
        e.digestStore.failSave = true
        e.runner.clearApp("com.gone")
        assertTrue(e.runner.requestActive)
        assertEquals(setOf("com.gone"), e.purges.digestPurges)
        e.model.gate!!.complete(Unit)
        e.model.gate = null
        runCurrent()
        // The lines did not stay, what was cleared did not come back, and that clearing is still remembered
        assertTrue(e.runner.digestNotes.value.isEmpty())
        assertEquals(setOf("com.gone"), e.purges.digestPurges)
        assertEquals(0, e.journal.data!!.entries.count { it.noted })
        assertEquals(listOf("old"), e.digestStore.data.notes.map { it.id })
        // Saving works: the clearing is written to disk, then this batch is digested again
        e.digestStore.failSave = false
        wait(LearnTuning.FAILURE_HOLD_MS.last() + 1)
        e.runner.poke()
        runCurrent()
        assertEquals(emptySet<String>(), e.purges.digestPurges)
        assertEquals(listOf("com.shop"), e.digestStore.data.notes.map { it.packageName })
    }

    // ---- Retention: expired ones are removed from the file on schedule, and readers cannot get them either ----

    // Raw notices: some were already expired when read and were removed in memory on the spot - they must be removed from the file too (waiting for another change to save them may never happen)
    @Test fun expiredRawTextIsRemovedFromTheFileAsSoonAsItIsLoaded() = runTest {
        val e = Env(this)
        e.digest = true
        val old = e.now() - NoticeJournal.KEEP_MS - 1
        e.journal.data = NoticeJournalData(sinceMs = old, entries = listOf(
            NoticeEntry("com.shop", old, "Title", text = "Expired raw text"),
            NoticeEntry("com.shop", e.now() - 1_000, "Title", text = "Still fresh raw text"),
        ))
        val saves = e.journal.saves
        e.runner.poke()
        runCurrent()
        assertEquals(listOf("Still fresh raw text"), e.journal.texts)
        assertEquals(saves + 1, e.journal.saves)
        // With nothing expired there is no extra save for this (another process, have it read the raw notices in)
        val again = restarted(e)
        val view = again.notices(e.now() - LearnTuning.DAY_MS, e.now() + 1, LearnLevel.Aggressive) { SourceTier.High }!!
        assertEquals(listOf("Still fresh raw text"), view.entries.map { it.text })
        assertEquals(saves + 1, e.journal.saves)
    }

    // Digests at every level: when the task reads, those past the retention period are not given and are removed from the file too - no need to wait for the user to open the page
    @Test fun expiredDigestsAreNeitherGivenToTasksNorKept() = runTest {
        val today = 20_000L
        fun line(text: String) = listOf(DigestLine(text, apps = listOf("com.shop")))
        val at = start
        val data = DigestData(
            notes = listOf(
                DigestNote("gone", "com.shop", today - LearnTuning.NOTES_KEEP_DAYS - 1, at - 9 * LearnTuning.DAY_MS, at - 9 * LearnTuning.DAY_MS, 1, text = "Expired line", madeAtMs = at),
                DigestNote("kept", "com.shop", today, at, at, 1, text = "Today's line", madeAtMs = at),
            ),
            days = listOf(DayDigest(today - LearnTuning.DAYS_KEEP - 1, 1, line("Expired day")), DayDigest(today - 1, 1, line("Yesterday line"))),
            weeks = listOf(
                SpanDigest(today - LearnTuning.WEEKS_KEEP_DAYS - 7, 1, line("Expired week")),
                SpanDigest(DigestPool.weekOf(today) - 7, 1, line("Last week line")),
            ),
            months = listOf(
                SpanDigest(today - LearnTuning.MONTHS_KEEP_DAYS - 31, 1, line("Expired month")),
                SpanDigest(DigestPool.monthOf(DigestPool.monthOf(today) - 1), 1, line("Last month line")),
            ),
        )
        val tier: (String) -> SourceTier = { SourceTier.High }
        // Three reading paths, each starting from an uncleared file
        run {
            val e = Env(this); e.digest = true; e.digestStore.data = data
            val days = e.runner.digests(DigestLevel.Day, LearnLevel.Balanced, tier)!!
            assertEquals(listOf("Yesterday line"), days.digests.flatMap { d -> d.lines.map { it.text } })
            assertEquals(listOf("Last week line"), e.runner.digests(DigestLevel.Week, LearnLevel.Balanced, tier)!!.digests.flatMap { d -> d.lines.map { it.text } })
            assertEquals(listOf("Last month line"), e.runner.digests(DigestLevel.Month, LearnLevel.Balanced, tier)!!.digests.flatMap { d -> d.lines.map { it.text } })
            // Removed from the file too
            assertEquals(listOf("kept"), e.digestStore.data.notes.map { it.id })
            assertEquals(listOf(today - 1), e.digestStore.data.days.map { it.day })
            assertEquals(1, e.digestStore.data.weeks.size)
            assertEquals(1, e.digestStore.data.months.size)
        }
        run {
            val e = Env(this); e.digest = true; e.digestStore.data = data
            e.journal.data = NoticeJournalData(sinceMs = start, entries = emptyList())
            val view = e.runner.notices(start - 30 * LearnTuning.DAY_MS, start + LearnTuning.DAY_MS, LearnLevel.Balanced, tier)!!
            assertEquals(listOf("Today's line"), view.notes.map { it.text })
            assertEquals(listOf("kept"), e.digestStore.data.notes.map { it.id })
        }
        run {
            val e = Env(this); e.digest = true; e.digestStore.data = data
            val carried = e.runner.observed(LearnLevel.Balanced, tier)!!
            assertTrue("Yesterday line" in carried)
            for (no in listOf("Expired day", "Expired week", "Expired month")) assertFalse(no, no in carried)
            assertEquals(listOf(today - 1), e.digestStore.data.days.map { it.day })
        }
        // Even when nobody reads: it is cleared when it looks at things as usual
        run {
            val e = Env(this); e.digest = true; e.digestStore.data = data
            e.post()
            assertEquals(listOf("kept"), e.digestStore.data.notes.map { it.id })
            assertEquals(listOf(today - 1), e.digestStore.data.days.map { it.day })
            assertEquals(1, e.digestStore.data.weeks.size)
            assertEquals(1, e.digestStore.data.months.size)
        }
        // 'Daily message digest' off (things are kept, the retention period still counts): the one already read in is still cleaned
        run {
            val e = Env(this); e.digest = false
            e.digestStore.data = DigestData(days = listOf(DayDigest(today - LearnTuning.DAYS_KEEP + 1, 1, line("Day about to expire")), DayDigest(today - 1, 1, line("Yesterday line"))))
            e.runner.open()
            assertEquals(2, e.runner.digestDays.value.size)
            wait(3 * LearnTuning.DAY_MS)
            e.post()
            assertEquals(listOf(today - 1), e.digestStore.data.days.map { it.day })
        }
    }

    // A messaging-style notification: the body is empty and the words are in the message list - the digest request must contain the items seen for the first time this time
    @Test fun newMessagesReachTheLearningRequest() = runTest {
        val e = Env(this)
        repeat(LearnTuning.DUE_COUNT) { i ->
            val said = NoticeMessage("Alice", "Message ${i + 1}: meeting at 3 tomorrow", e.now())
            e.runner.capture(NoticeRecord("chat$i", "com.chat", e.now(), "Alice", "", messages = listOf(said), conversation = true), listOf(said))
        }
        runCurrent()
        assertEquals(1, e.model.calls.size)
        val input = e.model.input(0)
        assertTrue("Alice: Message 1: meeting at 3 tomorrow" in input)
        assertTrue("Message ${LearnTuning.DUE_COUNT}:" in input)
    }

    // ---- An in-flight request must not be cancelled by unrelated things ----

    // Last time the watch ran, a partial digest of some app was in flight; the watch stopped and started, and this time a topic digest of another app is in flight.
    // Now the previous app is no longer digested: the current request must not be cancelled on the strength of the leftover 'what was in flight was its'
    @Test fun aRequestLeftFromAnEarlierWatchDoesNotCancelALaterOne() = runTest {
        val model = Fake().also { it.gate = CompletableDeferred() }
        val busy = MutableStateFlow(false)
        val journal = MemJournal().also {
            it.data = NoticeJournalData(sinceMs = start, entries = (1..LearnTuning.NOTES_DUE_COUNT).map { i -> NoticeEntry("com.old.notes", start + i, "t", text = "text $i") })
        }
        var oldAppEligible = true
        val locked = MutableStateFlow(false)
        val runner = LearnRunner(
            TriageHooks(target = { target }, model = { TargetedModel(target, model) }, tokensToday = { 0 }, callsToday = { 0 },
                usageVersion = { MutableStateFlow(0L) }, busy = busy),
            on = { true }, consent = { TriageConsent.of(target) }, budgetLimit = { ProactiveBudget.DEFAULT_DAILY_LIMIT },
            language = { "English" }, eligible = { it != "com.old.notes" || oldAppEligible }, sensitive = { false },
            store = MemStore(), digest = { true }, journalStore = journal, digestStore = MemDigest(),
            clock = { start + testScheduler.currentTime }, zone = { ZoneOffset.UTC },
        )
        val first = backgroundScope.launch { runner.watch(locked) { locked.value } }
        runCurrent()
        assertEquals(listOf("notes"), model.kinds)
        first.cancel()
        runCurrent()
        // Restart the watch while a task is running, and pile up a full batch; once the task finishes, a topic-digest request is sent
        busy.value = true
        backgroundScope.launch { runner.watch(locked) { locked.value } }
        runCurrent()
        repeat(LearnTuning.DUE_COUNT) { i -> runner.capture(NoticeRecord("k$i", "com.shop", start + testScheduler.currentTime, "title $i", "text $i")) }
        runCurrent()
        busy.value = false
        runCurrent()
        assertEquals(listOf("notes", "learn"), model.kinds)
        assertTrue(runner.requestActive)
        val cancelled = model.cancelled
        oldAppEligible = false
        runner.poke()
        runCurrent()
        assertTrue(runner.requestActive)
        assertEquals(cancelled, model.cancelled)
        assertEquals(listOf("notes", "learn"), model.kinds)
    }

    // The config read failed once during a pass: the in-flight request is left alone, only no new one is sent this time
    @Test fun aFailedConfigurationReadLeavesTheRequestInFlightAlone() = runTest {
        val e = Env(this)
        e.model.gate = CompletableDeferred()
        e.post(count = LearnTuning.DUE_COUNT)
        assertTrue(e.runner.requestActive)
        val real = e.effective
        e.targetFails = true
        e.runner.poke()
        runCurrent()
        assertTrue(e.runner.requestActive)
        assertEquals(0, e.model.cancelled)
        assertEquals(LearnStatus.Sending, e.runner.state.value.status)
        e.targetFails = false
        e.effective = real
        e.model.reply = { newTopic("n1") }
        e.model.gate!!.complete(Unit)
        e.model.gate = null
        runCurrent()
        assertEquals(1, e.model.calls.size)
        assertEquals(listOf("Hiking"), e.store.data.topics.map { it.label })
    }

    // When the lock state cannot be read, no request may stay: not sending while locked is a hard rule, and if we do not know whether it is locked, treat it as locked. This batch is kept
    @Test fun aFailedLockReadStopsTheRequest() = runTest {
        val e = Env(this)
        e.model.gate = CompletableDeferred()
        e.post(count = LearnTuning.DUE_COUNT)
        assertTrue(e.runner.requestActive)
        e.lockReadFails = true
        e.runner.poke()
        runCurrent()
        assertFalse(e.runner.requestActive)
        assertEquals(1, e.model.cancelled)
        assertEquals(LearnTuning.DUE_COUNT, e.runner.state.value.pending)
    }

    // Delete today's day digest: the page must be able to say 'deleted, will not be made again automatically' (not 'none yet, will be digested automatically after the day is over');
    // after the user taps 'digest so far' and makes it again, it no longer counts as deleted
    @Test fun aDeletedDayIsReportedAsDeleted() = runTest {
        val e = Env(this)
        e.digest = true
        e.model.notesReply = { oneNote }
        e.model.dayReply = { """{"lines":[{"ids":["s1"],"text":"Today's line"}]}""" }
        e.post(count = LearnTuning.NOTES_DUE_COUNT)
        e.runner.digestToday()
        runCurrent()
        assertEquals(listOf(20_000L), e.runner.digestDays.value.map { it.day })
        assertTrue(e.runner.digestRemovedDays.value.isEmpty())
        e.runner.deleteDay(20_000)
        assertTrue(e.runner.digestDays.value.isEmpty())
        assertEquals(setOf(20_000L), e.runner.digestRemovedDays.value)
        // Another process can also say it
        val again = restarted(e)
        again.open()
        assertEquals(setOf(20_000L), again.digestRemovedDays.value)
        e.runner.digestToday()
        runCurrent()
        assertEquals(listOf(20_000L), e.runner.digestDays.value.map { it.day })
        assertTrue(e.runner.digestRemovedDays.value.isEmpty())
    }
}

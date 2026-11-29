package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.proactive.LearnTuning
import com.ganguydhrubo.aira.core.proactive.NoticeHints
import com.ganguydhrubo.aira.core.proactive.NoticeInbox
import com.ganguydhrubo.aira.core.proactive.NoticeRecord
import com.ganguydhrubo.aira.core.proactive.NoticeTriage
import com.ganguydhrubo.aira.core.proactive.TargetedModel
import com.ganguydhrubo.aira.core.proactive.TopicPoolData
import com.ganguydhrubo.aira.core.proactive.TriageConsent
import com.ganguydhrubo.aira.core.proactive.TriagePlanner
import com.ganguydhrubo.aira.core.proactive.TriageTarget
import com.ganguydhrubo.aira.core.model.usage.ProactiveBudget
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** After an app is disabled in "App access": its collected records, pending judgements, reminders and pending digest events are removed, in-flight requests are cancelled, and none of its are sent any more. */
@OptIn(ExperimentalCoroutinesApi::class)
class BlockedAppsTest {
    private class Fake(var reply: String) : ChatModel {
        override val capabilities = Capabilities(toolCalls = false, vision = false, contextTokens = 8_000, reasoning = false)
        val packages = mutableListOf<String>()
        var gate: CompletableDeferred<Unit>? = null
        var cancelled = 0
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            val text = (messages.single().parts.single() as Part.Text).text
            packages += Regex("App package: (\\S+)").find(text)!!.groupValues[1]
            try {
                gate?.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled++
                throw e
            }
            return ModelReply(listOf(Part.Text(reply)), StopReason.EndTurn, null)
        }
    }

    private class MemStore : TopicPoolStore {
        var data = TopicPoolData()
        override fun load() = data
        override fun save(data: TopicPoolData) { this.data = data }
        override fun dropBroken() {}
        override fun wipe() { data = TopicPoolData() }
    }

    private val target = TriageTarget("p1", "Provider", "m1")

    private inner class Env(val scope: TestScope) {
        val allowed = setOf("com.chat", "com.other")
        val blocked = HashSet<String>()
        /** Whether "App access" can be read. */
        var known = true
        val gate get() = AppGate(known, blocked.toSet())
        val locked = MutableStateFlow(false)
        val busy = MutableStateFlow(false)
        val inbox = NoticeInbox(clock = { scope.testScheduler.currentTime }, zone = { ZoneOffset.UTC })
        val hints = NoticeHints()
        val judge = Fake("""{"items":[{"id":"n1","decision":"surface","reason":"r"},{"id":"n2","decision":"surface","reason":"r"}]}""")
        val distil = Fake("""{"signals":[]}""")
        private fun hooks(m: ChatModel) = TriageHooks(
            target = { target }, model = { TargetedModel(target, m) },
            tokensToday = { 0 }, callsToday = { 0 }, usageVersion = { MutableStateFlow(0L) }, busy = busy,
        )
        val triage = TriageRunner(
            inbox, hooks(judge), on = { true }, consent = { TriageConsent.of(target) },
            budgetLimit = { ProactiveBudget.DEFAULT_DAILY_LIMIT }, language = { "English" },
            clock = { scope.testScheduler.currentTime }, planner = TriagePlanner(zone = { ZoneOffset.UTC }),
            suspended = { !known },
        )
        val learn = LearnRunner(
            hooks(distil), on = { true }, consent = { TriageConsent.of(target) },
            budgetLimit = { ProactiveBudget.DEFAULT_DAILY_LIMIT }, language = { "English" },
            eligible = { BlockedApps.learnEligible(it, allowed, emptySet(), blocked) },
            suspended = { !known },
            sensitive = { false }, store = MemStore(),
            clock = { scope.testScheduler.currentTime }, zone = { ZoneOffset.UTC },
        )

        init {
            scope.backgroundScope.launch { triage.watch(locked) { locked.value } }
            scope.backgroundScope.launch { learn.watch(locked) { locked.value } }
            scope.runCurrent()
        }

        private var n = 0
        /** Admit one the way ProactiveRuntime.admit does: into the inbox and also into the digest buffer. */
        fun post(pkg: String) {
            n++
            val r = NoticeRecord("$pkg-$n", pkg, scope.testScheduler.currentTime + n, "title $n", "text $n")
            if (BlockedApps.readable(pkg, allowed, gate) && BlockedApps.admits(r, allowed, gate)) {
                inbox.add(r)
                learn.capture(r)
            }
            scope.runCurrent()
        }

        fun syncHints() = hints.sync(inbox.state.value.records, triage.state.value.marks, true)

        fun block(pkg: String) {
            blocked += pkg
            changed()
        }

        /** "App access" became unreadable / readable again. */
        fun access(known: Boolean) {
            this.known = known
            changed()
        }

        /** Do what ProactiveRuntime does when it receives "App access changed". */
        private fun changed() {
            BlockedApps.accessChanged(gate, inbox, triage, learn)
            scope.runCurrent()
        }
    }

    private fun TestScope.wait(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test fun learnEligibilityHonoursTheBlockedSet() {
        assertTrue(BlockedApps.learnEligible("com.chat", setOf("com.chat"), emptySet(), emptySet()))
        assertFalse(BlockedApps.learnEligible("com.chat", setOf("com.chat"), emptySet(), setOf("com.chat")))
        assertFalse(BlockedApps.learnEligible("com.chat", setOf("com.chat"), setOf("com.chat"), emptySet()))
        assertFalse(BlockedApps.learnEligible("com.chat", emptySet(), emptySet(), emptySet()))
        assertFalse(BlockedApps.learnEligible("com.ganguydhrubo.aira", setOf("com.ganguydhrubo.aira"), emptySet(), emptySet()))
    }

    @Test fun blockingPurgesQueuedRecordsHintsAndEvents() = runTest {
        val e = Env(this)
        // First one judged worth a reminder and in the reminder list
        e.post("com.chat")
        wait(TriagePlanner.WINDOW_MS)
        e.syncHints()
        assertEquals(1, e.hints.state.value.list.size)
        // Then a few pending judgement and pending digest ones
        e.post("com.chat"); e.post("com.other")
        assertEquals(2, e.triage.state.value.counts.pending)
        assertEquals(3, e.learn.state.value.pending)
        e.block("com.chat")
        assertTrue(e.inbox.state.value.records.none { it.packageName == "com.chat" })
        assertEquals(1, e.triage.state.value.counts.pending)
        assertTrue(e.triage.state.value.marks.keys.none { it.startsWith("com.chat") })
        e.syncHints()
        assertTrue(e.hints.state.value.list.isEmpty())
        assertEquals(1, e.learn.state.value.pending)
        assertEquals(1, e.learn.state.value.buffered)
        // Batch ready, digest due: only other apps' are sent
        wait(TriagePlanner.WINDOW_MS)
        wait(LearnTuning.DUE_AGE_MS)
        e.post("com.other")
        assertEquals(listOf("com.chat", "com.other"), e.judge.packages)
        assertTrue(e.distil.packages.none { it == "com.chat" })
    }

    @Test fun blockingCancelsRequestsInFlightForThatApp() = runTest {
        val e = Env(this)
        e.judge.gate = CompletableDeferred()
        e.distil.gate = CompletableDeferred()
        repeat(LearnTuning.DUE_COUNT) { e.post("com.chat") }
        assertTrue(e.learn.requestActive)
        wait(TriagePlanner.WINDOW_MS)
        assertTrue(e.triage.requestActive)
        e.block("com.chat")
        assertFalse(e.triage.requestActive)
        assertFalse(e.learn.requestActive)
        assertEquals(1, e.judge.cancelled)
        assertEquals(1, e.distil.cancelled)
        assertEquals(0, e.learn.state.value.buffered)
        assertTrue(e.inbox.state.value.records.isEmpty())
        // Allowing it again brings no result and nothing is sent again
        e.judge.gate!!.complete(Unit)
        e.distil.gate!!.complete(Unit)
        wait(24 * 3_600_000L)
        assertTrue(e.triage.state.value.marks.isEmpty())
        assertEquals(listOf("com.chat"), e.judge.packages)
        assertEquals(listOf("com.chat"), e.distil.packages)
    }

    @Test fun blockingAnotherAppLeavesTheRequestAlone() = runTest {
        val e = Env(this)
        e.judge.gate = CompletableDeferred()
        e.post("com.chat")
        wait(TriagePlanner.WINDOW_MS)
        assertTrue(e.triage.requestActive)
        e.block("com.other")
        assertTrue(e.triage.requestActive)
        e.judge.gate!!.complete(Unit)
        runCurrent()
        assertEquals(1, e.triage.state.value.marks.size)
    }

    // ---- The "App access" setting cannot be read: we do not know which apps are off limits, so everything stays paused and what has piled up is left alone ----

    @get:org.junit.Rule val tmp = org.junit.rules.TemporaryFolder()

    @Test fun unreadableAppAccessReadsNoNotifications() {
        val broken = java.io.File(tmp.root, "broken.json").apply { writeText("{broken") }
        val state = com.ganguydhrubo.aira.settings.AppAccessStore(broken).current()
        assertFalse(state.available)
        // When unreadable, the "disabled" list is empty: going by it alone would treat it as none disabled
        assertTrue(state.blocked.isEmpty())
        val unknown = AppGate.of(state)
        assertFalse(unknown.known)
        val r = NoticeRecord("k", "com.chat", 1L, "title", "text")
        assertFalse(BlockedApps.readable("com.chat", setOf("com.chat"), unknown))
        assertFalse(BlockedApps.admits(r, setOf("com.chat"), unknown))
        // A missing file is readable (none disabled)
        val fresh = com.ganguydhrubo.aira.settings.AppAccessStore(java.io.File(tmp.root, "none.json")).current()
        val known = AppGate.of(fresh)
        assertTrue(known.known)
        assertTrue(BlockedApps.readable("com.chat", setOf("com.chat"), known))
        assertTrue(BlockedApps.admits(r, setOf("com.chat"), known))
        assertFalse(BlockedApps.readable("com.chat", setOf("com.chat"), known.copy(blocked = setOf("com.chat"))))
    }

    @Test fun unreadableAppAccessStopsRequestsAndKeepsWhatIsQueued() = runTest {
        val e = Env(this)
        // This batch has DUE_COUNT items: the judgement reply covers every one (the default fake reply judges only the first two, and the rest would count as failed and be resent)
        e.judge.reply = (1..LearnTuning.DUE_COUNT).joinToString(",", """{"items":[""", "]}") { """{"id":"n$it","decision":"ignore","reason":"r"}""" }
        e.judge.gate = CompletableDeferred()
        e.distil.gate = CompletableDeferred()
        repeat(LearnTuning.DUE_COUNT) { e.post("com.chat") }
        wait(TriagePlanner.WINDOW_MS)
        assertTrue(e.triage.requestActive)
        assertTrue(e.learn.requestActive)
        val records = e.inbox.state.value.records.size
        assertEquals(LearnTuning.DUE_COUNT, records)
        val buffered = e.learn.state.value.buffered

        e.access(known = false)
        // Both in-flight requests stopped; nothing is missing from the inbox or the pending digest
        assertFalse(e.triage.requestActive)
        assertFalse(e.learn.requestActive)
        assertEquals(1, e.judge.cancelled)
        assertEquals(1, e.distil.cancelled)
        assertEquals(TriageStatus.Suspended, e.triage.state.value.status)
        assertEquals(LearnStatus.Suspended, e.learn.state.value.status)
        assertEquals(records, e.inbox.state.value.records.size)
        assertEquals(buffered, e.learn.state.value.buffered)
        assertEquals(buffered, e.learn.state.value.pending)
        // Notices arriving in the meantime are not collected; nothing is sent however long we wait
        e.post("com.chat"); e.post("com.other")
        wait(24 * 3_600_000L)
        assertEquals(records, e.inbox.state.value.records.size)
        assertEquals(buffered, e.learn.state.value.buffered)
        assertEquals(1, e.judge.packages.size)
        assertEquals(1, e.distil.packages.size)

        // Readable again: carry on, and the earlier ones are sent again
        e.judge.gate = null
        e.distil.gate = null
        e.access(known = true)
        wait(TriagePlanner.WINDOW_MS)
        // The stopped attempt does not count as a failure and nothing else is resent: the digest resends that batch; a judgement batch has at most MAX_BATCH items, so these go out in two batches
        assertTrue(LearnTuning.DUE_COUNT in NoticeTriage.MAX_BATCH + 1..2 * NoticeTriage.MAX_BATCH)
        assertEquals(listOf("com.chat", "com.chat", "com.chat"), e.judge.packages)
        assertEquals(listOf("com.chat", "com.chat"), e.distil.packages)
        val c = e.triage.state.value.counts
        assertEquals(0, c.pending)
        assertEquals(0, c.failed)
        assertEquals(records, c.judged)
        assertEquals(0, e.learn.state.value.pending)
        assertEquals(0, e.learn.state.value.feed.getValue("com.chat").failed)
    }

    // During the unreadable spell the user reset it and disabled another app: once readable, clear that app's first and then carry on, so its are never sent
    @Test fun whenAppAccessComesBackTheBlockedAppIsPurgedBeforeAnythingIsSent() = runTest {
        val e = Env(this)
        // Not yet a full batch and not due: all are queued
        e.post("com.chat"); e.post("com.chat"); e.post("com.other")
        e.access(known = false)
        wait(24 * 3_600_000L)
        assertTrue(e.judge.packages.isEmpty())
        assertTrue(e.distil.packages.isEmpty())
        assertEquals(3, e.inbox.state.value.records.size)
        e.blocked += "com.chat"
        e.access(known = true)
        wait(TriagePlanner.WINDOW_MS)
        wait(LearnTuning.DUE_AGE_MS)
        e.post("com.other")
        assertTrue(e.inbox.state.value.records.none { it.packageName == "com.chat" })
        assertEquals(listOf("com.other"), e.judge.packages.distinct())
        assertEquals(listOf("com.other"), e.distil.packages.distinct())
    }
}

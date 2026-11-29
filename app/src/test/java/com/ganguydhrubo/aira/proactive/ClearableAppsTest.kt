package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.core.proactive.DayDigest
import com.ganguydhrubo.aira.core.proactive.DigestLine
import com.ganguydhrubo.aira.core.proactive.DigestNote
import com.ganguydhrubo.aira.core.proactive.DigestPool
import com.ganguydhrubo.aira.core.proactive.LearnTuning
import com.ganguydhrubo.aira.core.proactive.NoteSignal
import com.ganguydhrubo.aira.core.proactive.NoticeEntry
import com.ganguydhrubo.aira.core.proactive.SpanKind
import com.ganguydhrubo.aira.core.proactive.ObservedContact
import com.ganguydhrubo.aira.core.proactive.ObservedTopic
import com.ganguydhrubo.aira.core.proactive.SpanDigest
import com.ganguydhrubo.aira.core.proactive.TopicKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which apps "clear everything from it" lists: apps that appear only in digests are listed too (looking only at topics and contacts, such an app would have no entry point). */
class ClearableAppsTest {
    @Test fun appsThatOnlyAppearInDigestsAreListedToo() {
        val topic = ObservedTopic("k1", TopicKind.Interest, "hiking", 1L, 1L).copy(evidence = mapOf("com.topic" to listOf(20_000L)))
        val contact = ObservedContact("c1", "com.contact", "Alex", 1L, 1L)
        val note = DigestNote("d1", "com.note", 20_000L, 1L, 1L, 1, text = "A line", madeAtMs = 1L)
        val day = DayDigest(20_000, 1L, listOf(DigestLine("Line of the day", apps = listOf("com.day", "com.note"))))
        val week = SpanDigest(19_999, 1L, listOf(DigestLine("Line of the week", apps = listOf("com.week"))))
        val month = SpanDigest(19_980, 1L, listOf(DigestLine("Line of the month", apps = listOf("com.month"))))
        assertEquals(
            setOf("com.topic", "com.contact", "com.note", "com.day", "com.week", "com.month"),
            clearableApps(listOf(topic), listOf(contact), listOf(note), listOf(day), listOf(week, month)),
        )
        assertEquals(setOf("com.day", "com.note"), clearableApps(emptyList(), emptyList(), emptyList(), listOf(day), emptyList()))
        assertEquals(emptySet<String>(), clearableApps(emptyList(), emptyList(), emptyList(), emptyList(), emptyList()))
        // Apps with only raw notices kept and nothing digested yet are listed too
        assertEquals(setOf("com.day", "com.note", "com.raw"), clearableApps(emptyList(), emptyList(), emptyList(), listOf(day), emptyList(), setOf("com.raw", "com.note")))
    }

    // An app that remains only in the overview of one digest (no stored line cites it, and its partial digests and that day's digest have expired): still listed.
    // After clearing it, that overview is emptied, lines unrelated to it stay, and it is no longer in the list. Day, week and month each go through the real pool
    @Test fun appsThatOnlySurviveInAnOverviewAreListedAndCanBeCleared() {
        val utc = java.time.ZoneOffset.UTC
        val day = 20_000L
        val at = day * LearnTuning.DAY_MS + 9 * 3_600_000L
        var n = 0
        fun pool() = DigestPool(newId = { "n${++n}" }).also { p ->
            p.add("com.a", listOf(NoticeEntry("com.a", at, "Chat with A", text = "x")), listOf(NoteSignal(listOf(0), "About A")), utc, nowMs = at)
            p.add("com.b", listOf(NoticeEntry("com.b", at + 60_000, "Chat with B", text = "y")), listOf(NoteSignal(listOf(0), "About B")), utc, nowMs = at + 60_000)
        }
        fun listed(p: DigestPool) = clearableApps(emptyList(), emptyList(), p.all(), p.days(), p.spans(SpanKind.Week) + p.spans(SpanKind.Month))
        fun both(p: DigestPool) = p.dayInput(day).let { input -> input.indices.map { NoteSignal(listOf(it), input[it].text) } }

        // Day digest: the stored line cites only B, while the overview was written from A and B; the partial digests have expired
        pool().let { p ->
            val input = p.dayInput(day)
            p.setDay(day, input, listOf(NoteSignal(listOf(input.indexOfFirst { it.packageName == "com.b" }), "Only about B")), at, partial = false, brief = "About A and B")
            assertTrue(p.expire(day + LearnTuning.NOTES_KEEP_DAYS + 2))
            assertTrue(p.all().isEmpty())
            assertEquals(setOf("com.b", "com.a"), listed(p))
            assertTrue(p.removePackages { it != "com.a" })
            assertEquals("", p.days().single().brief)
            assertEquals(listOf("Only about B"), p.days().single().lines.map { it.text })
            assertEquals(setOf("com.b"), listed(p))
        }
        // Week digest: that day's digest has expired too, so A remains only in the week digest overview
        pool().let { p ->
            p.setDay(day, p.dayInput(day), both(p), at, partial = false)
            val week = DigestPool.weekOf(day)
            val input = p.spanInput(SpanKind.Week, week, true)
            p.setSpan(SpanKind.Week, week, input, listOf(NoteSignal(listOf(input.indexOfFirst { it.line.apps == listOf("com.b") }), "This week only about B")),
                at + LearnTuning.DAY_MS, partial = false, brief = "This week about A and B")
            assertTrue(p.expire(day + 40))
            assertTrue(p.all().isEmpty() && p.days().isEmpty())
            assertEquals(setOf("com.b", "com.a"), listed(p))
            assertTrue(p.removePackages { it != "com.a" })
            assertEquals("", p.spans(SpanKind.Week).single().brief)
            assertEquals(listOf("This week only about B"), p.spans(SpanKind.Week).single().lines.map { it.text })
            assertEquals(setOf("com.b"), listed(p))
        }
        // Month digest: the week digest has expired too, so A remains only in the month digest overview
        pool().let { p ->
            p.setDay(day, p.dayInput(day), both(p), at, partial = false)
            val week = DigestPool.weekOf(day)
            val days = p.spanInput(SpanKind.Week, week, true)
            p.setSpan(SpanKind.Week, week, days, days.indices.map { NoteSignal(listOf(it), days[it].line.text) }, at + LearnTuning.DAY_MS, partial = false)
            val month = DigestPool.monthOfWeek(week)
            val input = p.spanInput(SpanKind.Month, month, true)
            p.setSpan(SpanKind.Month, month, input, listOf(NoteSignal(listOf(input.indexOfFirst { it.line.apps == listOf("com.b") }), "This month only about B")),
                at + 2 * LearnTuning.DAY_MS, partial = false, brief = "This month about A and B")
            assertTrue(p.expire(day + 260))
            assertTrue(p.all().isEmpty() && p.days().isEmpty() && p.spans(SpanKind.Week).isEmpty())
            assertEquals(setOf("com.b", "com.a"), listed(p))
            assertTrue(p.removePackages { it != "com.a" })
            assertEquals("", p.spans(SpanKind.Month).single().brief)
            assertEquals(listOf("This month only about B"), p.spans(SpanKind.Month).single().lines.map { it.text })
            assertEquals(setOf("com.b"), listed(p))
        }
    }

    // Overview already cleared and only old source records left: they must not make the app listed (there is nothing left to clear)
    @Test fun aClearedOverviewsLeftoverSourcesAreNotListed() {
        val lines = listOf(DigestLine("Only about B", apps = listOf("com.b")))
        val day = DayDigest(20_000, 1L, lines, brief = "", briefApps = listOf("com.a", "com.b"))
        val span = SpanDigest(19_996, 1L, lines, brief = "", briefApps = listOf("com.a", "com.b"))
        assertEquals(setOf("com.b"), clearableApps(emptyList(), emptyList(), emptyList(), listOf(day), listOf(span)))
        // Counts only while the overview is still there
        assertEquals(setOf("com.b", "com.a"), clearableApps(emptyList(), emptyList(), emptyList(), listOf(day.copy(brief = "A and B")), emptyList()))
        assertEquals(setOf("com.b", "com.a"), clearableApps(emptyList(), emptyList(), emptyList(), emptyList(), listOf(span.copy(brief = "A and B"))))
    }

    // Each case where "digest up to now" cannot run has a sentence to say; none when it can run
    @Test fun manualDigestSaysWhyItCannotRun() {
        assertEquals(null, makeBlocked(budgetOut = false, status = LearnStatus.Idle))
        assertEquals(null, makeBlocked(budgetOut = false, status = LearnStatus.Waiting))
        assertEquals(com.ganguydhrubo.aira.R.string.proactive_learn_state_budget, makeBlocked(budgetOut = true, status = LearnStatus.Idle))
        // The ledger still has budget but a request was refused (the executor remembers not to send any more today)
        assertEquals(com.ganguydhrubo.aira.R.string.proactive_learn_state_budget, makeBlocked(budgetOut = false, status = LearnStatus.BudgetUsedUp))
        assertEquals(com.ganguydhrubo.aira.R.string.proactive_status_access, makeBlocked(budgetOut = false, status = LearnStatus.Suspended))
        assertEquals(com.ganguydhrubo.aira.R.string.proactive_status_access, makeBlocked(budgetOut = true, status = LearnStatus.Suspended))
    }
}

package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.proactive.DayDigest
import com.ganguydhrubo.aira.core.proactive.DigestLine
import com.ganguydhrubo.aira.core.proactive.DigestNote
import com.ganguydhrubo.aira.core.proactive.DigestPool
import com.ganguydhrubo.aira.core.proactive.SpanDigest
import com.ganguydhrubo.aira.core.proactive.SpanKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure logic of the tiered "What Aira knows" pages: what the index lists, and whether what a page points to still exists. */
class KnowPagesTest {
    private val today = 20_000L
    private val week = DigestPool.weekOf(today)
    private val month = DigestPool.monthOf(today)
    private fun note(id: String, day: Long) = DigestNote(id, "com.chat", day, 1, 2, 1, "Group", "Line $id")
    private val line = DigestLine("A line", notes = listOf("n1"), apps = listOf("com.chat"))
    private fun data(
        canMake: Boolean = false, notes: List<DigestNote> = emptyList(), days: List<DayDigest> = emptyList(),
        weeks: List<SpanDigest> = emptyList(), months: List<SpanDigest> = emptyList(),
    ) = KnowData(today, canMake, notes, days, weeks, months)

    // Daily: list days that have a day digest and days that have only partial digests (the digest is not made yet or was deleted); when it can be made, today always has a row; newest first, no duplicates
    @Test fun theIndexListsDaysWithADigestOrNotesAndTodayWhenItCanBeMade() {
        assertTrue(data().dayKeys().isEmpty())
        assertEquals(listOf(today), data(canMake = true).dayKeys())
        val d = data(
            notes = listOf(note("a", today - 3), note("b", today - 1), note("c", today - 1)),
            days = listOf(DayDigest(today - 1, 1, listOf(line)), DayDigest(today - 9, 1, emptyList())),
        )
        assertEquals(listOf(today - 1, today - 3, today - 9), d.dayKeys())
        assertEquals(listOf(today, today - 1), data(canMake = true, days = listOf(DayDigest(today - 1, 1, listOf(line)))).dayKeys())
    }

    // Weekly, monthly: the stored ones; when it can be made, this week and this month each have a row
    @Test fun theIndexListsStoredSpansAndTheCurrentOnesWhenTheyCanBeMade() {
        val old = SpanDigest(week - 14, 1, listOf(line))
        assertEquals(listOf(week - 14), data(weeks = listOf(old)).spanKeys(SpanKind.Week))
        assertEquals(listOf(week, week - 14), data(canMake = true, weeks = listOf(old)).spanKeys(SpanKind.Week))
        assertEquals(listOf(month), data(canMake = true).spanKeys(SpanKind.Month))
        assertTrue(data().spanKeys(SpanKind.Month).isEmpty())
    }

    // A page whose target no longer exists is no longer valid (the page goes back one level): identified by which day and which line, not by position
    @Test fun aPageIsValidOnlyWhileWhatItPointsAtIsStillThere() {
        val other = DigestLine("Another line", notes = listOf("n2"), apps = listOf("com.chat"))
        val d = data(
            notes = listOf(note("n1", today - 1)), days = listOf(DayDigest(today - 1, 1, listOf(line))),
            weeks = listOf(SpanDigest(week, 1, listOf(line))),
        )
        for (always in listOf(KnowPage.Topics, KnowPage.Contacts, KnowPage.Clear)) assertTrue(data().valid(always))
        assertTrue(d.valid(KnowPage.Day(today - 1)))
        assertFalse(d.valid(KnowPage.Day(today - 2)))
        assertFalse("Nothing yet today, and it cannot be made", d.valid(KnowPage.Day(today)))
        assertTrue(data(canMake = true).valid(KnowPage.Day(today)))
        assertTrue(d.valid(KnowPage.DayLine(today - 1, line)))
        // That line was removed and replaced by another: the old page is no longer valid and does not land on whatever line now sits at that position
        val replaced = data(days = listOf(DayDigest(today - 1, 2, listOf(other))))
        assertFalse(replaced.valid(KnowPage.DayLine(today - 1, line)))
        assertTrue(replaced.valid(KnowPage.DayLine(today - 1, other)))
        assertTrue(d.valid(KnowPage.Span(SpanKind.Week, week)))
        assertFalse(d.valid(KnowPage.Span(SpanKind.Month, month)))
        assertTrue(d.valid(KnowPage.SpanLine(SpanKind.Week, week, line)))
        assertFalse(d.valid(KnowPage.SpanLine(SpanKind.Week, week, other)))
        assertFalse(d.valid(KnowPage.SpanLine(SpanKind.Month, month, line)))
        assertTrue(d.valid(KnowPage.Note("n1")))
        assertFalse(d.valid(KnowPage.Note("n9")))
    }

    // The lines that say "will be summarised automatically" or "tap the row below" are used only when it can really be done now; when it cannot, they just say "none yet"
    @Test fun theNoteOverADaysDigestOnlyPromisesWhatCanHappen() {
        val full = DayDigest(today, 1, listOf(line))
        val empty = DayDigest(today, 1, emptyList())
        for (canMake in listOf(true, false)) for (isToday in listOf(true, false)) {
            assertEquals(null, dayNote(full, removed = false, isToday = isToday, canMake = canMake))
            assertEquals(R.string.proactive_learn_day_nothing, dayNote(empty, false, isToday, canMake))
        }
        assertEquals(R.string.proactive_learn_day_none, dayNote(null, removed = false, isToday = true, canMake = true))
        assertEquals(R.string.proactive_know_day_pending, dayNote(null, removed = false, isToday = false, canMake = true))
        assertEquals(R.string.proactive_learn_empty, dayNote(null, removed = false, isToday = true, canMake = false))
        assertEquals(R.string.proactive_learn_empty, dayNote(null, removed = false, isToday = false, canMake = false))
        // Deleted ones: only for today, and only when it can be made, say "tap the row below if you want it"
        assertEquals(R.string.proactive_learn_span_removed, dayNote(null, removed = true, isToday = true, canMake = true))
        assertEquals(R.string.proactive_know_removed, dayNote(null, removed = true, isToday = true, canMake = false))
        assertEquals(R.string.proactive_know_removed, dayNote(null, removed = true, isToday = false, canMake = true))
    }

    @Test fun theNoteOverASpansDigestOnlyPromisesWhatCanHappen() {
        assertEquals(null, spanNote(SpanDigest(week, 1, listOf(line)), false, SpanKind.Week, true))
        assertEquals(R.string.proactive_learn_span_nothing, spanNote(SpanDigest(week, 1, emptyList()), false, SpanKind.Week, false))
        assertEquals(R.string.proactive_learn_week_none, spanNote(null, false, SpanKind.Week, canMake = true))
        assertEquals(R.string.proactive_learn_month_none, spanNote(null, false, SpanKind.Month, canMake = true))
        assertEquals(R.string.proactive_learn_empty, spanNote(null, false, SpanKind.Week, canMake = false))
        assertEquals(R.string.proactive_learn_span_removed, spanNote(null, true, SpanKind.Month, canMake = true))
        assertEquals(R.string.proactive_know_removed, spanNote(null, true, SpanKind.Month, canMake = false))
    }
}

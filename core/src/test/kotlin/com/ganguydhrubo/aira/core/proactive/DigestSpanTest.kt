package com.ganguydhrubo.aira.core.proactive

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The part of the week digest (level 3) and the month digest (level 4) in [DigestPool]: which one to make, the input, recording, deletion passing upwards, how long they are kept. */
class DigestSpanTest {
    private val utc = ZoneOffset.UTC
    private val dayMs = LearnTuning.DAY_MS
    private var n = 0
    private fun pool(data: DigestData = DigestData()) = DigestPool(data) { "d${++n}" }
    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).toEpochDay()

    // 2024-09-30 is a Monday; that week ends on 10-06 (Sunday) and counts as October's
    private val mon = day(2024, 9, 30)
    private val nextMon = mon + 7
    private val oct = day(2024, 10, 1)
    private val nov = day(2024, 11, 1)

    private val noWait = { _: Long, _: Boolean -> false }
    private val waitIfOwed = { _: Long, owed: Boolean -> owed }
    private val noSkip = { _: Long -> false }

    /** Records a few segment-digest lines (one line per segment of notifications) for the day [day], without making a day digest. Returns those lines. */
    private fun notes(p: DigestPool, day: Long, vararg texts: String, pkg: String = "com.chat", madeAt: Long = day * dayMs + 20 * 3_600_000L): List<DigestNote> {
        val before = p.all().map { it.id }.toSet()
        val entries = texts.indices.map { NoticeEntry(pkg, day * dayMs + 9 * 3_600_000L + it, "Group", "A", "x", keyId = "k", sig = it) }
        p.add(pkg, entries, texts.mapIndexed { i, t -> NoteSignal(listOf(i), "Ln:$t") }, utc, nowMs = madeAt)
        return p.all().filter { it.id !in before }
    }

    /** Records segment digests for the day [day] and makes a day digest: one day-digest line per segment-digest line (its text is [texts]). */
    private fun dayWith(p: DigestPool, day: Long, vararg texts: String, pkg: String = "com.chat", partial: Boolean = false, madeAt: Long = day * dayMs + 23 * 3_600_000L): List<DigestNote> {
        val added = notes(p, day, *texts, pkg = pkg, madeAt = madeAt - 1)
        val input = p.dayInput(day)
        p.setDay(day, input, input.indices.map { NoteSignal(listOf(it), input[it].text.removePrefix("Ln:")) }, madeAt, partial)
        return added
    }

    private fun week(p: DigestPool, start: Long, at: Long, partial: Boolean = false, pick: (List<SpanInput>) -> List<NoteSignal> = { all -> all.indices.map { NoteSignal(listOf(it), "Wk:" + all[it].line.text) } }) {
        val input = p.spanInput(SpanKind.Week, start, withPartial = partial)
        p.setSpan(SpanKind.Week, start, input, pick(input), at, partial)
    }

    @Test fun weeksRunMondayToSundayAndBelongToTheMonthTheyEndIn() {
        assertEquals(mon, DigestPool.weekOf(mon))
        assertEquals(mon, DigestPool.weekOf(mon + 6))
        assertEquals(nextMon, DigestPool.weekOf(mon + 7))
        assertEquals(mon - 7, DigestPool.weekOf(mon - 1))
        // 1970-01-01 is a Thursday: the Monday of its week is before the epoch
        assertEquals(-3L, DigestPool.weekOf(0))
        assertEquals(oct, DigestPool.monthOf(day(2024, 10, 31)))
        assertEquals(nov, DigestPool.monthOf(nov))
        // the week starting 9-30 ends on 10-06: counts as October's; the week starting 10-28 ends on 11-03: counts as November's
        assertEquals(oct, DigestPool.monthOfWeek(mon))
        assertEquals(nov, DigestPool.monthOfWeek(day(2024, 10, 28)))
    }

    // which week to do: the earliest week that is over, has full day digests, and has no full week digest yet; if a day inside still owes a day digest, wait for it first
    @Test fun dueWeekIsTheEarliestFinishedWeekWhoseDaysAreDone() {
        val p = pool()
        dayWith(p, mon, "Monday matter")
        dayWith(p, mon + 2, "Wednesday matter")
        dayWith(p, nextMon, "Next Monday matter")
        // this week is not over yet
        assertNull(p.dueWeek(mon + 6, waitIfOwed, noSkip))
        assertEquals(mon, p.dueWeek(nextMon, waitIfOwed, noSkip))
        // Friday has lines but no day digest yet: wait; if told not to wait (after several failed tries), do it
        notes(p, mon + 4, "Friday matter")
        assertNull(p.dueWeek(nextMon, waitIfOwed, noSkip))
        assertEquals(mon, p.dueWeek(nextMon, noWait, noSkip))
        // the caller can also tell it to wait (that day still has notifications without a segment digest)
        assertNull(p.dueWeek(nextMon, { d, _ -> d == mon + 5 }, noSkip))
        assertNull(p.dueWeek(nextMon, noWait) { it == mon })
        // after it is done, the next week comes (if it is over)
        week(p, mon, at = nextMon * dayMs)
        assertNull(p.dueWeek(nextMon + 6, noWait, noSkip))
        assertEquals(nextMon, p.dueWeek(nextMon + 7, noWait, noSkip))
    }

    // after a week digest is done, the day digest of one of its days was redone (notifications were caught up): this week is redone once as well, and only once
    @Test fun aWeekIsRedoneWhenOneOfItsDaysIsRedoneLater() {
        val p = pool()
        dayWith(p, mon, "Monday matter")
        week(p, mon, at = nextMon * dayMs)
        assertNull(p.dueWeek(nextMon, waitIfOwed, noSkip))
        p.setDay(mon, p.dayInput(mon), listOf(NoteSignal(listOf(0), "Redone Monday")), nextMon * dayMs + 5, partial = false)
        assertEquals(mon, p.dueWeek(nextMon, waitIfOwed, noSkip))
        week(p, mon, at = nextMon * dayMs + 9)
        assertNull(p.dueWeek(nextMon, waitIfOwed, noSkip))
        assertEquals(listOf("Wk:Redone Monday"), p.span(SpanKind.Week, mon)!!.lines.map { it.text })
        // the time it is made is not earlier than the next level's: even if the clock is turned back, it does not redo forever
        p.setDay(mon, p.dayInput(mon), emptyList(), nextMon * dayMs + 100, partial = false)
        week(p, mon, at = 5)
        assertNull(p.dueWeek(nextMon, waitIfOwed, noSkip))
        assertEquals(nextMon * dayMs + 100, p.span(SpanKind.Week, mon)!!.madeAtMs)
    }

    // the "so far" one: the automatic one does not take a half-finished day digest as input; once the week is over, the "so far" week digest has to be redone as a full one
    @Test fun partialsAreOnlyForTheUserAndAreRedoneOnceThePeriodEnds() {
        val p = pool()
        dayWith(p, mon, "Monday matter")
        dayWith(p, mon + 1, "Tuesday so far", partial = true)
        assertEquals(listOf("Monday matter"), p.spanInput(SpanKind.Week, mon, withPartial = false).map { it.line.text })
        assertEquals(listOf(mon to "Monday matter", mon + 1 to "Tuesday so far"), p.spanInput(SpanKind.Week, mon, withPartial = true).map { it.from to it.line.text })
        week(p, mon, at = (mon + 1) * dayMs + 1, partial = true)
        assertTrue(p.span(SpanKind.Week, mon)!!.partial)
        assertEquals(2, p.span(SpanKind.Week, mon)!!.inputCount)
        // before Tuesday is over, this week still owes a day digest
        assertNull(p.dueWeek(nextMon, waitIfOwed, noSkip))
        p.setDay(mon + 1, p.dayInput(mon + 1), listOf(NoteSignal(listOf(0), "Tuesday complete")), (mon + 2) * dayMs, partial = false)
        assertEquals(mon, p.dueWeek(nextMon, waitIfOwed, noSkip))
        // a week with only a half-finished day digest: nothing can be done automatically
        val q = pool()
        dayWith(q, mon, "So far", partial = true)
        assertNull(q.dueWeek(nextMon, noWait, noSkip))
    }

    // the input is too long: the days take turns, and each day keeps the lines at the front, instead of only the first few days remaining
    @Test fun longInputKeepsTheFirstLinesOfEveryDay() {
        val p = pool()
        val long = "L".repeat(280)
        for (d in 0 until 7) dayWith(p, mon + d, *(0 until 15).map { "$d-$it$long" }.toTypedArray())
        val input = p.spanInput(SpanKind.Week, mon, withPartial = false)
        assertTrue(input.sumOf { it.line.text.length } <= LearnTuning.SPAN_INPUT_CHARS)
        val perDay = input.groupBy { it.from }.mapValues { it.value.size }
        assertEquals((0 until 7).map { mon + it }.toSet(), perDay.keys)
        assertTrue(perDay.toString(), perDay.values.max() - perDay.values.min() <= 1)
        // what each day keeps are the front ones, ordered by day and in the original order
        assertEquals(input.map { it.from }, input.map { it.from }.sorted())
        assertTrue(input.filter { it.from == mon }.mapIndexed { i, l -> l.line.text.startsWith("0-$i") }.all { it })
        // when it is not long, everything goes in
        val q = pool()
        dayWith(q, mon, "a", "b", "c")
        assertEquals(3, q.spanInput(SpanKind.Week, mon, withPartial = false).size)
    }

    // each line of a week digest records all the way down: which days, which segment digests, which apps. A whole line that cannot point to grounds, or whose grounds are gone, is dropped
    @Test fun weekLinesKeepTheirGroundsAllTheWayDown() {
        val p = pool()
        val a = dayWith(p, mon, "Monday chat matter")
        val b = dayWith(p, mon + 2, "Wednesday mail matter", pkg = "com.mail")
        val input = p.spanInput(SpanKind.Week, mon, withPartial = false)
        p.setSpan(SpanKind.Week, mon, input, listOf(NoteSignal(listOf(0, 1), "Two days together"), NoteSignal(listOf(9), "No grounds"), NoteSignal(listOf(1), " ")), 77, partial = false)
        val w = p.span(SpanKind.Week, mon)!!
        assertEquals(
            listOf(DigestLine("Two days together", notes = (a + b).map { it.id }, apps = listOf("com.chat", "com.mail"), days = listOf(mon, mon + 2))),
            w.lines,
        )
        assertEquals(2, w.inputCount)
        assertEquals(listOf(mon), p.spans(SpanKind.Week).map { it.start })
        assertEquals(p.data(), pool(p.data()).data())
        // while the request was in flight the Wednesday line was deleted (the segment digest it is grounded on was deleted by the user): the line that merged it is dropped whole
        p.delete(b.single().id)
        p.setSpan(SpanKind.Week, mon, input, listOf(NoteSignal(listOf(0, 1), "Two days together"), NoteSignal(listOf(0), "Monday only")), 78, partial = false)
        assertEquals(listOf("Monday only"), p.span(SpanKind.Week, mon)!!.lines.map { it.text })
    }

    /** Two weeks, each with a week digest, then merged into the October month digest (one week-digest line per line). */
    private fun twoWeeksAndAMonth(p: DigestPool): Pair<List<DigestNote>, List<DigestNote>> {
        val first = dayWith(p, mon, "Week one chat matter") + dayWith(p, mon + 1, "Week one mail matter", pkg = "com.mail")
        val second = dayWith(p, nextMon, "Week two chat matter")
        week(p, mon, at = nextMon * dayMs)
        week(p, nextMon, at = (nextMon + 7) * dayMs)
        val input = p.spanInput(SpanKind.Month, oct, withPartial = false)
        p.setSpan(SpanKind.Month, oct, input, input.indices.map { NoteSignal(listOf(it), "Mo:" + input[it].line.text) } +
            NoteSignal(input.indices.toList(), "Mo:Three matters together"), nov * dayMs, partial = false)
        return first to second
    }

    // month digest: the input is the week digests of the weeks that end in this month; each line records which weeks, which days, which segment digests, which apps
    @Test fun monthLinesAreBuiltFromTheWeeksThatEndInTheMonth() {
        val p = pool()
        val (first, second) = twoWeeksAndAMonth(p)
        val m = p.span(SpanKind.Month, oct)!!
        assertEquals(listOf("Mo:Wk:Week one chat matter", "Mo:Wk:Week one mail matter", "Mo:Wk:Week two chat matter", "Mo:Three matters together"), m.lines.map { it.text })
        assertEquals(DigestLine("Mo:Wk:Week one mail matter", notes = listOf(first[1].id), apps = listOf("com.mail"), days = listOf(mon + 1), weeks = listOf(mon)), m.lines[1])
        val all = m.lines[3]
        assertEquals(listOf(mon, nextMon), all.weeks)
        assertEquals(listOf(mon, mon + 1, nextMon), all.days)
        assertEquals((first + second).map { it.id }, all.notes)
        assertEquals(listOf("com.chat", "com.mail"), all.apps)
        assertEquals(p.data(), pool(p.data()).data())
    }

    // which month to do: the earliest month that is over, has full week digests, and has no full month digest yet; if a week inside still owes a week digest, wait for it first
    @Test fun dueMonthWaitsForItsWeeks() {
        val p = pool()
        dayWith(p, mon, "Week one matter")
        dayWith(p, nextMon, "Week two matter")
        week(p, mon, at = nextMon * dayMs)
        // October is not over yet
        assertNull(p.dueMonth(day(2024, 10, 31), waitIfOwed, noSkip))
        // the week digest of week two is not done yet: wait; if told not to wait, do it
        assertNull(p.dueMonth(nov, waitIfOwed, noSkip))
        assertEquals(oct, p.dueMonth(nov, noWait, noSkip))
        assertNull(p.dueMonth(nov, noWait) { it == oct })
        week(p, nextMon, at = (nextMon + 7) * dayMs)
        assertEquals(oct, p.dueMonth(nov, waitIfOwed, noSkip))
        // one week in this month has only lines and not even a day digest yet: wait too (once that is done that week needs a week digest)
        notes(p, nextMon + 7, "Week three matter")
        assertNull(p.dueMonth(nov, waitIfOwed, noSkip))
        assertEquals(oct, p.dueMonth(nov, noWait, noSkip))
        val input = p.spanInput(SpanKind.Month, oct, withPartial = false)
        p.setSpan(SpanKind.Month, oct, input, emptyList(), nov * dayMs, partial = false)
        assertNull(p.dueMonth(nov, noWait, noSkip))
        // one of the weeks was redone afterwards: this month is redone with it
        week(p, mon, at = nov * dayMs + 5)
        assertEquals(oct, p.dueMonth(nov, noWait, noSkip))
    }

    // deletion passes upwards: when a segment-digest line is deleted, the lines grounded on it at every level are removed; nothing else is touched
    @Test fun deletingANoteRemovesEveryLineBuiltOnIt() {
        val p = pool()
        val (first, _) = twoWeeksAndAMonth(p)
        assertTrue(p.delete(first[1].id))
        assertTrue(p.day(mon + 1)!!.lines.isEmpty())
        assertEquals(listOf("Wk:Week one chat matter"), p.span(SpanKind.Week, mon)!!.lines.map { it.text })
        assertEquals(listOf("Mo:Wk:Week one chat matter", "Mo:Wk:Week two chat matter"), p.span(SpanKind.Month, oct)!!.lines.map { it.text })
        // not redone because of it (the next level was not redone)
        assertNull(p.dueWeek(nov, waitIfOwed, noSkip))
        assertNull(p.dueMonth(nov + 31, waitIfOwed, noSkip))
    }

    // when a day digest is deleted: the lines in the week and month digests grounded on that day are removed; when a week digest is deleted: the lines in the month digest grounded on it are removed
    @Test fun deletingADayOrAWeekRemovesTheLinesAbove() {
        val p = pool()
        twoWeeksAndAMonth(p)
        assertTrue(p.deleteDay(mon))
        assertEquals(listOf("Wk:Week one mail matter"), p.span(SpanKind.Week, mon)!!.lines.map { it.text })
        assertEquals(listOf("Mo:Wk:Week one mail matter", "Mo:Wk:Week two chat matter"), p.span(SpanKind.Month, oct)!!.lines.map { it.text })
        assertTrue(p.deleteSpan(SpanKind.Week, nextMon))
        assertNull(p.span(SpanKind.Week, nextMon))
        assertEquals(listOf("Mo:Wk:Week one mail matter"), p.span(SpanKind.Month, oct)!!.lines.map { it.text })
        assertFalse(p.deleteSpan(SpanKind.Week, nextMon))
        assertTrue(p.deleteSpan(SpanKind.Month, oct))
        assertTrue(p.spans(SpanKind.Month).isEmpty())
        // deleting a month digest does not touch the ones below
        assertEquals(1, p.spans(SpanKind.Week).size)
    }

    // clearing an app: the lines grounded on it at every level are removed (even if also grounded on another app)
    @Test fun purgingAnAppReachesEveryLevel() {
        val p = pool()
        twoWeeksAndAMonth(p)
        assertTrue(p.removePackages { it != "com.mail" })
        assertEquals(listOf("Wk:Week one chat matter"), p.span(SpanKind.Week, mon)!!.lines.map { it.text })
        assertEquals(listOf("Mo:Wk:Week one chat matter", "Mo:Wk:Week two chat matter"), p.span(SpanKind.Month, oct)!!.lines.map { it.text })
        assertFalse(p.removePackages { it != "com.mail" })
        assertTrue(p.clear())
        assertTrue(p.spans(SpanKind.Week).isEmpty() && p.spans(SpanKind.Month).isEmpty())
    }

    // expiry does not pass upwards: when the lower ones expire and are deleted, the lines above stay (they just no longer record the segment digests that are gone), and are not redone because of it; each level has its own period
    @Test fun expiryDoesNotTravelUpward() {
        val p = pool()
        twoWeeksAndAMonth(p)
        assertTrue(p.expire(nextMon + LearnTuning.NOTES_KEEP_DAYS + 1))
        assertTrue(p.all().isEmpty())
        assertEquals(4, p.span(SpanKind.Month, oct)!!.lines.size)
        assertTrue((p.days().flatMap { it.lines } + p.spans(SpanKind.Week).flatMap { it.lines } + p.spans(SpanKind.Month).flatMap { it.lines }).all { it.notes.isEmpty() })
        assertTrue(p.expire(nextMon + LearnTuning.DAYS_KEEP + 1))
        assertTrue(p.days().isEmpty())
        assertEquals(2, p.spans(SpanKind.Week).size)
        assertNull(p.dueWeek(nextMon + 100, waitIfOwed, noSkip))
        assertNull(p.dueMonth(nextMon + 100, waitIfOwed, noSkip))
        // a week digest is counted from the day it ends and kept for WEEKS_KEEP_DAYS days; a month digest is counted from the last day of that month and kept for MONTHS_KEEP_DAYS days
        assertFalse(p.expire(mon + 6 + LearnTuning.WEEKS_KEEP_DAYS))
        assertTrue(p.expire(mon + 6 + LearnTuning.WEEKS_KEEP_DAYS + 1))
        assertEquals(listOf(nextMon), p.spans(SpanKind.Week).map { it.start })
        assertTrue(p.expire(nextMon + 6 + LearnTuning.WEEKS_KEEP_DAYS + 1))
        assertEquals(4, p.span(SpanKind.Month, oct)!!.lines.size)
        val octEnd = java.time.LocalDate.ofEpochDay(oct).plusMonths(1).toEpochDay() - 1
        assertFalse(p.expire(octEnd + LearnTuning.MONTHS_KEEP_DAYS))
        assertTrue(p.expire(octEnd + LearnTuning.MONTHS_KEEP_DAYS + 1))
        assertTrue(p.spans(SpanKind.Month).isEmpty())
    }

    // before digesting upwards, whether today's day digest needs to be (re)done first: today has lines but no digest, or new lines arrived after it was made
    @Test fun todayIsStaleWhenNotesCameAfterItsDigest() {
        val p = pool()
        assertFalse(p.todayStale(mon))
        notes(p, mon, "Morning matter", madeAt = 100)
        assertTrue(p.todayStale(mon))
        p.setDay(mon, p.dayInput(mon), listOf(NoteSignal(listOf(0), "So far")), 200, partial = true)
        assertFalse(p.todayStale(mon))
        notes(p, mon, "Afternoon matter", madeAt = 300)
        assertTrue(p.todayStale(mon))
    }

    // saved by an old version (no weeks or months, no days or weeks on the lines): can still be read
    @Test fun olderFilesStillDecode() {
        val old = """{"version":1,"notes":[],"days":[{"day":$mon,"madeAtMs":5,"lines":[{"text":"An old line","notes":["d1"],"apps":["com.chat"]}],"noteCount":1}]}"""
        val data = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(DigestData.serializer(), old)
        val p = pool(data)
        assertEquals(DigestLine("An old line", listOf("d1"), listOf("com.chat")), p.day(mon)!!.lines.single())
        assertTrue(p.spans(SpanKind.Week).isEmpty())
        assertEquals(mon, p.dueWeek(nextMon, waitIfOwed, noSkip))
    }

    // while a week digest request was in flight, the segment digests expired and were deleted (the ids recorded on the lines were struck off): the lines themselves are still there, the result is recorded as usual, and must not be dropped whole as "grounds gone"
    @Test fun notesExpiringDuringARequestDoNotDropTheResult() {
        val p = pool()
        dayWith(p, mon, "Monday matter")
        val input = p.spanInput(SpanKind.Week, mon, withPartial = false)
        assertTrue(p.expire(mon + LearnTuning.NOTES_KEEP_DAYS + 1))
        assertTrue(p.day(mon)!!.lines.single().notes.isEmpty())
        p.setSpan(SpanKind.Week, mon, input, listOf(NoteSignal(listOf(0), "Wk:Monday matter")), 5, partial = false)
        val line = p.span(SpanKind.Week, mon)!!.lines.single()
        assertEquals("Wk:Monday matter", line.text)
        assertTrue(line.notes.isEmpty())
        assertEquals(listOf(mon), line.days)
    }

    // which days a month digest actually covers: from the Monday of its first counted week to the Sunday of its last counted week
    @Test fun aMonthCoversTheWeeksThatEndInIt() {
        // October 2024: 10-01 is a Tuesday and its week starts on 9-30; 10-31 is a Thursday and its week ends on 11-03 and counts as November's, so October covers up to 10-27
        assertEquals(day(2024, 9, 30)..day(2024, 10, 27), DigestPool.monthCover(oct))
        // 11-30 is a Saturday and its week ends on 12-01 and counts as December's: November covers up to 11-24
        assertEquals(day(2024, 10, 28)..day(2024, 11, 24), DigestPool.monthCover(nov))
        // when the month end is exactly a Sunday: covers up to the month end; when the 1st is exactly a Monday: from the 1st
        assertEquals(day(2025, 8, 31), DigestPool.monthCover(day(2025, 8, 1)).last)
        assertEquals(day(2025, 9, 1), DigestPool.monthCover(day(2025, 9, 1)).first)
        // every day falls in exactly one month, consistent with what monthOfWeek says
        for (d in day(2024, 1, 1)..day(2026, 12, 31)) {
            val m = DigestPool.monthOfWeek(DigestPool.weekOf(d))
            assertTrue("$d", d in DigestPool.monthCover(m))
        }
    }

    // ---- once deleted it is no longer made automatically ----

    // when a day digest is deleted: readers cannot see it; if it still has lines, and new lines are caught up later, none of them are made automatically again; saved and read back it is still so
    @Test fun aDeletedDayIsNotMadeAgain() {
        val p = pool()
        dayWith(p, mon, "Monday matter")
        assertTrue(p.deleteDay(mon))
        assertFalse(p.deleteDay(mon))
        assertNull(p.day(mon))
        assertTrue(p.days().isEmpty())
        assertTrue(p.dayRemoved(mon))
        assertEquals(1, p.notes(mon).size)
        assertNull(p.dueDay(mon + 1) { true })
        // later notifications of that day were caught up and written as lines
        notes(p, mon, "Caught up later", madeAt = (mon + 1) * dayMs + 5)
        assertNull(p.dueDay(mon + 1) { true })
        val back = pool(p.data())
        assertNull(back.dueDay(mon + 1) { true })
        assertTrue(back.dayRemoved(mon) && back.days().isEmpty())
        // a day that was never made has nothing to delete
        assertFalse(p.deleteDay(mon + 3))
        // the user asks for it again: it is made and the mark is gone; that one is a "so far" one, and is completed as usual after the day is over
        p.setDay(mon, p.dayInput(mon), listOf(NoteSignal(listOf(0), "Asked again")), (mon + 1) * dayMs + 9, partial = true)
        assertFalse(p.dayRemoved(mon))
        assertEquals(listOf("Asked again"), p.day(mon)!!.lines.map { it.text })
        assertEquals(mon, p.dueDay(mon + 1) { true })
    }

    // a deleted day counts as absent for the week digest: not used as input, does not cause a redo, and a week left with only that day is not recorded as "done, nothing there" either
    @Test fun aDeletedDayIsInvisibleToItsWeek() {
        val p = pool()
        dayWith(p, mon, "Monday matter")
        dayWith(p, mon + 2, "Wednesday matter")
        week(p, mon, at = nextMon * dayMs)
        assertTrue(p.deleteDay(mon + 2))
        assertEquals(listOf("Wk:Monday matter"), p.span(SpanKind.Week, mon)!!.lines.map { it.text })
        assertNull(p.dueWeek(nextMon, waitIfOwed, noSkip))
        assertEquals(listOf("Monday matter"), p.spanInput(SpanKind.Week, mon, withPartial = true).map { it.line.text })
        // while the request was in flight that day was deleted: the lines grounded on it are not written back
        val q = pool()
        dayWith(q, mon, "Monday matter")
        dayWith(q, mon + 2, "Wednesday matter")
        val input = q.spanInput(SpanKind.Week, mon, withPartial = false)
        q.deleteDay(mon + 2)
        q.setSpan(SpanKind.Week, mon, input, listOf(NoteSignal(listOf(0, 1), "Two days merged"), NoteSignal(listOf(0), "Monday only")), nextMon * dayMs, partial = false)
        assertEquals(listOf("Monday only"), q.span(SpanKind.Week, mon)!!.lines.map { it.text })
        // the only day in a week was deleted: this week has nothing to do, and does not owe anything either
        val r = pool()
        dayWith(r, mon, "Monday matter")
        r.deleteDay(mon)
        assertNull(r.dueWeek(nextMon, waitIfOwed, noSkip))
        assertTrue(r.spanInput(SpanKind.Week, mon, withPartial = true).isEmpty())
        assertTrue(r.spans(SpanKind.Week).isEmpty())
    }

    // when a week digest is deleted: it is no longer made automatically - even if the day digest of one of its days is redone afterwards; saved and read back it is still so; it only comes back when the user asks again
    @Test fun aDeletedWeekIsNotMadeAgain() {
        val p = pool()
        dayWith(p, mon, "Monday matter")
        week(p, mon, at = nextMon * dayMs)
        assertTrue(p.deleteSpan(SpanKind.Week, mon))
        assertFalse(p.deleteSpan(SpanKind.Week, mon))
        assertNull(p.span(SpanKind.Week, mon))
        assertTrue(p.spans(SpanKind.Week).isEmpty())
        assertEquals(setOf(mon), p.removedSpans(SpanKind.Week))
        assertNull(p.dueWeek(nextMon, waitIfOwed, noSkip))
        // the next level was redone afterwards
        p.setDay(mon, p.dayInput(mon), listOf(NoteSignal(listOf(0), "Redone Monday")), nextMon * dayMs + 50, partial = false)
        assertNull(p.dueWeek(nextMon, waitIfOwed, noSkip))
        val back = pool(p.data())
        assertNull(back.dueWeek(nextMon, waitIfOwed, noSkip))
        assertEquals(setOf(mon), back.removedSpans(SpanKind.Week))
        // a week digest that was never made has nothing to delete
        assertFalse(p.deleteSpan(SpanKind.Week, nextMon))
        // the user asks for it again
        week(p, mon, at = nextMon * dayMs + 60, partial = true)
        assertTrue(p.removedSpans(SpanKind.Week).isEmpty())
        assertEquals(listOf("Wk:Redone Monday"), p.span(SpanKind.Week, mon)!!.lines.map { it.text })
    }

    // a deleted week counts as absent for the month digest: the month digest does not wait for it, does not use it as input, is not redone because of it; a deleted month digest is no longer made automatically either
    @Test fun aDeletedWeekIsInvisibleToItsMonthAndADeletedMonthStaysDeleted() {
        val p = pool()
        twoWeeksAndAMonth(p)
        assertTrue(p.deleteSpan(SpanKind.Week, nextMon))
        assertEquals(listOf("Mo:Wk:Week one chat matter", "Mo:Wk:Week one mail matter"), p.span(SpanKind.Month, oct)!!.lines.map { it.text })
        assertNull(p.dueMonth(nov, waitIfOwed, noSkip))
        assertEquals(listOf(mon, mon), p.spanInput(SpanKind.Month, oct, withPartial = true).map { it.from })
        // when the month digest is not made yet: the deleted week does not keep it waiting
        val q = pool()
        dayWith(q, mon, "Week one matter")
        dayWith(q, nextMon, "Week two matter")
        week(q, mon, at = nextMon * dayMs)
        week(q, nextMon, at = (nextMon + 7) * dayMs)
        q.deleteSpan(SpanKind.Week, nextMon)
        assertEquals(oct, q.dueMonth(nov, waitIfOwed, noSkip))
        assertEquals(listOf("Wk:Week one matter"), q.spanInput(SpanKind.Month, oct, withPartial = false).map { it.line.text })
        // the only week in a month was deleted: this month has nothing to do, and is not recorded as "done, nothing there"
        val r = pool()
        dayWith(r, mon, "Week one matter")
        week(r, mon, at = nextMon * dayMs)
        r.deleteSpan(SpanKind.Week, mon)
        assertNull(r.dueMonth(nov, noWait, noSkip))
        assertTrue(r.spanInput(SpanKind.Month, oct, withPartial = true).isEmpty())
        // when a month digest is deleted: it is not made automatically even if one of its weeks is redone later; saved and read back it is still so
        assertTrue(p.deleteSpan(SpanKind.Month, oct))
        assertEquals(setOf(oct), p.removedSpans(SpanKind.Month))
        week(p, mon, at = nov * dayMs + 5)
        assertNull(p.dueMonth(nov, noWait, noSkip))
        assertNull(pool(p.data()).dueMonth(nov, noWait, noSkip))
        assertTrue(p.spans(SpanKind.Month).isEmpty())
    }

    // today's day digest was deleted: this week's and this month's "so far" are wanted without making it again along the way; the mark is kept as long as that level, and cleared together when everything is cleared
    @Test fun deletedMarkersDoNotDragTodayBackAndExpireWithTheirLevel() {
        val p = pool()
        dayWith(p, mon, "Today's matter", partial = true)
        p.deleteDay(mon)
        notes(p, mon, "Later one", madeAt = mon * dayMs + 23 * 3_600_000L + 5)
        assertFalse(p.todayStale(mon))
        assertTrue(p.dayRemoved(mon))
        assertTrue(p.expire(mon + LearnTuning.DAYS_KEEP + 1))
        assertFalse(p.dayRemoved(mon))
        val q = pool()
        dayWith(q, mon, "Monday matter")
        week(q, mon, at = nextMon * dayMs)
        q.deleteSpan(SpanKind.Week, mon)
        q.deleteDay(mon)
        assertTrue(q.clear())
        assertTrue(q.removedSpans(SpanKind.Week).isEmpty() && !q.dayRemoved(mon))
    }


    // the brief of week and month digests: recorded; when the day (week) it is grounded on is deleted, or an app is cleared, the one that had lines removed is cleared too
    @Test fun spanBriefsAreStoredAndClearedWithTheLinesTheyDescribed() {
        fun fresh() = pool().also { p ->
            dayWith(p, mon, "Monday matter")
            dayWith(p, mon + 1, "Tuesday matter", pkg = "com.mail")
            val w = p.spanInput(SpanKind.Week, mon, withPartial = false)
            p.setSpan(SpanKind.Week, mon, w, w.indices.map { NoteSignal(listOf(it), "Wk:" + w[it].line.text) }, (mon + 7) * dayMs, partial = false, brief = "Two matters this week")
            val m = p.spanInput(SpanKind.Month, oct, withPartial = true)
            p.setSpan(SpanKind.Month, oct, m, m.indices.map { NoteSignal(listOf(it), "Mo:" + m[it].line.text) }, (mon + 8) * dayMs, partial = true, brief = "Two matters this month")
        }
        fresh().let { p ->
            assertEquals("Two matters this week", p.span(SpanKind.Week, mon)!!.brief)
            assertEquals("Two matters this month", p.span(SpanKind.Month, oct)!!.brief)
            assertEquals("Two matters this week", pool(p.data()).span(SpanKind.Week, mon)!!.brief)
        }
        // a day digest is deleted: the lines in the week and month grounded on it are removed, and the brief is cleared
        fresh().let { p ->
            assertTrue(p.deleteDay(mon))
            assertEquals(listOf("Wk:Tuesday matter"), p.span(SpanKind.Week, mon)!!.lines.map { it.text })
            assertEquals("", p.span(SpanKind.Week, mon)!!.brief)
            assertEquals("", p.span(SpanKind.Month, oct)!!.brief)
        }
        // a week digest is deleted: the lines in the month digest grounded on it are removed, and the brief is cleared
        fresh().let { p ->
            assertTrue(p.deleteSpan(SpanKind.Week, mon))
            assertEquals("", p.span(SpanKind.Month, oct)!!.brief)
        }
        // clearing an app
        fresh().let { p ->
            assertTrue(p.removePackages { it != "com.mail" })
            assertEquals("", p.span(SpanKind.Week, mon)!!.brief)
            assertEquals("", p.span(SpanKind.Month, oct)!!.brief)
        }
        // delete a segment-digest line: the week and month briefs that cover that day are cleared, even if no line is removed because of it (when the segment digest has expired and the lines no longer record it)
        fresh().let { p ->
            val extra = notes(p, mon + 2, "A line not in the day digest").single()
            assertTrue(p.delete(extra.id))
            assertEquals(2, p.span(SpanKind.Week, mon)!!.lines.size)
            assertEquals("", p.span(SpanKind.Week, mon)!!.brief)
            assertEquals("", p.span(SpanKind.Month, oct)!!.brief)
        }
        // fewer lines accepted than given: not kept
        fresh().let { p ->
            val w = p.spanInput(SpanKind.Week, mon, withPartial = false)
            p.setSpan(SpanKind.Week, mon, w, listOf(NoteSignal(listOf(0), "Only one line"), NoteSignal(listOf(9), "No grounds")), (mon + 9) * dayMs, partial = false, brief = "Two matters")
            assertEquals("", p.span(SpanKind.Week, mon)!!.brief)
        }
    }
}

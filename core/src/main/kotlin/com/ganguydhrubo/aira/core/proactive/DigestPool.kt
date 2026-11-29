package com.ganguydhrubo.aira.core.proactive

import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.Serializable

/**
 * One segment digest sentence (level 1): which app, which day (epoch day of the local date, taken from the newest segment among the notifications it relies on), from what time to what time the notifications it relies on were posted,
 * how many segments; [title] is the conversation name the segments share (only when all are the same, taken from the notification itself, not given by the model); [text] is the sentence the model wrote (validated, masked).
 * Original notification text is not stored.
 */
@Serializable
data class DigestNote(
    val id: String,
    val packageName: String,
    val day: Long,
    val fromMs: Long,
    val toMs: Long,
    val count: Int,
    val title: String? = null,
    val text: String,
    /** When this sentence was written: a sentence written after the day digest was made (last night's notification received only after unlock) makes that day's digest be redone. */
    val madeAtMs: Long = 0,
)

/**
 * One sentence in a day, week or month digest, together with where it came from (recorded all the way down; delete anything below and this sentence goes with it):
 * [notes] are the ids of the segment digests it relies on (only those still present: once a segment digest expires and is deleted it is struck from here), [apps] are the apps those sentences came from,
 * [days] are the days of the daily digests it relies on (only for week and month digest sentences), [weeks] are the weeks of the week digests it relies on (only for month digest sentences).
 */
@Serializable
data class DigestLine(
    val text: String,
    val notes: List<String> = emptyList(),
    val apps: List<String> = emptyList(),
    val days: List<Long> = emptyList(),
    val weeks: List<Long> = emptyList(),
)

/** Week digest (level 3), month digest (level 4). */
enum class SpanKind { Week, Month }

/**
 * The digest of a week or a month. [start] is the Monday of that week, the first of that month (epoch day of the local date).
 * [partial] true means the "so far" one the user asked for while it was not over, and a complete one will be redone once it is over; [inputCount] is how many sentences went in when it was made.
 * [leftOut]: the next level had too many sentences to fit in one request, and this many did not go in — this one was not written from all of them, and that must be said when giving it to tasks or to the user.
 */
@Serializable
data class SpanDigest(
    val start: Long, val madeAtMs: Long, val lines: List<DigestLine>, val partial: Boolean = false, val inputCount: Int = 0,
    val leftOut: Int = 0,
    /** The one-line overview of this digest (given by the model together with the sentences, see [DayDigest.brief]); empty when none. */
    val brief: String = "",
    /** Which apps' sentences the overview was written from (see [DayDigest.briefApps]). */
    val briefApps: List<String> = emptyList(),
    /** The user deleted this week's (month's) digest: only a marker, remembering "do not make it automatically again". See [DigestPool.deleteSpan]. */
    val removed: Boolean = false,
)

/** One sentence put into a week or month digest request: [from] is the day of the daily digest it came from (for week digests) or the week of the week digest (for month digests). */
class SpanInput(val from: Long, val line: DigestLine)

/**
 * The daily digest of one day (level 2). [partial] true means the "so far" one the user asked for while the day was not over, and a complete one will be redone once it is over;
 * [noteCount] is how many segment digests were put into the request when it was made. [leftOut]: this day had too many sentences to fit in one request, and this many did not go in —
 * this one was not written from all of the day ("complete" only says the day is over), and that must be said when giving it to tasks or to the user; the week and month digests use it next and so carry this gap.
 */
@Serializable
data class DayDigest(
    val day: Long, val madeAtMs: Long, val lines: List<DigestLine>, val partial: Boolean = false, val noteCount: Int = 0,
    val leftOut: Int = 0,
    /**
     * The one-line overview of this digest: given by the model together with the sentences, for the index on the page, not for tasks. It speaks of all sentences in this one, not pointing to any one of them,
     * so as long as any sentence in this one is removed (what it relied on was deleted, some app was cleared), the overview is cleared together — if kept, the deleted matter would still be in the overview;
     * when a segment digest, a day's (a week's) digest is deleted or an app is cleared, the overviews of all digests covering that day are cleared too (see [DigestPool.clearBriefs]).
     * Empty when none (the model gave none, it was invalid, or it was cleared).
     */
    val brief: String = "",
    /**
     * Which apps' sentences the overview was written from: the apps of all sentences sent to the model, not only the few that were stored. Used when an app is cleared —
     * the apps recorded on stored sentences are not enough: the model may have written more, and among the ones not stored it may have mentioned this app and the overview followed; segment digests are kept only a few days,
     * so afterwards there is no way to look up which apps that day had. Empty when there is no overview.
     */
    val briefApps: List<String> = emptyList(),
    /** The user deleted this day's daily digest: only a marker (no sentences), remembering "do not make it automatically again". See [DigestPool.deleteDay]. */
    val removed: Boolean = false,
)

/** What the day digest looks like when stored. */
@Serializable
data class DigestData(
    val version: Int = 1,
    val notes: List<DigestNote> = emptyList(),
    val days: List<DayDigest> = emptyList(),
    val weeks: List<SpanDigest> = emptyList(),
    val months: List<SpanDigest> = emptyList(),
)

/**
 * What the day digest accumulates: pure logic, not thread-safe (used on the serial coroutine of ProactiveRuntime).
 * Segment digest sentences (level 1) are only added, never rewritten, kept for [LearnTuning.NOTES_KEEP_DAYS] days;
 * the daily digest (level 2) is one per day, kept for [LearnTuning.DAYS_KEEP] days; the week digest (level 3) one per week, kept for [LearnTuning.WEEKS_KEEP_DAYS] days;
 * the month digest (level 4) one per month, kept for [LearnTuning.MONTHS_KEEP_DAYS] days. When one level is done the next one's are not deleted: they can still be looked up when checking.
 *
 * Each level takes only the next level's sentences as input (week uses the daily digests, month uses the week digests), and only after that period is over; when the next level was redone later, the one above is redone too.
 * A week is Monday to Sunday; a week counts into the month in which it ends (Sunday).
 *
 * Deletion propagates upward: when a segment digest, a day's daily digest, a week's week digest is deleted, or an app is cleared, the sentences relying on it in all levels above are removed too
 * (a merged sentence still carries what it said). Deletion by expiry does not propagate: the level above exists to be kept longer than the one below.
 *
 * Deleted means not made automatically again: after the user deletes the digest of a day, a week or a month, a "deleted" marker (no sentences) stays there, and whether it was still owed,
 * new sentences came, or the next level was redone, it is not made automatically again; only when the user asks for "so far" once more is it made again (the marker then goes away).
 * The marker is treated as absent by everyone: readers ([days], [day], [spans], [span]) do not see it, and the level above does not take it as input or redo because of it.
 * The marker is kept as long as the digest of that level; it is cleared together when everything is cleared.
 */
class DigestPool(data: DigestData = DigestData(), private val newId: () -> String = { "d" + UUID.randomUUID().toString().replace("-", "").take(12) }) {
    private val notes = ArrayList<DigestNote>(data.notes)
    private val days = LinkedHashMap<Long, DayDigest>().apply { data.days.forEach { put(it.day, it) } }
    private val weeks = LinkedHashMap<Long, SpanDigest>().apply { data.weeks.forEach { put(it.start, it) } }
    private val months = LinkedHashMap<Long, SpanDigest>().apply { data.months.forEach { put(it.start, it) } }

    fun data(): DigestData = DigestData(
        notes = notes.toList(), days = days.values.sortedBy { it.day },
        weeks = weeks.values.sortedBy { it.start }, months = months.values.sortedBy { it.start },
    )

    /** The daily digests of each day, newest first (ones the user deleted do not count). */
    fun days(): List<DayDigest> = days.values.filter { !it.removed }.sortedByDescending { it.day }

    fun day(day: Long): DayDigest? = days[day]?.takeIf { !it.removed }

    /** Which days had their daily digest deleted by the user (the page must say clearly "deleted, will not be made automatically again"). */
    fun removedDays(): Set<Long> = days.values.filter { it.removed }.mapTo(HashSet()) { it.day }

    /** Whether this day's daily digest was deleted by the user (not made automatically again). */
    fun dayRemoved(day: Long): Boolean = days[day]?.removed == true

    /** Which week (month) digests were deleted by the user (the page must say clearly "deleted, will not be made automatically again"). */
    fun removedSpans(kind: SpanKind): Set<Long> = store(kind).values.filter { it.removed }.mapTo(HashSet()) { it.start }

    /**
     * Which day to make a daily digest for: the earliest of the days before [today] that have segment digests and are accepted by [settled], as long as it has no complete daily digest yet,
     * or after the complete one was made new sentences were written for that day (the digest of yesterday was made first at unlock, and last night's notifications came in only afterwards: it must be redone, otherwise those sentences are in no digest).
     * [settled] says whether all notifications of that day have had segment digests made (if some have not, wait, otherwise a half day would be summarised). Null when none.
     */
    fun dueDay(today: Long, settled: (Long) -> Boolean): Long? = notes.asSequence().map { it.day }.distinct().sorted()
        .firstOrNull { it < today && needsDigest(it) && settled(it) }

    private fun needsDigest(day: Long): Boolean {
        val d = days[day] ?: return true
        // Deleted by the user: not made automatically again
        if (d.removed) return false
        return d.partial || notes.any { it.day == day && it.madeAtMs > d.madeAtMs }
    }

    /**
     * The sentences of one day sent to level 2: in time order, oldest to newest, at most [LearnTuning.DAY_NOTES_MAX]. When there are more, the apps take turns, and each app keeps its newer ones first:
     * so that a talkative app does not push out the whole day of the other apps (if only the last sentences were taken, the morning would vanish entirely). The ones not put in are counted by [setDay].
     */
    fun dayInput(day: Long): List<DigestNote> {
        val all = notes(day)
        if (all.size <= LearnTuning.DAY_NOTES_MAX) return all
        val byApp = all.groupBy { it.packageName }.values.map { it.asReversed() }
        val picked = HashSet<String>()
        var round = 0
        while (picked.size < LearnTuning.DAY_NOTES_MAX && byApp.any { round < it.size }) {
            for (app in byApp) {
                if (picked.size >= LearnTuning.DAY_NOTES_MAX) break
                app.getOrNull(round)?.let { picked += it.id }
            }
            round++
        }
        return all.filter { it.id in picked }
    }

    /**
     * Records the daily digest of one day, replacing the earlier one for that day. [input] are the sentences that were sent (indexes match [NoteSignal.entries]).
     * Recorded even with no sentences at all (the day was done, nothing worth saying).
     */
    fun setDay(day: Long, input: List<DigestNote>, lines: List<NoteSignal>, nowMs: Long, partial: Boolean, brief: String? = null) {
        val alive = notes.mapTo(HashSet()) { it.id }
        val out = lines.mapNotNull { l ->
            val cited = l.entries.distinct().filter { it in input.indices }.map { input[it] }
            // Some sentence relied on has gone (the app was cleared while the request was in flight): drop the whole sentence. Just striking it out of the basis is not enough,
            // the text of the sentence still carries that app's matter
            if (cited.isEmpty() || l.text.isBlank() || cited.any { it.id !in alive }) null
            else DigestLine(l.text, cited.map { it.id }, cited.map { it.packageName }.distinct())
        }
        // The making time is not earlier than the time the last sentence it relies on was written: otherwise right after being made it would again have "new sentences"
        days[day] = DayDigest(
            day, maxOf(nowMs, input.maxOfOrNull { it.madeAtMs } ?: 0), out, partial, input.size,
            leftOut = (notes.count { it.day == day } - input.size).coerceAtLeast(0),
            // A sentence that was sent was deleted while the request was in flight: the overview was written from all of them and may be speaking of the deleted one — even if no stored sentence is missing
            // (the model wrote more, and among those not stored it cited it and the overview mentioned it too), do not keep it
            brief = if (input.all { it.id in alive }) kept(brief, out.size, lines.size) else "",
        ).let { d -> if (d.brief.isEmpty()) d else d.copy(briefApps = input.map { it.packageName }.distinct()) }
    }

    // ---- Week digest (level 3), month digest (level 4) ----

    private fun store(kind: SpanKind) = if (kind == SpanKind.Week) weeks else months

    /** The digests of each week (month), newest first (ones the user deleted do not count). */
    fun spans(kind: SpanKind): List<SpanDigest> = store(kind).values.filter { !it.removed }.sortedByDescending { it.start }

    fun span(kind: SpanKind, start: Long): SpanDigest? = store(kind)[start]?.takeIf { !it.removed }

    /** One of the next level: which day (week) it is for, when it was made, whether it is a "so far" one, the sentences in it, and how many it missed when it was made itself. */
    private class Lower(val key: Long, val madeAtMs: Long, val partial: Boolean, val lines: List<DigestLine>, val leftOut: Int)

    /**
     * The next level's digests for this week (month): the daily digests of the days in a week, the week digests (ending in this month) of the weeks in a month; oldest to newest.
     * Ones deleted by the user do not count: they are not input, not counted as "the next level done", and their time is not counted as "the next level was redone".
     */
    private fun lower(kind: SpanKind, start: Long): List<Lower> = when (kind) {
        SpanKind.Week -> days.values.filter { !it.removed && weekOf(it.day) == start }.sortedBy { it.day }.map { Lower(it.day, it.madeAtMs, it.partial, it.lines, it.leftOut) }
        SpanKind.Month -> weeks.values.filter { !it.removed && monthOfWeek(it.start) == start }.sortedBy { it.start }.map { Lower(it.start, it.madeAtMs, it.partial, it.lines, it.leftOut) }
    }

    /** When the complete next level was done (empty when there is not one): whether this level has one or needs redoing looks only at the complete ones. */
    private fun settledLower(kind: SpanKind, start: Long): List<Long> = lower(kind, start).filter { !it.partial }.map { it.madeAtMs }

    /** Whether this week (month) should be made (again): the next level has complete ones while this level has none, or only a "so far" one, or after it was made the next level was redone. */
    private fun needsSpan(kind: SpanKind, start: Long): Boolean {
        val made = settledLower(kind, start)
        if (made.isEmpty()) return false
        val d = store(kind)[start] ?: return true
        // Deleted by the user: not made automatically again
        if (d.removed) return false
        return d.partial || made.any { it > d.madeAtMs }
    }

    /** This day still owes a daily digest (has sentences but no complete digest, or after it was made new sentences came). */
    private fun dayOwed(day: Long): Boolean = notes.any { it.day == day } && needsDigest(day)

    /** This week still owes a week digest: it should be made (again), or it contains days that still owe a daily digest (once those are done, this week must be made). */
    private fun weekOwed(week: Long): Boolean = needsSpan(SpanKind.Week, week) || (week..week + 6).any(::dayOwed)

    /**
     * Which week to make a week digest for: the earliest of the weeks before the one containing [today] that should be made (again). For each day of this week [waitForDay] is asked first
     * (that day, whether it still owes a daily digest): if it says wait, this week is not made yet — owed ones wait until done, and ones tried several times without success are no longer waited for,
     * and ones with notifications not yet given segment digests also wait. [skip] says this week was tried several times without success and is not made this time. Null when none.
     */
    fun dueWeek(today: Long, waitForDay: (day: Long, owed: Boolean) -> Boolean, skip: (Long) -> Boolean): Long? {
        val thisWeek = weekOf(today)
        return days.keys.asSequence().map(::weekOf).distinct().sorted().firstOrNull { w ->
            w < thisWeek && needsSpan(SpanKind.Week, w) && !skip(w) && (w..w + 6).none { waitForDay(it, dayOwed(it)) }
        }
    }

    /**
     * Which month to make a month digest for: the earliest of the months before the one containing [today] that should be made (again). For each week of this month (ending in this month) [waitForWeek] is asked first
     * (that week, whether it still owes a week digest): if it says wait, this month is not made yet. [skip] says this month is not made this time. Null when none.
     */
    fun dueMonth(today: Long, waitForWeek: (week: Long, owed: Boolean) -> Boolean, skip: (Long) -> Boolean): Long? {
        val thisMonth = monthOf(today)
        // Weeks of this month that have something: those with a daily digest or with sentences
        val known = (days.keys.asSequence() + notes.asSequence().map { it.day }).map(::weekOf).distinct().toList()
        return weeks.keys.asSequence().map(::monthOfWeek).distinct().sorted().firstOrNull { m ->
            m < thisMonth && needsSpan(SpanKind.Month, m) && !skip(m) &&
                known.none { w -> monthOfWeek(w) == m && waitForWeek(w, weekOwed(w)) }
        }
    }

    /** Whether today's daily digest should be made (again) first before summarising upward: today has sentences but no daily digest, or after it was made new sentences came. */
    /**
     * Whether a "so far" daily digest for today should be made automatically (thresholds in the [LearnTuning.TODAY_AUTO_MIN_NOTES] group).
     * If today's was deleted by the user it is not made automatically again.
     */
    fun todayAutoDue(today: Long, nowMs: Long): Boolean {
        val d = days[today]
        if (d?.removed == true) return false
        if (d != null && nowMs - d.madeAtMs < LearnTuning.TODAY_AUTO_INTERVAL_MS) return false
        val fresh = notes.filter { it.day == today && (d == null || it.madeAtMs > d.madeAtMs) }
        if (fresh.size < LearnTuning.TODAY_AUTO_MIN_NOTES) return false
        return fresh.size >= LearnTuning.TODAY_AUTO_READY_NOTES || nowMs - fresh.minOf { it.madeAtMs } >= LearnTuning.TODAY_AUTO_WAIT_MS
    }

    fun todayStale(today: Long): Boolean {
        val d = days[today]
        // Today's was deleted by the user: they asked for this week's or this month's, do not make it again along the way
        if (d?.removed == true) return false
        return notes.any { it.day == today && (d == null || it.madeAtMs > d.madeAtMs) }
    }

    /**
     * Input sent to a week (month) digest: the next level's sentences, oldest to newest. When [withPartial] is false only the complete ones are taken (an automatic one does not take a half-done one as input).
     * The total characters do not exceed [LearnTuning.SPAN_INPUT_CHARS]: when over, the digests take turns, each keeping its earlier-ranked sentences (the next level is ordered by importance).
     */
    fun spanInput(kind: SpanKind, start: Long, withPartial: Boolean): List<SpanInput> {
        val groups = lower(kind, start).filter { withPartial || !it.partial }.map { it.key to it.lines.filter { l -> l.text.isNotBlank() } }
        val taken = IntArray(groups.size)
        var chars = 0
        var round = 0
        var full = false
        while (!full && groups.indices.any { round < groups[it].second.size }) {
            for (i in groups.indices) {
                val line = groups[i].second.getOrNull(round) ?: continue
                if (chars > 0 && chars + line.text.length > LearnTuning.SPAN_INPUT_CHARS) { full = true; break }
                taken[i] = round + 1
                chars += line.text.length
            }
            round++
        }
        return groups.flatMapIndexed { i, (from, lines) -> lines.take(taken[i]).map { SpanInput(from, it) } }
    }

    /**
     * Records the digest of one week (one month), replacing the earlier one. [input] are the sentences that were sent (indexes match [NoteSignal.entries]).
     * Recorded even with no sentences at all (it was done, nothing worth saying). Each sentence records its basis all the way down: which days (weeks), which segment digests, which apps.
     */
    fun setSpan(kind: SpanKind, start: Long, input: List<SpanInput>, lines: List<NoteSignal>, nowMs: Long, partial: Boolean, brief: String? = null) {
        val alive = notes.mapTo(HashSet()) { it.id }
        // Whether a sentence that was sent is still there: judged by text and app, not by comparing the whole record — when segment digests expire while the request is in flight, a few ids on the sentence are struck out, but the sentence itself did not change
        fun there(i: SpanInput): Boolean = when (kind) {
            SpanKind.Week -> days[i.from]?.lines
            SpanKind.Month -> weeks[i.from]?.lines
        }?.any { it.text == i.line.text && it.apps == i.line.apps } == true
        val out = lines.mapNotNull { l ->
            val cited = l.entries.distinct().filter { it in input.indices }.map { input[it] }
            // Some sentence relied on has gone (deleted while the request was in flight, its app was cleared): drop the whole sentence
            if (cited.isEmpty() || l.text.isBlank() || cited.any { !there(it) }) null
            else DigestLine(
                l.text,
                notes = cited.flatMap { it.line.notes }.distinct().filter { it in alive },
                apps = cited.flatMap { it.line.apps }.distinct(),
                days = if (kind == SpanKind.Week) cited.map { it.from }.distinct() else cited.flatMap { it.line.days }.distinct(),
                weeks = if (kind == SpanKind.Month) cited.map { it.from }.distinct() else emptyList(),
            )
        }
        // The making time is not earlier than the time any of the next level's digests was done: otherwise right after being made it would again be "the next level redone"
        val made = maxOf(nowMs, lower(kind, start).maxOfOrNull { it.madeAtMs } ?: 0)
        // How many sentences the next level has in total and how many went in: the difference is what did not fit. What the next level itself missed when it was made is counted too —
        // a week digest written from an incomplete daily digest likewise did not see all of that week
        val used = lower(kind, start).filter { partial || !it.partial }
        val available = used.sumOf { l -> l.lines.count { it.text.isNotBlank() } }
        store(kind)[start] = SpanDigest(
            start, made, out, partial, input.size,
            leftOut = (available - input.size).coerceAtLeast(0) + used.sumOf { it.leftOut },
            // Same as [setDay]: a sentence that was sent was gone while the request was in flight (that day's or that week's digest was deleted, its app was cleared), the overview is dropped
            brief = if (input.all(::there)) kept(brief, out.size, lines.size) else "",
        ).let { d -> if (d.brief.isEmpty()) d else d.copy(briefApps = input.flatMap { it.line.apps }.distinct()) }
    }

    /**
     * The user deletes the digest of a week (a month): a "deleted" marker is left in place and it is not made automatically again; when it is a week digest, the sentences in the month digest that relied on it are removed too.
     * Returns false when there is no such digest, or it was already deleted.
     */
    fun deleteSpan(kind: SpanKind, start: Long): Boolean {
        val d = store(kind)[start]?.takeIf { !it.removed } ?: return false
        store(kind)[start] = SpanDigest(start, d.madeAtMs, emptyList(), removed = true)
        if (kind == SpanKind.Week) {
            dropLines(fromDays = false) { start in it.weeks }
            // The month digest's overview is cleared together (the Monday of that day falls in this week, this month)
            clearBriefs(start, fromDay = false)
        }
        return true
    }

    /**
     * The matter of [day] was deleted: the overviews of that day, its week and its month are all cleared, whether or not any sentence was removed because of it.
     * An overview may mention the few sentences the model wrote beyond the limit and that were not stored ([NoteDrop.OverLimit]); such a sentence has no record to look up, so on deletion the overview can only be cleared together.
     * When [fromDay] is false only the week's and month's are cleared. Returns true if anything was cleared.
     */
    private fun clearBriefs(day: Long, fromDay: Boolean = true): Boolean {
        var changed = false
        if (fromDay) days[day]?.takeIf { it.brief.isNotEmpty() }?.let { days[day] = it.copy(brief = ""); changed = true }
        val week = weekOf(day)
        weeks[week]?.takeIf { it.brief.isNotEmpty() }?.let { weeks[week] = it.copy(brief = ""); changed = true }
        val month = monthOfWeek(week)
        months[month]?.takeIf { it.brief.isNotEmpty() }?.let { months[month] = it.copy(brief = ""); changed = true }
        return changed
    }

    /** The overview is kept only when none of the accepted sentences was lost and it is not the case that there were none at all (a sentence whose basis is gone while the request is in flight is dropped whole, see [setDay]). */
    private fun kept(brief: String?, stored: Int, given: Int): String = if (stored > 0 && stored == given) brief.orEmpty() else ""

    /**
     * Removes from the levels above the sentences matching [gone]: when [fromDays] is true starting from the daily digest, otherwise only the week and month. Returns true if anything was removed.
     * A digest that had a sentence removed has its overview cleared too (see [DayDigest.brief]).
     */
    private fun dropLines(fromDays: Boolean, gone: (DigestLine) -> Boolean): Boolean {
        var changed = false
        if (fromDays) for ((k, d) in days.entries.toList()) {
            val left = d.lines.filterNot(gone)
            if (left.size != d.lines.size) { days[k] = d.copy(lines = left, brief = ""); changed = true }
        }
        for (m in listOf(weeks, months)) for ((k, d) in m.entries.toList()) {
            val left = d.lines.filterNot(gone)
            if (left.size != d.lines.size) { m[k] = d.copy(lines = left, brief = ""); changed = true }
        }
        return changed
    }

    fun all(): List<DigestNote> = notes.toList()

    /** The sentences of one day, oldest to newest by the time of the notifications relied on. */
    fun notes(day: Long): List<DigestNote> = notes.filter { it.day == day }.sortedBy { it.fromMs }

    /**
     * Records a batch of segment digests. [entries] is the batch that was sent (indexes match [NoteSignal.entries]); the app is how we split batches, not from the model.
     * Returns how many sentences were newly recorded.
     */
    fun add(packageName: String, entries: List<NoticeEntry>, signals: List<NoteSignal>, zone: ZoneId, nowMs: Long = 0): Int {
        var added = 0
        for (s in signals) {
            val cited = s.entries.distinct().filter { it in entries.indices }.map { entries[it] }
            if (cited.isEmpty() || s.text.isBlank()) continue
            val from = cited.minOf { it.atMs }
            val to = cited.maxOf { it.atMs }
            val title = cited.map { it.title }.distinct().singleOrNull()?.takeIf(String::isNotBlank)
                ?.let { ContactIdentity.displayName(it) }
            var id = newId()
            while (notes.any { it.id == id }) id = newId()
            notes += DigestNote(id, packageName, TopicPool.dayOf(to, zone), from, to, cited.size, title, s.text, nowMs)
            added++
        }
        return added
    }

    /**
     * Removes what is outside the retention period ([today] is today's epoch day). Returns true if anything was removed. Expiry does not propagate upward: the sentences in the levels above are kept.
     *
     * The four levels use the same algorithm: an item is kept N days counted from the last day it covers, and removed on day N+1 — for sentences and daily digests the last day is that day,
     * for a week digest it is Sunday, for a month digest the last day of that month. (Counting a month digest from the start of the month would delete it almost a month earlier than the other three levels.)
     */
    fun expire(today: Long): Boolean {
        val a = notes.removeAll { it.day < today - LearnTuning.NOTES_KEEP_DAYS }
        val b = days.keys.removeAll { it < today - LearnTuning.DAYS_KEEP }
        val c = weeks.keys.removeAll { it + 6 < today - LearnTuning.WEEKS_KEEP_DAYS }
        val d = months.keys.removeAll { lastDayOfMonth(it) < today - LearnTuning.MONTHS_KEEP_DAYS }
        // Segment digests deleted by expiry are struck out of the basis of the sentences at every level: they can no longer be deleted individually, and keeping their ids only wastes space
        if (a) forgetDeadNotes()
        return a || b || c || d
    }

    /** The last day (epoch day) of the month starting at [monthStart]. */
    private fun lastDayOfMonth(monthStart: Long): Long = java.time.LocalDate.ofEpochDay(monthStart).plusMonths(1).toEpochDay() - 1

    private fun forgetDeadNotes() {
        val alive = notes.mapTo(HashSet()) { it.id }
        fun trim(lines: List<DigestLine>): List<DigestLine>? =
            if (lines.none { l -> l.notes.any { it !in alive } }) null else lines.map { l -> l.copy(notes = l.notes.filter { it in alive }) }
        for ((k, d) in days.entries.toList()) trim(d.lines)?.let { days[k] = d.copy(lines = it) }
        for (m in listOf(weeks, months)) for ((k, d) in m.entries.toList()) trim(d.lines)?.let { m[k] = d.copy(lines = it) }
    }

    /** An app no longer summarised: its segment digests are removed; the sentences in the day, week and month digests that relied on it are removed too (even if they also relied on other apps). Returns true if anything changed. */
    fun removePackages(keep: (String) -> Boolean): Boolean {
        // The days it has sentences on: even if no stored sentence relied on it, the overview is cleared (see [clearBriefs])
        val touched = notes.filter { !keep(it.packageName) }.mapTo(HashSet()) { it.day }
        val a = notes.removeAll { !keep(it.packageName) }
        val b = dropLines(fromDays = true) { line -> !line.apps.all(keep) }
        var c = false
        for (day in touched) if (clearBriefs(day)) c = true
        // Days whose segment digests have already expired cannot be looked up: judged by the sources the overview recorded itself. Overviews with no recorded sources (stored before this field was added)
        // cannot say whom they were written from, and are cleared together when an app is cleared
        fun stale(brief: String, apps: List<String>) = brief.isNotEmpty() && (apps.isEmpty() || !apps.all(keep))
        for ((k, d) in days.entries.toList()) if (stale(d.brief, d.briefApps)) { days[k] = d.copy(brief = "", briefApps = emptyList()); c = true }
        for (m in listOf(weeks, months)) for ((k, d) in m.entries.toList()) {
            if (stale(d.brief, d.briefApps)) { m[k] = d.copy(brief = "", briefApps = emptyList()); c = true }
        }
        return a || b || c
    }

    /**
     * The user deletes the daily digest of one day: a "deleted" marker is left in place and it is not made automatically again (even if notifications of that day are received later);
     * the sentences in week and month digests that relied on this day are removed too. Returns false when there is no such digest, or it was already deleted.
     */
    fun deleteDay(day: Long): Boolean {
        val d = days[day]?.takeIf { !it.removed } ?: return false
        days[day] = DayDigest(day, d.madeAtMs, emptyList(), removed = true)
        dropLines(fromDays = false) { day in it.days }
        clearBriefs(day, fromDay = false)
        return true
    }

    /**
     * The user deletes one segment digest sentence. The sentences in the day, week and month digests that relied on it are removed too: a merged sentence still carries what it said, and deleting only this one would be the same as not deleting.
     * Returns true if anything changed.
     */
    fun delete(id: String): Boolean {
        val day = notes.firstOrNull { it.id == id }?.day ?: return false
        notes.removeAll { it.id == id }
        dropLines(fromDays = true) { id in it.notes }
        clearBriefs(day)
        return true
    }

    fun clear(): Boolean {
        if (notes.isEmpty() && days.isEmpty() && weeks.isEmpty() && months.isEmpty()) return false
        notes.clear()
        days.clear()
        weeks.clear()
        months.clear()
        return true
    }

    companion object {
        /** The Monday of the week containing this day (epoch day; 1970-01-01 was a Thursday). */
        fun weekOf(day: Long): Long = day - Math.floorMod(day + 3, 7L)

        /** The first of the month containing this day (epoch day). */
        fun monthOf(day: Long): Long = java.time.LocalDate.ofEpochDay(day).withDayOfMonth(1).toEpochDay()

        /** Which month this week (given as its Monday) counts into: the month in which it ends (Sunday). */
        fun monthOfWeek(week: Long): Long = monthOf(week + 6)

        /**
         * Which days the month digest of this month (given as the first) actually covers: from the Monday of its first week to the Sunday of its last week.
         * So the start of the month may carry the last few days of the previous month, and the last few days of the month (whose week ends in the next month) count to the next month.
         */
        fun monthCover(month: Long): LongRange {
            val next = java.time.LocalDate.ofEpochDay(month).plusMonths(1).toEpochDay()
            val lastWeek = weekOf(next - 1).let { if (it + 6 < next) it else it - 7 }
            return weekOf(month)..lastWeek + 6
        }
    }
}

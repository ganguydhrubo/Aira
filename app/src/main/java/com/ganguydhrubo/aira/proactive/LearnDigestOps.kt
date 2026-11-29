package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.core.proactive.DigestData
import com.ganguydhrubo.aira.core.proactive.DigestPool
import com.ganguydhrubo.aira.core.proactive.LearnTuning
import com.ganguydhrubo.aira.core.proactive.ProactiveCall
import com.ganguydhrubo.aira.core.proactive.NoticeDay
import com.ganguydhrubo.aira.core.proactive.LearnLevel
import com.ganguydhrubo.aira.core.proactive.SourceTier
import com.ganguydhrubo.aira.core.proactive.DigestLevel
import com.ganguydhrubo.aira.core.proactive.DigestLine
import com.ganguydhrubo.aira.core.proactive.DigestView
import com.ganguydhrubo.aira.core.proactive.DigestViewLine
import com.ganguydhrubo.aira.core.proactive.DigestsView
import com.ganguydhrubo.aira.core.proactive.NoticeSpan
import com.ganguydhrubo.aira.core.proactive.SpanKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.MARK_ALL
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.MARK_NOTE
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.MARK_DAY
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.MARK_WEEK
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.MARK_MONTH
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.AUTO_SPANS_MAX

// Learning: reading, writing, deleting and triggering the daily/weekly/monthly digests
/**
 * For tasks reading the stored digests ([NoticeSource.digests]): digests of each day (week, month), newest first; each gives only sentences whose source apps all have a sufficient tier,
 * and a digest with no such sentence is not listed. Same conditions as [notices]; null when the stored data cannot be read. Called on the serial coroutine.
 */
internal fun LearnRunner.digests(which: DigestLevel, level: LearnLevel, tier: (String) -> SourceTier): DigestsView? {
    if (!on() || suspended() || !digest() || level.intoTasks.isEmpty()) return null
    val ok: (String) -> Boolean = { eligible(it) && tier(it) in level.intoTasks }
    val pool = freshDigest() ?: return null
    var withheld = 0
    fun view(start: Long, end: Long, madeAtMs: Long, partial: Boolean, lines: List<DigestLine>, leftOut: Int): DigestView? {
        val (given, rest) = lines.filter { it.apps.isNotEmpty() }.partition { it.apps.all(ok) }
        withheld += rest.size
        return if (given.isEmpty()) null else DigestView(start, end, madeAtMs, partial, given.map { DigestViewLine(it.text, it.apps) }, leftOut)
    }
    val out = when (which) {
        DigestLevel.Day -> pool.days().mapNotNull { view(it.day, it.day, it.madeAtMs, it.partial, it.lines, it.leftOut) }
        DigestLevel.Week -> pool.spans(SpanKind.Week).mapNotNull { view(it.start, it.start + 6, it.madeAtMs, it.partial, it.lines, it.leftOut) }
        DigestLevel.Month -> pool.spans(SpanKind.Month).mapNotNull {
            val cover = DigestPool.monthCover(it.start)
            view(cover.first, cover.last, it.madeAtMs, it.partial, it.lines, it.leftOut)
        }
    }
    return DigestsView(out, withheld)
}

/**
 * Before using digests (giving them to tasks, choosing which to make): remove those past retention, and save if any were removed.
 * Expiry does not rely on a timer (no work while the screen is off); whoever reads cleans first -- otherwise expired digests would still be brought into tasks without the "What Aira knows" page being opened.
 */
internal fun LearnRunner.freshDigest(): DigestPool? = loadedDigest()?.also { if (it.expire(dayOf(clock()))) saveDigest(it) }

/** Reads once if not yet read; null when it cannot be read (keystore briefly unavailable, IO), retried next time, never overwrite the file with an empty one. */
internal fun LearnRunner.loadedDigest(): DigestPool? {
    digestPool?.let { return it }
    return try {
        DigestPool(digestStore.load()).also {
            digestPool = it
            notesFlow.value = it.all()
            daysFlow.value = it.days()
            weeksFlow.value = it.spans(SpanKind.Week)
            monthsFlow.value = it.spans(SpanKind.Month)
            removedFlow.value = removedOf(it)
            removedDaysFlow.value = it.removedDays()
            // Remembered deletions not yet on disk (unreadable then, or deleted but not saved): redo them now. Cross them off only once saved (see saveDigest)
            val pending = purges.digestPurges
            if (pending.isNotEmpty()) {
                applyDigestPurges(it, pending)
                digestPurgesApplied = digestPurgesApplied + pending
                saveDigest(it)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("learn digest unavailable: ${e.javaClass.simpleName}")
        null
    }
}

/** Returns true when saved. */
internal fun LearnRunner.saveDigest(pool: DigestPool): Boolean {
    notesFlow.value = pool.all()
    daysFlow.value = pool.days()
    weeksFlow.value = pool.spans(SpanKind.Week)
    monthsFlow.value = pool.spans(SpanKind.Month)
    removedFlow.value = removedOf(pool)
    removedDaysFlow.value = pool.removedDays()
    return try {
        digestStore.save(pool.data())
        digestUnsaved = false
        // The deletions done were saved: no longer remembered, so they are not repeated later and do not also delete what was collected after them
        if (digestPurgesApplied.isNotEmpty()) {
            purges.digestPurges = purges.digestPurges - digestPurgesApplied
            digestPurgesApplied = emptySet()
        }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("learn digest save failed: ${e.javaClass.simpleName}")
        digestUnsaved = true
        false
    }
}

/** The in-memory digests go back to how they were at [data] (the page follows). Remembered deletions are unaffected: they are already applied in [data] and stay remembered until saved. */
internal fun LearnRunner.restoreDigest(data: DigestData) {
    val pool = DigestPool(data)
    digestPool = pool
    notesFlow.value = pool.all()
    daysFlow.value = pool.days()
    weeksFlow.value = pool.spans(SpanKind.Week)
    monthsFlow.value = pool.spans(SpanKind.Month)
    removedFlow.value = removedOf(pool)
    removedDaysFlow.value = pool.removedDays()
}

internal fun LearnRunner.removedOf(pool: DigestPool): Set<Pair<SpanKind, Long>> =
    SpanKind.entries.flatMapTo(HashSet()) { kind -> pool.removedSpans(kind).map { kind to it } }

/** The user deletes one sentence. */
internal fun LearnRunner.deleteNote(id: String) = digestRemove(setOf(MARK_NOTE + id))

/** Delete everything: the in-memory data and the file (also when it cannot be read). */
internal fun LearnRunner.dropDigest() {
    if (notesApp != null || dayInFlight != null || spanInFlight != null) stopRequest()
    digestPool = null
    digestUnsaved = false
    todayWanted = false
    weekWanted = false
    monthWanted = false
    dayTries.clear()
    partialTries.clear()
    spanTries.clear()
    if (notesFlow.value.isNotEmpty()) notesFlow.value = emptyList()
    if (daysFlow.value.isNotEmpty()) daysFlow.value = emptyList()
    if (weeksFlow.value.isNotEmpty()) weeksFlow.value = emptyList()
    if (monthsFlow.value.isNotEmpty()) monthsFlow.value = emptyList()
    if (removedFlow.value.isNotEmpty()) removedFlow.value = emptySet()
    if (removedDaysFlow.value.isNotEmpty()) removedDaysFlow.value = emptySet()
    // Same as dropJournal: once deleted there is nothing left to redo; one that cannot be deleted is remembered as a "clear all", and cleared accordingly once readable
    digestPurgesApplied = emptySet()
    purges.digestPurges = if (wipe("digest") { digestStore.wipe() }) emptySet() else setOf(MARK_ALL)
}

/** Topic gone: events and contacts no longer point to it. */
internal fun LearnRunner.topicsGone(ids: Set<String>) {
    if (ids.isEmpty()) return
    buffer.forgetTopics(ids)
    val c = contactPool ?: loadedContacts() ?: return
    if (c.forgetTopics(ids)) saveContacts(c)
}

/**
 * Which day's daily digest to make now (level 2): the user just asked for "today so far" (only if today has sentences); otherwise the earliest day before today that has sentences, has no complete digest yet,
 * and whose notifications all had their segment digests done; if none, check whether to auto-make a "so far" one for today ([DigestPool.todayAutoDue]).
 * Not retried once [LearnTuning.DAY_TRIES_MAX] attempts in this process have failed. Null if none.
 */
internal fun LearnRunner.dayToDigest(now: Long): Pair<Long, Boolean>? {
    if (!digest()) {
        // "Daily message digest" is off: the data stays, the retention period still counts. Anything already read is still cleaned; the file is not read just to clean it
        // (nobody can get these digests then -- tasks do not get them, and the page cleans on open)
        digestPool?.let { if (it.expire(dayOf(now))) saveDigest(it) }
        return null
    }
    // Every time we check for digests to make, first remove the expired: stored digests are deleted on schedule, not dependent on someone opening the page or a task reading them
    val pool = freshDigest() ?: return null
    val today = dayOf(now)
    if (todayWanted) {
        if (pool.dayInput(today).isNotEmpty()) return today to true
        todayWanted = false
    }
    val j = journal
    pool.dueDay(today) { d ->
        (dayTries[d] ?: 0) < LearnTuning.DAY_TRIES_MAX && (j == null || !j.hasPending(startOf(d), startOf(d + 1), eligible))
    }?.let { return it to false }
    // Today's does not wait for the user to tap: when enough sentences are collected and enough time has passed since the last one, a "so far" one is made automatically
    if ((partialTries[today] ?: 0) < LearnTuning.DAY_TRIES_MAX && pool.todayAutoDue(today, now)) return today to true
    return null
}

internal fun LearnRunner.startOf(day: Long): Long = java.time.LocalDate.ofEpochDay(day).atStartOfDay(zone()).toInstant().toEpochMilli()

/** The user tapped "Digest today so far": if today has segment digests, make one (marked as so far); the complete one is redone after the day ends. */
internal fun LearnRunner.digestToday() {
    if (!on() || suspended() || !digest()) return
    todayWanted = true
    // The user is looking at this page: one that stopped after a failure is no longer held back
    holdUntilMs = 0L
    if (host != null) evaluate()
}

/** The user deletes the daily digest of a day. */
internal fun LearnRunner.deleteDay(day: Long) {
    loadedDigest() ?: return
    if (dayInFlight == day) stopRequest()
    if (day == dayOf(clock())) todayWanted = false
    digestRemove(setOf(MARK_DAY + day))
}

/**
 * Level 2 of the daily message digest: combine the segment digests of each app for [day] into one. Only level-1 sentences go into the request, never raw notification text.
 * Consent, model creation and the pause after failure are the same as for other batches.
 */
internal fun LearnRunner.sendDay(scope: CoroutineScope, day: Long, partial: Boolean) {
    val pool = loadedDigest() ?: return publish(LearnStatus.StoreUnavailable)
    if (consent() == null) return publish(LearnStatus.NeedsConsent)
    val input = pool.dayInput(day)
    if (input.isEmpty()) return publish(LearnStatus.Idle)
    sendRollup(
        scope, "day digest", ProactiveCall.Day, pool,
        begin = {
            dayInFlight = day
            if (partial) todayWanted = false
        },
        request = { model, lang, z -> NoticeDay(model, lang).digest(input, z, appLabel) },
        apply = {
            // Sentences of apps cleared midway: sentences that relied on them are dropped whole by setDay
            pool.setDay(day, input, it.lines, clock(), partial, it.brief)
            "${input.size} notes, ${pool.day(day)?.lines?.size ?: 0} lines, partial=$partial, brief=${pool.day(day)?.brief?.isNotEmpty() == true}"
        },
        tried = { (if (partial) partialTries else dayTries).let { it[day] = (it[day] ?: 0) + 1 } },
    )
}

/**
 * Which week and which month digest to make now (levels 3 and 4): the user just asked for "this week (month) so far" (only if there is something to digest); otherwise the earliest week that has finished,
 * whose lower level is all done and which has no complete digest yet; if no week is due, check months. If the lower level has no sentence at all, the model is not asked; it is simply marked done.
 * Not retried once [LearnTuning.SPAN_TRIES_MAX] attempts in this process have failed. Null if none.
 */
internal fun LearnRunner.spanToDigest(now: Long): Triple<SpanKind, Long, Boolean>? {
    if (!digest()) return null
    val pool = loadedDigest() ?: return null
    val today = dayOf(now)
    val j = journal
    fun given(kind: SpanKind, start: Long) = (spanTries[kind to start] ?: 0) >= LearnTuning.SPAN_TRIES_MAX
    // Automatic: only complete lower-level digests are used as input; if that period has no sentence at all it is simply recorded (the level above need not wait for it)
    fun auto(kind: SpanKind, due: () -> Long?): Long? {
        repeat(AUTO_SPANS_MAX) {
            val start = due() ?: return null
            if (pool.spanInput(kind, start, withPartial = false).isNotEmpty()) return start
            pool.setSpan(kind, start, emptyList(), emptyList(), now, partial = false)
            saveDigest(pool)
            log("${kind.name.lowercase()} digest: nothing to merge, recorded empty")
        }
        return null
    }
    if (weekWanted) {
        val week = DigestPool.weekOf(today)
        if (pool.spanInput(SpanKind.Week, week, withPartial = true).isNotEmpty()) return Triple(SpanKind.Week, week, true)
        weekWanted = false
    }
    auto(SpanKind.Week) {
        pool.dueWeek(
            today,
            // A day still owing its daily digest is waited for (unless it already failed several times); notifications without a segment digest are waited for too
            waitForDay = { d, owed ->
                (owed && (dayTries[d] ?: 0) < LearnTuning.DAY_TRIES_MAX) || (j != null && j.hasPending(startOf(d), startOf(d + 1), eligible))
            },
            skip = { given(SpanKind.Week, it) },
        )
    }?.let { return Triple(SpanKind.Week, it, false) }
    if (monthWanted) {
        val month = DigestPool.monthOf(today)
        if (pool.spanInput(SpanKind.Month, month, withPartial = true).isNotEmpty()) return Triple(SpanKind.Month, month, true)
        monthWanted = false
    }
    auto(SpanKind.Month) {
        pool.dueMonth(today, waitForWeek = { w, owed -> owed && !given(SpanKind.Week, w) }, skip = { given(SpanKind.Month, it) })
    }?.let { return Triple(SpanKind.Month, it, false) }
    return null
}

/**
 * The user tapped "Digest this week so far": if this week has daily digests, make one (marked as so far); the complete one is redone after the week ends.
 * If new sentences arrived today, first redo today's so-far daily digest, then this week's.
 */
internal fun LearnRunner.digestWeek() {
    if (!on() || suspended() || !digest()) return
    if (loadedDigest()?.todayStale(dayOf(clock())) == true) todayWanted = true
    weekWanted = true
    holdUntilMs = 0L
    if (host != null) evaluate()
}

/**
 * The user tapped "Digest this month so far": first make today's and this week's (if it counts in this month) so-far ones, then this month's.
 * If the user deleted this week's digest it is not remade as a side effect (they asked for the month's, not that); same for today's (see [DigestPool.todayStale]).
 */
internal fun LearnRunner.digestMonth() {
    if (!on() || suspended() || !digest()) return
    val today = dayOf(clock())
    val pool = loadedDigest()
    if (pool?.todayStale(today) == true) todayWanted = true
    val week = DigestPool.weekOf(today)
    if (DigestPool.monthOfWeek(week) == DigestPool.monthOf(today) && pool?.removedSpans(SpanKind.Week)?.contains(week) != true) weekWanted = true
    monthWanted = true
    holdUntilMs = 0L
    if (host != null) evaluate()
}

/** The user deletes the digest of a week (month). */
internal fun LearnRunner.deleteSpan(kind: SpanKind, start: Long) {
    loadedDigest() ?: return
    if (spanInFlight == kind to start) stopRequest()
    // "Digest so far" tapped but not yet made: if deleted, it is not made
    val today = dayOf(clock())
    if (kind == SpanKind.Week && start == DigestPool.weekOf(today)) weekWanted = false
    if (kind == SpanKind.Month && start == DigestPool.monthOf(today)) monthWanted = false
    digestRemove(setOf((if (kind == SpanKind.Week) MARK_WEEK else MARK_MONTH) + start))
}

/**
 * Levels 3 and 4 of the daily message digest: combine the daily digests of this week (the weekly digests of this month) into one. Only next-lower-level sentences go into the request.
 * [partial] true means the user asked for "so far": the not-yet-finished lower-level one is included as well.
 */
internal fun LearnRunner.sendSpan(scope: CoroutineScope, kind: SpanKind, start: Long, partial: Boolean) {
    val pool = loadedDigest() ?: return publish(LearnStatus.StoreUnavailable)
    if (consent() == null) return publish(LearnStatus.NeedsConsent)
    val input = pool.spanInput(kind, start, withPartial = partial)
    if (input.isEmpty()) return publish(LearnStatus.Idle)
    val name = "${kind.name.lowercase()} digest"
    sendRollup(
        scope, name, ProactiveCall.Span, pool,
        begin = {
            spanInFlight = kind to start
            if (partial) { if (kind == SpanKind.Week) weekWanted = false else monthWanted = false }
        },
        request = { model, lang, _ -> NoticeSpan(model, lang).digest(kind, start, input, appLabel) },
        apply = {
            // Sentences deleted or whose apps were cleared midway: sentences that relied on them are dropped whole by setSpan
            pool.setSpan(kind, start, input, it.lines, clock(), partial, it.brief)
            "${input.size} lines in, ${pool.span(kind, start)?.lines?.size ?: 0} lines, partial=$partial, brief=${pool.span(kind, start)?.brief?.isNotEmpty() == true}"
        },
        tried = { spanTries[kind to start] = (spanTries[kind to start] ?: 0) + 1 },
    )
}

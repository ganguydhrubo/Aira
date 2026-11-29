package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.core.proactive.ContactPool
import com.ganguydhrubo.aira.core.proactive.ContactType
import com.ganguydhrubo.aira.core.proactive.DigestNote
import com.ganguydhrubo.aira.core.proactive.DigestPool
import com.ganguydhrubo.aira.core.proactive.LearnTuning
import com.ganguydhrubo.aira.core.proactive.NoticeJournal
import com.ganguydhrubo.aira.core.proactive.LearnLevel
import com.ganguydhrubo.aira.core.proactive.ObservedContext
import com.ganguydhrubo.aira.core.proactive.SourceTier
import com.ganguydhrubo.aira.core.proactive.NoticeView
import com.ganguydhrubo.aira.core.proactive.SpanKind
import java.time.Instant
import kotlinx.coroutines.CancellationException
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.MARK_ALL
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.LIVE_WINDOW_MS
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.OBSERVED_TOPICS
import com.ganguydhrubo.aira.proactive.LearnRunner.Companion.OBSERVED_PEOPLE

// Learning: reading and writing the notification journal and the observed raw data
/** Reads once if not yet read (no file means start recording from now); null when it cannot be read (keystore briefly unavailable, IO), retried next time, and nothing is recorded or saved meanwhile. */
internal fun LearnRunner.loadedJournal(): NoticeJournal? {
    journal?.let { return it }
    return try {
        NoticeJournal(journalStore.load(), clock = clock).also {
            journal = it
            // Remembered per-app deletions not yet on disk (unreadable then, or deleted but not saved): redo them now, cross off only once saved (see saveJournal)
            val pending = purges.journalPurges
            if (pending.isNotEmpty()) {
                it.removePackages { p -> MARK_ALL !in pending && p !in pending }
                // Remembered state shows (see dropLive): only that stretch is removed -- normal notifications on the same key afterwards are untouched
                for (w in pending) keyIn(w)?.let { (keyId, since) -> it.removeKey(keyId, since, since + LIVE_WINDOW_MS) }
                journalPurgesApplied = journalPurgesApplied + pending
            }
            // Expired entries existed when reading: already removed in memory but still in the file -- save right away (saving refreshes the counts on the page)
            if (it.expiredOnLoad || pending.isNotEmpty()) saveJournal() else publish(status)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("learn journal unavailable: ${e.javaClass.simpleName}")
        null
    }
}

/** Delete the expired, and save if anything changed or anything is unsaved. Does nothing when "Daily message digest" is off or the journal has not been used yet. */
internal fun LearnRunner.tendJournal() {
    if (!on() || !digest()) return
    val j = loadedJournal() ?: return
    if (j.expire() || journalUnsaved > 0) saveJournal()
}

internal fun LearnRunner.saveJournal() {
    val j = journal ?: return
    j.expire()
    try {
        journalStore.save(j.data())
        journalUnsaved = 0
        // The per-app deletions done were saved: no longer remembered, so that if this app is allowed again later, notes recorded after them are not deleted too
        if (journalPurgesApplied.isNotEmpty()) {
            purges.journalPurges = purges.journalPurges - journalPurgesApplied
            journalPurgesApplied = emptySet()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("learn journal save failed: ${e.javaClass.simpleName}")
        // Something remembered is still unsaved: save it at the next tidy-up (otherwise the entries removed on expiry would have no later change to carry them to disk)
        if (journalUnsaved == 0) journalUnsaved = 1
    }
    publish(status)
}

/** Delete everything: the in-memory data and the file (also when it cannot be read). The batch of segment digests in flight is cancelled. */
internal fun LearnRunner.dropJournal() {
    if (notesApp != null) stopRequest()
    val had = journal?.size ?: 0
    journal = null
    journalUnsaved = 0
    // Everything deleted, nothing left to redo. One that cannot be deleted (the file still has the old data, the in-memory copy is already gone, and the next read brings it back):
    // remember a "clear all", and clear accordingly once readable
    journalPurgesApplied = emptySet()
    if (wipe("journal") { journalStore.wipe() }) {
        if (purges.journalPurges.isNotEmpty()) purges.journalPurges = emptySet()
    } else if (purges.journalPurges != setOf(MARK_ALL)) {
        purges.journalPurges = setOf(MARK_ALL)
    }
    if (had > 0) publish(status)
}

/**
 * Remove these apps' entries from the raw notification text. Same approach as [digestRemove]: record in [purges] when deleted and then save, cross off only once saved ([saveJournal]);
 * ones that cannot be read now are remembered and redone once readable ([loadedJournal]). Without remembering, an unreadable attempt would be the same as not deleting, and if the delete was not saved and the process died
 * the file would still hold the old data -- if the app were allowed again later, its old raw text from the last two days could be read and digested.
 * Do not delete the whole journal just because it is unreadable: [forgetApps] brings the whole ineligible list on every list change, and a briefly unavailable keystore would delete all collected raw text.
 */
internal fun LearnRunner.journalRemove(packages: Set<String>) {
    if (packages.isEmpty()) return
    val j = loadedJournal()
    if (j == null) {
        if (!purges.journalPurges.containsAll(packages)) purges.journalPurges = purges.journalPurges + packages
        return
    }
    if (j.removePackages { it !in packages }) {
        if (!purges.journalPurges.containsAll(packages)) purges.journalPurges = purges.journalPurges + packages
        journalPurgesApplied = journalPurgesApplied + packages
        saveJournal()
    } else if (packages.any { it in purges.journalPurges }) {
        saveJournal()
    }
}

/**
 * The "from notifications" section to bring into this task (see [ObservedContext]): choose by aggressiveness [level] and each app's source tier [tier] those that qualify,
 * arrange them into one section, limit its length. Null when digest is off, at the most conservative level, or nothing qualifies. No model call; called on the serial coroutine.
 *
 * Qualifying: apps whose source tier is in [LearnLevel.intoTasks] and are still being digested --
 * - sentences of today (so far) and yesterday from daily digests: brought only if all the apps behind a sentence qualify;
 * - topics: count only days confirmed by qualifying apps, reaching [LearnLevel.topicDays] days;
 * - contacts: established ones.
 * Sensitive topics and contacts are brought only when "sensitive inference" is on.
 */
internal fun LearnRunner.observed(level: LearnLevel, tier: (String) -> SourceTier): String? {
    if (!on() || suspended() || level.intoTasks.isEmpty()) return null
    val ok: (String) -> Boolean = { eligible(it) && tier(it) in level.intoTasks }
    val now = clock()
    val today = dayOf(now)
    val digests = if (digest()) freshDigest() else null
    fun linesOf(day: Long): List<String> =
        digests?.day(day)?.lines.orEmpty().filter { it.apps.isNotEmpty() && it.apps.all(ok) }.map { it.text }
    val allowSensitive = sensitive()
    // Ones that should fade (retention below FORGET_BELOW) are not brought: they only really leave the pool at the next tidy-up, and tidy-up only runs when a new digest is accepted
    // or the content page is opened -- with no new digest for a long time and the page never opened, topics and contacts that should long be forgotten are still in the pool.
    // This only skips them; it does not change the pool or save to disk on the task path. Contacts whose relation the user set are not faded (same as ContactPool.maintain)
    val topics = loadedPool()?.all().orEmpty()
        .filter { (allowSensitive || !it.sensitive) && it.retention(now) >= LearnTuning.FORGET_BELOW && ObservedContext.qualifiedTopic(it, level, ok) }
        .sortedByDescending { it.score(now) }.take(OBSERVED_TOPICS)
    val people = loadedContacts()?.all().orEmpty()
        .filter { ok(it.packageName) && it.established && (allowSensitive || !it.sensitive) }
        .filter { it.userSet || it.retention(now) >= LearnTuning.FORGET_BELOW }
        .sortedByDescending { it.score(now) }.take(OBSERVED_PEOPLE)
        .map { ObservedContext.Person(it.name, it.type == ContactType.Group, it.relation, it.userSet) }
    val asOf = digests?.day(today)?.let { java.time.Instant.ofEpochMilli(it.madeAtMs).atZone(zone()).toLocalTime() }
        ?.let { "%02d:%02d".format(java.util.Locale.ENGLISH, it.hour, it.minute) }
    // The week and month that just finished: bring only the complete one (a "so far" one is not taken as last week or last month)
    fun earlier(kind: SpanKind, key: Long, days: LongRange): ObservedContext.Earlier? =
        digests?.span(kind, key)?.takeIf { !it.partial }?.lines.orEmpty()
            .filter { it.apps.isNotEmpty() && it.apps.all(ok) }.map { it.text }
            .takeIf { it.isNotEmpty() }?.let { ObservedContext.Earlier(days.first, days.last, it, digests?.span(kind, key)?.leftOut ?: 0) }
    val lastWeek = DigestPool.weekOf(today) - 7
    val lastMonth = DigestPool.monthOf(DigestPool.monthOf(today) - 1)
    return ObservedContext.render(
        linesOf(today), linesOf(today - 1), topics, people, asOf,
        lastWeek = earlier(SpanKind.Week, lastWeek, lastWeek..lastWeek + 6),
        // A monthly digest covers the weeks that ended in that month: the title states the days it actually covers
        lastMonth = earlier(SpanKind.Month, lastMonth, DigestPool.monthCover(lastMonth)),
        // Whether the daily digests of those two days had sentences that did not fit: if so, say so in the title
        todayLeftOut = digests?.day(today)?.leftOut ?: 0,
        yesterdayLeftOut = digests?.day(today - 1)?.leftOut ?: 0,
    )
}

/**
 * For tasks reading notifications ([NoticeSource]): raw notification text and segment digests of apps with a qualifying source tier, between [fromMs] and [toMs].
 * Null when digest or "Daily message digest" is off, at the most conservative level, or the journal cannot be read. Called on the serial coroutine.
 */
internal fun LearnRunner.notices(fromMs: Long, toMs: Long, level: LearnLevel, tier: (String) -> SourceTier): NoticeView? {
    if (!on() || suspended() || !digest() || level.intoTasks.isEmpty()) return null
    val ok: (String) -> Boolean = { eligible(it) && tier(it) in level.intoTasks }
    val j = loadedJournal() ?: return null
    // Delete the expired first: the reader should not see what is past retention
    if (j.expire()) saveJournal()
    // When the digest data cannot be read, it must not be passed on as "no sentences": the raw text is still given, with a note that sentences cannot be read right now
    val pool = freshDigest()
    val notes = pool?.all().orEmpty()
        .filter { ok(it.packageName) && it.toMs in fromMs until toMs }.sortedBy { it.fromMs }
    val (given, rest) = j.between(fromMs, toMs).partition { ok(it.packageName) }
    // Number of apps not given because their tier does not qualify (only the count): the reader can say "some apps' were not looked at" instead of "nothing else today"
    val withheld = rest.filter { eligible(it.packageName) }.mapTo(HashSet()) { it.packageName }.size
    return NoticeView(j.completeSinceMs, given, notes, withheld, notesUnavailable = pool == null)
}

/**
 * For the page: [note] which notifications this segment-digest sentence was written from (see [NoticeJournal.around]; shown to the user themselves, source tier not considered).
 * Expired ones are deleted first, then given. Called on the serial coroutine.
 */
internal fun LearnRunner.rawFor(note: DigestNote): RawNotices {
    if (!on() || !digest()) return RawNotices.Off
    if (suspended()) return RawNotices.Unavailable
    val j = loadedJournal() ?: return RawNotices.Unavailable
    if (j.expire()) saveJournal()
    return RawNotices.Found(j.around(note.packageName, note.title, note.fromMs, note.toMs))
}

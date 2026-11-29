package com.ganguydhrubo.aira.proactive

import android.service.notification.NotificationListenerService
import com.ganguydhrubo.aira.core.proactive.ContactPool
import com.ganguydhrubo.aira.core.proactive.ContactPoolData
import com.ganguydhrubo.aira.core.proactive.DayDigest
import com.ganguydhrubo.aira.core.proactive.DigestData
import com.ganguydhrubo.aira.core.proactive.DigestNote
import com.ganguydhrubo.aira.core.proactive.DigestPool
import com.ganguydhrubo.aira.core.proactive.LearnBuffer
import com.ganguydhrubo.aira.core.proactive.LearnOutcome
import com.ganguydhrubo.aira.core.proactive.LearnTuning
import com.ganguydhrubo.aira.core.proactive.NoticeJournal
import com.ganguydhrubo.aira.core.proactive.NoticeJournalData
import com.ganguydhrubo.aira.core.proactive.SpanDigest
import com.ganguydhrubo.aira.core.proactive.SpanKind
import com.ganguydhrubo.aira.core.proactive.NoticeMessage
import com.ganguydhrubo.aira.core.proactive.NoticeRecord
import com.ganguydhrubo.aira.core.proactive.ObservedTopic
import com.ganguydhrubo.aira.core.proactive.TopicPool
import com.ganguydhrubo.aira.core.proactive.TriageConsent
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Scheduling for "learn from notifications"; like [TriageRunner] it runs on the serial coroutine of [ProactiveRuntime] and is alive only while watching ([watch]).
 *
 * Power saving: no timers, no polling. It looks only when something happens ([evaluate]): the buffer changed (one more accepted), the lock state changed,
 * [TriageHooks.busy] changed, or the switch/consent/budget/not-learned apps changed ([poke]). "The oldest one is over 30 minutes old" is also only checked at those moments.
 * A request in flight is cancelled when the screen locks; that batch stays pending.
 * One batch at a time, a batch holds one app and at most 12 items. After a batch fails to digest (one failure is recorded) it pauses before the next batch, and the more consecutive failures the longer the pause
 * ([LearnTuning.FAILURE_HOLD_MS]): otherwise when the model has a problem, the due apps would be sent batch after batch and fail. After the time is up it also waits for the next event before looking.
 * The batch itself: if the model returned an error, timed out, or the reply could not be parsed, it is dropped and not retried (digesting is only collecting statistics anyway); if it never reached the model at all (the model is only on the home network,
 * the person is out, and so on) it is kept and sent when connectable. Budget used up: stop quietly, events stay, nothing more sent that day (recomputed only when the budget changes).
 * The log ([log]) records only categories and counts, not notification text or topic names.
 *
 * Contacts and relations ride in the same request (when contacts can be read, the request says they may be given), no separate request. When applying the result, the identity is computed from this batch of events (while titles are still there),
 * then linked to the topics; after that the titles and bodies are cleared as before.
 *
 * Switches and what is stored: [on] is the master switch, [digest] is "Daily message digest". Turning either off only means no more accepting and no more sending, and the raw notification text is deleted;
 * what was already digested (topics, contacts, segment-digest sentences, digests of every level) stays, for the user to delete or to expire. So the clear, delete and expiry paths
 * also run while the switches are off; do not assume "off means nothing is stored".
 */
internal class LearnRunner(
    internal val hooks: TriageHooks,
    internal val on: () -> Boolean,
    internal val consent: () -> TriageConsent?,
    internal val budgetLimit: () -> Long,
    internal val language: () -> String,
    /**
     * Whether this app may be digested now: ticked and not set to "do not learn from it". Used only to decide whether to accept and send;
     * not to delete stored data (when the list cannot be read every app is "ineligible", and that is not the user's doing) -- deleting is done by name through [forgetApps].
     */
    internal val eligible: (String) -> Boolean,
    /**
     * "App access" unreadable: we do not know which apps are off limits, so everything is stopped -- no accepting, no sending, nothing brought into tasks; nothing collected is deleted,
     * and work continues once readable. (Not folded into [on] and [eligible]: when those are false, raw text is deleted and pending events cleared.)
     */
    internal val suspended: () -> Boolean = { false },
    /** The request slot shared with triage (one background request at a time); if not given, it has its own. */
    internal val slot: RequestSlot = RequestSlot(),
    /** Whether "sensitive inference" is on (default off). */
    internal val sensitive: () -> Boolean,
    internal val store: TopicPoolStore,
    internal val contactStore: ContactPoolStore = NoContacts,
    internal val purges: LearnPurges = MemoryPurges(),
    /** Whether "Daily message digest" is on (default off): only when on is raw notification text recorded in the journal and saved to disk. */
    internal val digest: () -> Boolean = { false },
    internal val journalStore: NoticeJournalStore = NoJournal,
    internal val digestStore: DigestStore = NoDigest,
    /** App names (read from the system by package name): used in the daily digest input so the model can say "in Gmail". */
    internal val appLabel: (String) -> String = { it },
    internal val clock: () -> Long = System::currentTimeMillis,
    internal val zone: () -> ZoneId = ZoneId::systemDefault,
    internal val log: (String) -> Unit = {},
) {
    internal val buffer = LearnBuffer()
    internal var pool: TopicPool? = null
    internal var contactPool: ContactPool? = null
    internal val feed = HashMap<String, LearnFeed>()
    internal var lastDistilledAtMs: Long? = null
    internal var budgetOutDay: Long? = null
    /** How many batches in a row failed to digest, and until when we pause because of that (see [held]). */
    internal var failures = 0
    internal var holdUntilMs = 0L
    /** Deletions already done in memory but not yet saved (see [purge]): crossed off the remembered list at the moment they are saved. */
    internal var topicPurgesApplied: Set<String> = emptySet()
    /** Ids of the topics in the file (noted on reading and each time saved): ones only in memory (just digested, not yet saved) are not in it. */
    internal var savedTopics: Set<String> = emptySet()
    internal var contactPurgesApplied: Set<String> = emptySet()
    internal var digestPurgesApplied: Set<String> = emptySet()
    internal var journalPurgesApplied: Set<String> = emptySet()
    /**
     * The digest data was not saved last time: what is in memory is newer than the file. Save it before sending more segment, daily, weekly or monthly requests,
     * and if it still cannot be saved, send nothing -- the result could not be kept, and sending would only waste a model call.
     */
    internal var digestUnsaved = false
    /** Notification journal: read on first use ([loadedJournal]); [journalUnsaved] is the number of changes not yet on disk. */
    internal var journal: NoticeJournal? = null
    internal var journalUnsaved = 0
    /** Sentences collected by segment digests: read on first use ([loadedDigest]). */
    internal var digestPool: DigestPool? = null
    /** Which app the segment-digest batch in flight belongs to (null when none); shares [inFlight] with the topic-learning batch, one at a time. */
    internal var notesApp: String? = null
    /** Which day the daily digest being made belongs to (null when none); also holds [inFlight]. */
    internal var dayInFlight: Long? = null
    /** The user tapped "Digest today so far" and it is not done yet. */
    internal var todayWanted = false
    /** How many times the daily digest of each day has been tried in this process (so we do not keep trying when the reply is always unparseable). */
    internal val dayTries = HashMap<Long, Int>()
    /**
     * How many times the "so far" one (auto-made or user-tapped) has failed in this process, counted separately: it must not be counted in [dayTries] --
     * otherwise if today's automatic attempts all fail to parse, tomorrow we would not even try the complete one for today, and later days would wait behind it.
     */
    internal val partialTries = HashMap<Long, Int>()
    internal val daysFlow = MutableStateFlow<List<DayDigest>>(emptyList())
    /** Daily digests of each day, newest first. */
    val digestDays: StateFlow<List<DayDigest>> = daysFlow.asStateFlow()
    /** Which week (month) the weekly (monthly) digest being made belongs to (null when none); also holds [inFlight]. */
    internal var spanInFlight: Pair<SpanKind, Long>? = null
    /** The user tapped "Digest this week (month) so far" and it is not done yet. */
    internal var weekWanted = false
    internal var monthWanted = false
    /** How many times the digests of each week and month have been tried in this process. */
    internal val spanTries = HashMap<Pair<SpanKind, Long>, Int>()
    internal val weeksFlow = MutableStateFlow<List<SpanDigest>>(emptyList())
    internal val monthsFlow = MutableStateFlow<List<SpanDigest>>(emptyList())
    /** Weekly digests and monthly digests, newest first. */
    val digestWeeks: StateFlow<List<SpanDigest>> = weeksFlow.asStateFlow()
    val digestMonths: StateFlow<List<SpanDigest>> = monthsFlow.asStateFlow()
    internal val removedFlow = MutableStateFlow<Set<Pair<SpanKind, Long>>>(emptySet())
    /** Weekly (monthly) digests the user deleted and which are no longer made automatically. */
    val digestRemoved: StateFlow<Set<Pair<SpanKind, Long>>> = removedFlow.asStateFlow()
    internal val removedDaysFlow = MutableStateFlow<Set<Long>>(emptySet())
    /** Days (epoch days) whose daily digest the user deleted: not made automatically again, and the page has to say so. */
    val digestRemovedDays: StateFlow<Set<Long>> = removedDaysFlow.asStateFlow()
    internal val topicsBlockedFlow = MutableStateFlow(0)
    /** How many topics are "no longer recorded" after the user deleted them. */
    val topicsBlocked: StateFlow<Int> = topicsBlockedFlow.asStateFlow()
    internal val notesFlow = MutableStateFlow<List<DigestNote>>(emptyList())
    /** Collected segment digests (empty when "Daily message digest" is off and not yet read). */
    val digestNotes: StateFlow<List<DigestNote>> = notesFlow.asStateFlow()
    internal var status = LearnStatus.Off

    internal val mutable = MutableStateFlow(LearnState())
    val state: StateFlow<LearnState> = mutable.asStateFlow()
    internal val topicsFlow = MutableStateFlow<List<ObservedTopic>>(emptyList())
    /** The topic pool as it is now; empty before the page is opened ([open]) or when it cannot be read. */
    val topics: StateFlow<List<ObservedTopic>> = topicsFlow.asStateFlow()
    internal val contactsFlow = MutableStateFlow(ContactsView())
    /** The contacts as they are now; empty before the page is opened or when they cannot be read. */
    val contactsView: StateFlow<ContactsView> = contactsFlow.asStateFlow()

    internal var host: CoroutineScope? = null
    internal var readLocked: () -> Boolean = { true }
    internal var inFlight: Job? = null

    internal val requestActive: Boolean get() = inFlight?.isActive == true

    suspend fun watch(locked: StateFlow<Boolean>, readLocked: () -> Boolean) {
        var mine: CoroutineScope? = null
        try {
            coroutineScope {
                mine = this
                inFlight?.cancel()
                inFlight = null
                slot.release(this@LearnRunner)
                slot.listen(this@LearnRunner) { evaluate() }
                // Also clear the "whose request is in flight" left by the last watch: if kept, another request sent this time would be taken as theirs and wrongly cancelled
                notesApp = null
                dayInFlight = null
                spanInFlight = null
                buffer.abort()
                host = this
                this@LearnRunner.readLocked = readLocked
                launch { buffer.state.collect { evaluate() } }
                launch { locked.collect { evaluate() } }
                // The notification journal has no timer: on every lock and unlock, delete the expired and save the unsaved (the process is mostly reclaimed by the system after the screen locks)
                launch { locked.collect { tendJournal() } }
                launch { hooks.busy.collect { evaluate() } }
                awaitCancellation()
            }
        } finally {
            if (host === mine) {
                host = null
                inFlight = null
                notesApp = null
                dayInFlight = null
                spanInFlight = null
                // No longer watching (full exit): save what is unsaved in the journal
                if (on() && digest()) saveJournal()
                buffer.abort()
                publish(if (on()) LearnStatus.Paused else LearnStatus.Off)
                slot.unlisten(this)
                slot.release(this)
                slot.wakeOthers(this)
            }
        }
    }

    /**
     * The inbox accepted one (cleaned, filtered, deduplicated). Not accepted when the master switch is off or this app is not learned; also not accepted when the user has not yet consented to sending notifications to the model --
     * without consent nothing is collected for digesting, and the raw text is not written to disk (the master switch is on but no model is configured, waiting for the user to confirm).
     * If consent was given and only the provider or model changed and is waiting for reconfirmation, still accept: continue digesting after confirmation.
     */
    fun capture(record: NoticeRecord, newMessages: List<NoticeMessage> = emptyList()) {
        if (!on() || suspended() || consent() == null || !eligible(record.packageName)) return
        // The notification journal accepts only what digesting accepts, and "Daily message digest" must be on
        if (digest()) record(record)
        if (buffer.capture(record, newMessages)) bump(record.packageName) { it.copy(captured = it.captured + 1) }
    }

    /**
     * This notification key is really a repeatedly resent status display (navigation announcements and the like, see [LiveUpdates]): the not-yet-digested items accepted from [sinceMs] on (this stretch of resends)
     * are removed, and so are those in the raw notification text. Earlier ones on the same key are untouched -- many apps share one notification key for all their pushes.
     */
    fun dropLive(key: String, packageName: String, sinceMs: Long) {
        // The in-flight request may contain these: the batch writing a segment digest for this app, or the topic-learning batch holding events of this key from this stretch.
        // Cancel (as when clearing an app): otherwise when the reply comes back, the sentences written from them and the topics derived would still be saved.
        // After cancelling, the topic-learning batch goes back to pending and they are removed below too (otherwise another cancel such as a screen lock would send them again); the rest are sent again as usual
        val stopped = notesApp == packageName || buffer.sending().any { it.key == key && it.postedAtMs >= sinceMs }
        if (stopped) stopRequest()
        buffer.forgetKey(key, sinceMs)
        if (on() && digest()) {
            // In the raw notification text: remember it first, as with deleting by app (see [LearnPurges.journalPurges]). Ones unreadable now, or removed but not saved,
            // are redone once readable -- otherwise they still count as not digested, and the next segment digest would send them to the model
            val keyId = com.ganguydhrubo.aira.core.proactive.NoticeDedup.idOf(key)
            val mark = MARK_KEY + keyId + KEY_SINCE + sinceMs
            val j = loadedJournal()
            if (j == null) {
                purges.journalPurges = purges.journalPurges + mark
            } else if (j.removeKey(keyId, sinceMs, sinceMs + LIVE_WINDOW_MS)) {
                purges.journalPurges = purges.journalPurges + mark
                journalPurgesApplied = journalPurgesApplied + mark
                saveJournal()
            }
        }
        if (stopped && host != null) evaluate()
    }

    /** The remembered "removal of this notification key for this stretch": key hash, since when; null if it is not such a marker or is malformed. */
    internal fun keyIn(mark: String): Pair<String, Long>? {
        if (!mark.startsWith(MARK_KEY)) return null
        val parts = mark.removePrefix(MARK_KEY).split(KEY_SINCE)
        val since = parts.getOrNull(1)?.toLongOrNull()
        return if (parts.size == 2 && parts[0].isNotEmpty() && since != null) parts[0] to since else null
    }

    /** Record into the notification journal; save once when [JOURNAL_FLUSH_EVERY] unsaved segments have piled up (if the process dies between two saves, at most this many segments are lost, or those since the last screen lock). */
    internal fun record(record: NoticeRecord) {
        val j = loadedJournal() ?: return
        val added = j.add(record)
        if (added == 0) return
        journalUnsaved += added
        if (journalUnsaved >= JOURNAL_FLUSH_EVERY) saveJournal() else publish(status)
    }

    /** The system says this notification was removed: record opened or swiped away; "clear all" says nothing. Ones already digested are added to the topic they were attributed to. */
    fun removed(key: String, reason: Int) {
        val outcome = outcomeOf(reason)
        val late = buffer.outcome(key, outcome)
        if (late.isEmpty()) return
        val p = loadedPool() ?: return
        if (p.addOutcome(late, outcome, allowSensitive = sensitive())) save(p)
    }

    /**
     * These apps are no longer digested (the user unticked them, set them to "low", or disabled them in "App access"): their stored raw notification text and segment-digest sentences,
     * and the sentences in each digest level that relied on them, are removed; topics and contacts stay (use "clear what came from it" to delete). Also done when the master switch is off.
     * Delete by name, not "everything not eligible now": when the list of readable apps cannot be read, no app is eligible, and that would delete everything collected.
     * If the digest data cannot be read at that moment, note it and redo once readable. Must be called on the serial coroutine.
     */
    fun forgetApps(packages: Set<String>) {
        if (packages.isNotEmpty()) {
            if (on() && digest()) journalRemove(packages)
            // The daily (weekly, monthly) digest being made may contain sentences of the app just removed: cancel it and redo with what remains
            digestRemove(packages, stopRequests = true)
        }
        poke()
    }

    /** Switches, consent, budget or not-learned apps changed: events of apps no longer accepted are removed, in-flight requests that should stop are stopped, and we look again. Must be called on the serial coroutine. */
    fun poke() {
        val sending = buffer.sending().firstOrNull()?.packageName
        if (sending != null && (!on() || !eligible(sending))) stopRequest()
        notesApp?.let { if (!on() || !digest() || !eligible(it)) stopRequest() }
        if ((dayInFlight != null || spanInFlight != null) && (!on() || !digest())) stopRequest()
        buffer.purge(eligible)
        // Raw notification text: deleted whole when the master switch or "Daily message digest" is turned off. Sentences already digested and digests of each level do not go with the switch;
        // when an app is no longer digested, what is stored for it is removed by name through forgetApps; here nothing is deleted by eligibility
        if (!on() || !digest()) dropJournal()
        if (host != null) evaluate() else publish(if (on()) LearnStatus.Paused else LearnStatus.Off)
    }

    fun budgetChanged() {
        budgetOutDay = null
        poke()
    }

    /**
     * Turn the proactive feature off: requests cancelled; unprocessed events, raw notification text and counts are cleared. What was already digested (topics, contacts, sentences, digests of every level) is untouched,
     * for the user to delete.
     */
    fun clear() {
        stopRequest()
        buffer.clear()
        dropJournal()
        todayWanted = false
        weekWanted = false
        monthWanted = false
        feed.clear()
        lastDistilledAtMs = null
        failures = 0
        holdUntilMs = 0L
        publish(if (on()) LearnStatus.Paused else LearnStatus.Off)
    }

    // ---- Actions on the page (called on the serial coroutine) ----

    /**
     * When the page opens: read the topic pool and contacts and tidy them (drop the faded, remove links to topics that no longer exist); save if anything changed.
     * One that stopped after a failure is no longer held back (the user is looking at this page, most likely after changing settings and wanting to see the result): if something is due, try once more, and on another failure keep lengthening as usual.
     */
    fun open() {
        holdUntilMs = 0L
        val p = loadedPool()
        if (p != null) {
            val dropped = p.maintain(clock())
            if (dropped.isNotEmpty()) {
                buffer.forgetTopics(dropped)
                save(p)
            } else {
                topicsFlow.value = p.all()
        topicsBlockedFlow.value = p.blockedCount
            }
        }
        loadedContacts()?.let { c -> if (c.maintain(clock(), p?.all()?.map { it.id }?.toSet())) saveContacts(c) }
        // Expired digests are deleted whether the switch is on or not (when off, the data stays, and the retention period still counts)
        freshDigest()
        // Also read the raw notification text: the page's "clear what came from it" must list apps that have only raw text and nothing digested yet (not read yet when not watching)
        if (on() && digest()) loadedJournal()
        if (p == null) publish(LearnStatus.StoreUnavailable) else if (host != null) evaluate()
    }

    companion object {
        /** The entry among the remembered deletions that stands for "sensitive"; anything not starting with a colon is a package name (a package name never contains a colon). */
        const val PURGE_SENSITIVE = ":sensitive"
        /** A remembered single delete: followed by a number (topic, contact, one segment-digest sentence) or an epoch day (the first day of a day, week or month digest). */
        /** A remembered "clear all": the whole thing was not deleted (could not be saved, and the file could not be deleted); once readable, clear everything in it. */
        internal const val MARK_ALL = ":all"
        internal const val MARK_TOPIC = ":topic:"
        internal const val MARK_CONTACT = ":contact:"
        /** On raw notification text: the segments of a notification key for a stretch. Followed by the key hash, [KEY_SINCE], and since when (milliseconds). */
        internal const val MARK_KEY = ":key:"
        internal const val KEY_SINCE = "@"
        /** How long that stretch is: the window looked back over when recognising a status display. */
        internal const val LIVE_WINDOW_MS = com.ganguydhrubo.aira.core.proactive.LiveUpdates.WINDOW_MS
        /** One merge: followed by the merged-away topic id, [MERGE_INTO], and the topic id merged into. May be remembered on both topics and contacts. */
        internal const val MARK_MERGE = ":merge:"
        internal const val MERGE_INTO = ">"
        internal const val MARK_NOTE = ":note:"
        internal const val MARK_DAY = ":day:"
        internal const val MARK_WEEK = ":week:"
        internal const val MARK_MONTH = ":month:"

        /** Used when contacts are not recorded (tests, or no storage given): reads always give empty, and saves keep nothing. */
        internal object NoContacts : ContactPoolStore {
            override fun load() = ContactPoolData()
            override fun save(data: ContactPoolData) {}
            override fun dropBroken() {}
            override fun wipe() {}
        }

        /** At most how many topics and contacts go into the section brought into a task (chosen by strength; the whole section has its own token limit). */
        /** At most how many "nothing to digest" weekly (monthly) digests are recorded directly in a row (guards against a mistake that cannot be turned out). */
        internal const val AUTO_SPANS_MAX = 64
        const val OBSERVED_TOPICS = 40
        const val OBSERVED_PEOPLE = 20

        /** Save once when this many unsaved segments of the notification journal pile up. */
        const val JOURNAL_FLUSH_EVERY = 20

        /** Used when the daily message digest is not stored (tests, or no storage given). */
        internal object NoDigest : DigestStore {
            override fun load() = DigestData()
            override fun save(data: DigestData) {}
            override fun wipe() {}
        }

        /** Used when the notification journal is not stored (tests, or no storage given). */
        internal object NoJournal : NoticeJournalStore {
            override fun load(): NoticeJournalData? = null
            override fun save(data: NoticeJournalData) {}
            override fun wipe() {}
        }

        /** Kept only in memory (for tests; the real one is [ProactivePrefs]). */
        internal class MemoryPurges : LearnPurges {
            override var topicPurges: Set<String> = emptySet()
            override var contactPurges: Set<String> = emptySet()
            override var digestPurges: Set<String> = emptySet()
            override var journalPurges: Set<String> = emptySet()
        }

        /** System removal reason -> what the user did. Only opened or swiped away individually counts; "clear all" and others say nothing. */
        fun outcomeOf(reason: Int): LearnOutcome = when (reason) {
            NotificationListenerService.REASON_CLICK -> LearnOutcome.Opened
            NotificationListenerService.REASON_CANCEL -> LearnOutcome.Dismissed
            else -> LearnOutcome.None
        }
    }
}

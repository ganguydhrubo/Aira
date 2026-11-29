package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.core.proactive.ContactDrop
import com.ganguydhrubo.aira.core.proactive.ContactPoolData
import com.ganguydhrubo.aira.core.proactive.DigestData
import com.ganguydhrubo.aira.core.proactive.LearnDrop
import com.ganguydhrubo.aira.core.proactive.LearnTuning
import com.ganguydhrubo.aira.core.proactive.NoticeEntry
import com.ganguydhrubo.aira.core.proactive.NoticeJournal
import com.ganguydhrubo.aira.core.proactive.NoticeJournalData
import com.ganguydhrubo.aira.core.proactive.ObservedContact
import com.ganguydhrubo.aira.core.proactive.TopicPoolData

enum class LearnStatus {
    Off,
    /** Digest is on, but the proactive feature is not watching (during a full exit). */
    Paused,
    NoModel,
    NeedsConsent,
    /** The "App access" setting cannot be read: we do not know which apps are off limits, so stay paused; what was collected is untouched. */
    Suspended,
    Locked,
    /** A task is running; wait for it to finish. */
    Busy,
    BudgetUsedUp,
    /** The topic pool cannot be read (keystore briefly unavailable and the like): do not send, retry when something happens next. */
    StoreUnavailable,
    /** Something is pending digestion but no app is due yet; or the last batch failed and is paused (see [LearnTuning.FAILURE_HOLD_MS]). */
    Waiting,
    Sending,
    Idle,
}

/**
 * Counts for one app (in memory only, no content): how many accepted, digested, batches sent, batches failed, confirmed, and dropped by reason;
 * contact classification confirmed and dropped by reason (counted separately from topics).
 */
data class LearnFeed(
    val captured: Int = 0,
    val distilled: Int = 0,
    val batches: Int = 0,
    val failed: Int = 0,
    val accepted: Int = 0,
    val dropped: Map<LearnDrop, Int> = emptyMap(),
    val contactsAccepted: Int = 0,
    val contactDropped: Map<ContactDrop, Int> = emptyMap(),
) {
    val droppedTotal: Int get() = dropped.values.sum()
    val contactDroppedTotal: Int get() = contactDropped.values.sum()
}

/** What contacts look like to the page: who they are, and how many are in "no longer recorded" (count only). */
data class ContactsView(val contacts: List<ObservedContact> = emptyList(), val blocked: Int = 0)

data class LearnState(
    val status: LearnStatus = LearnStatus.Off,
    val buffered: Int = 0,
    val pending: Int = 0,
    val lastDistilledAtMs: Long? = null,
    val feed: Map<String, LearnFeed> = emptyMap(),
    /** How many segments of raw notification text the journal holds now (0 when "Daily message digest" is off). */
    val journal: Int = 0,
    /** Which apps the held raw notification text came from (package names only): apps that have not produced anything digested yet must also be clearable on their own, see "clear what came from it". */
    val journalApps: Set<String> = emptySet(),
)

/** Tapping a segment-digest sentence on the page to see which notifications it was written from ([LearnRunner.rawFor]). */
sealed interface RawNotices {
    /** The segments still stored (possibly none: past retention, or cleared). */
    data class Found(val entries: List<NoticeEntry>) : RawNotices
    /** The master switch or "Daily message digest" is off: the raw notification text was deleted then. */
    data object Off : RawNotices
    /** Cannot be read right now (storage, or "App access" cannot be read). */
    data object Unavailable : RawNotices
}

/**
 * Where the topic pool lives and how it is read and written: in production [TopicPoolFile], tests give an in-memory one. Errors in read, write and delete are thrown and caught by [LearnRunner].
 */
interface TopicPoolStore {
    fun load(): TopicPoolData
    fun save(data: TopicPoolData)
    /** Delete the old files renamed aside when they could not be read: the user deleted something, and those unseen copies may still hold it. */
    fun dropBroken()
    /** Delete everything (file, temp file, renamed-aside old files): so "clear all" works even when unreadable. */
    fun wipe()
}

/**
 * Where contacts live and how they are read and written: in production [ContactPoolFile]. Kept apart from the topic pool: contacts being unreadable does not hold up topic digesting,
 * and actions on contacts on the page need not wait for the topic pool. The reverse does not hold: when the topic pool cannot be read this batch is not sent (contacts ride in the same request).
 */
interface ContactPoolStore {
    fun load(): ContactPoolData
    fun save(data: ContactPoolData)
    /** Same as [TopicPoolStore.dropBroken]. */
    fun dropBroken()
    /** Same as [TopicPoolStore.wipe]. */
    fun wipe()
}

/**
 * Where the notification journal (raw notification text, see [NoticeJournal]) lives: in production [NoticeJournalFile]. Null when read and there is none; errors in read, write and delete are thrown and caught by [LearnRunner].
 */
interface NoticeJournalStore {
    fun load(): NoticeJournalData?
    fun save(data: NoticeJournalData)
    /** Delete everything; also works when it cannot be read. */
    fun wipe()
}

/** Where the sentences collected by the daily message digest live: in production [DigestFile]. Empty when read and there are none; errors in read, write and delete are thrown and caught by [LearnRunner]. */
interface DigestStore {
    fun load(): DigestData
    fun save(data: DigestData)
    /** Delete everything; also works when it cannot be read. */
    fun wipe()
}

/**
 * Deletions not yet on disk: the user wants to delete (turn off "sensitive inference" and delete, clear what came from one app, delete one topic or contact, one sentence, the digest of a day, week or month),
 * but that side could not be read then, or it was deleted but not saved. Remember it: do it first when readable and at the next start, and cross it off only once saved.
 * Without this, if the delete was not saved and the process died, the file still has the old data, and what was deleted comes back at the next start.
 *
 * In production [ProactivePrefs] (remembered even when the process is gone). It holds package names (clear what came from this app) and markers starting with a colon (a package name never contains a colon):
 * [LearnRunner.PURGE_SENSITIVE], and single deletes (only numbers and days, no content; topic and sentence numbers are random,
 * contact numbers are a hash computed from the app and conversation name -- the preferences file is not encrypted, and such an entry sits in it for a while before saving). Recording is best effort:
 * a failed write mostly means storage is full, and then preferences likely cannot be written either.
 *
 * The topic and contact sides are kept in the order recorded (a set's iteration order is that order), and redo follows it: on the same topic name,
 * "delete" and "merge into another" count in whichever was done later, and a merge target must exist before the step that merges into it. The implementation must save the order too.
 */
interface LearnPurges {
    /** Not yet on disk for the topic pool, in recorded order. */
    var topicPurges: Set<String>
    /** Not yet on disk for contacts, in recorded order. */
    var contactPurges: Set<String>

    /**
     * Record the same marker at the end of both the topic and contact sides (one merge changes both). The production implementation ([ProactivePrefs]) writes once:
     * if written in two steps and the process dies midway, only half is recorded, and on redo the topics are merged but the contact links did not follow.
     * The default here writes in two steps (contacts first), only for stand-ins in tests.
     */
    fun addToTopicsAndContacts(mark: String) {
        contactPurges = contactPurges - mark + mark
        topicPurges = topicPurges - mark + mark
    }
    /** Not yet on disk for segment-digest sentences and digests of each level. */
    var digestPurges: Set<String>
    /** Not yet on disk for raw notification text: package names of apps whose raw text is to be removed entirely, and markers for "segments of one notification key for a stretch" (only the key hash and time). */
    var journalPurges: Set<String>
}

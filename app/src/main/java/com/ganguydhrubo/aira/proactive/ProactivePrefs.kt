package com.ganguydhrubo.aira.proactive

import android.content.SharedPreferences
import com.ganguydhrubo.aira.core.proactive.TriageConsent

/**
 * A few small pieces of state for the proactive feature: when the feature was turned on, the last lock time, the dedup table (only hashes of notification keys and times, no notification content, no raw keys),
 * the provider id and model name the user consented to; several sub-switches and each app's source tier; deletions not yet on disk in the digest ([LearnPurges]:
 * package names, the "sensitive" marker, and single deletes -- random numbers of topics and sentences, the days of a day, week or month, the identity ids of contacts.
 * A contact's identity id is a hash computed from the app and conversation name, the same kind of thing as the notification-key hashes in the dedup table: no name itself, but not random);
 * which conversation is today's reminder conversation (conversation id and day). The inbox and triage results are never written to disk;
 * notification text is written into that conversation only when the user opens a reminder (see [NoticeTalks]), not here.
 */
class ProactivePrefs(private val prefs: SharedPreferences) : LearnPurges, AllowRevokes {
    var enabledAtMs: Long
        get() = prefs.getLong(ENABLED_AT, 0L)
        set(v) { prefs.edit().putLong(ENABLED_AT, v).apply() }

    var lastLockedAtMs: Long
        get() = prefs.getLong(LAST_LOCKED_AT, 0L)
        set(v) { prefs.edit().putLong(LAST_LOCKED_AT, v).apply() }

    var dedup: String?
        get() = prefs.getString(DEDUP, null)
        set(v) { prefs.edit().putString(DEDUP, v).apply() }

    fun clearDedup() { prefs.edit().remove(DEDUP).apply() }

    /**
     * Which provider's which model the user consented to sending notification text to (used by both triage and digest); null if never consented, or after the master switch is turned off.
     * Without it, nothing is sent.
     */
    var consent: TriageConsent?
        get() {
            val provider = prefs.getString(CONSENT_PROVIDER, null) ?: return null
            val model = prefs.getString(CONSENT_MODEL, null) ?: return null
            return TriageConsent(provider, model)
        }
        set(v) {
            val e = prefs.edit()
            if (v == null) e.remove(CONSENT_PROVIDER).remove(CONSENT_MODEL)
            else e.putString(CONSENT_PROVIDER, v.providerId).putString(CONSENT_MODEL, v.model)
            e.commit()
        }

    /** "Sensitive inference" (health, finance, religion, politics, sexual orientation); default off. */
    var learnSensitive: Boolean
        get() = prefs.getBoolean(LEARN_SENSITIVE, false)
        set(v) { prefs.edit().putBoolean(LEARN_SENSITIVE, v).commit() }

    /**
     * "Daily message digest": default off. When on, raw notification text of digested apps is stored encrypted on this device (at most two days, see [NoticeJournalFile]);
     * when turned off, the stored raw text is deleted too (sentences already digested and digests of each level stay). It has its own explanation, and does not turn on automatically with the master switch's consent.
     */
    var learnDigest: Boolean
        get() = prefs.getBoolean(LEARN_DIGEST, false)
        set(v) { prefs.edit().putBoolean(LEARN_DIGEST, v).commit() }

    /** Aggressiveness (see [com.ganguydhrubo.aira.core.proactive.LearnLevel]); what is stored is its name, default the most conservative tier. */
    var learnLevel: String?
        get() = prefs.getString(LEARN_LEVEL, null)
        set(v) { prefs.edit().putString(LEARN_LEVEL, v).commit() }

    /** Apps whose source tier is set to "High" (package names only); "Low" ones are in [learnOptOut], and one in neither is "Medium". */
    var learnHigh: Set<String>
        get() = prefs.getStringSet(LEARN_HIGH, null)?.toSet().orEmpty()
        set(v) { prefs.edit().putStringSet(LEARN_HIGH, HashSet(v)).commit() }

    /** Apps whose source tier is "Low" (package names only): their notifications are read, triaged and reminded, but not learned from. Default empty. */
    var learnOptOut: Set<String>
        get() = prefs.getStringSet(LEARN_OPT_OUT, null)?.toSet().orEmpty()
        set(v) { prefs.edit().putStringSet(LEARN_OPT_OUT, HashSet(v)).commit() }

    /** Today's reminder conversation (see [NoticeTalks]): the conversation id, and which day it was opened (epoch day of the local date). Null if never opened. */
    var hintTalk: Pair<String, Long>?
        get() {
            val id = prefs.getString(HINT_TALK_ID, null) ?: return null
            return id to prefs.getLong(HINT_TALK_DAY, Long.MIN_VALUE)
        }
        set(v) {
            val e = prefs.edit()
            if (v == null) e.remove(HINT_TALK_ID).remove(HINT_TALK_DAY) else e.putString(HINT_TALK_ID, v.first).putLong(HINT_TALK_DAY, v.second)
            e.apply()
        }

    /** Deletions and merges on the topic pool not yet done (see [LearnPurges]), in recorded order. */
    override var topicPurges: Set<String>
        get() = ordered(LEARN_PURGE_TOPICS)
        set(v) { prefs.edit().putOrdered(LEARN_PURGE_TOPICS, v).commit() }

    /** Not yet done for contacts, in recorded order. */
    override var contactPurges: Set<String>
        get() = ordered(LEARN_PURGE_CONTACTS)
        set(v) { prefs.edit().putOrdered(LEARN_PURGE_CONTACTS, v).commit() }

    /** Both sides go to disk at once: a process death midway never records only half. */
    override fun addToTopicsAndContacts(mark: String) {
        prefs.edit()
            .putOrdered(LEARN_PURGE_TOPICS, topicPurges - mark + mark)
            .putOrdered(LEARN_PURGE_CONTACTS, contactPurges - mark + mark)
            .commit()
    }

    /**
     * Read in the recorded order. A set of strings in preferences does not keep order, so the order is stored separately as one string per line ([key] plus [ORDER]), written together with the set.
     * When the two do not match (an older version that only knew the set changed it later), only the set is trusted and the order is gone.
     */
    private fun ordered(key: String): Set<String> {
        val set = prefs.getStringSet(key, null)?.toSet().orEmpty()
        val order = prefs.getString(key + ORDER, null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()
        return if (order.size == set.size && order.toSet() == set) LinkedHashSet(order) else set
    }

    private fun SharedPreferences.Editor.putOrdered(key: String, v: Set<String>): SharedPreferences.Editor =
        putStringSet(key, HashSet(v)).putString(key + ORDER, v.joinToString("\n"))

    /** Deletions not yet on disk for sentences and digests of each level (package names, and markers for single deletes: sentence number, the day of a day, week or month). */
    override var digestPurges: Set<String>
        get() = prefs.getStringSet(LEARN_PURGE_DIGEST, null)?.toSet().orEmpty()
        set(v) { prefs.edit().putStringSet(LEARN_PURGE_DIGEST, HashSet(v)).commit() }

    /** Per-app deletions not yet on disk for raw notification text (package names). */
    override var journalPurges: Set<String>
        get() = prefs.getStringSet(LEARN_PURGE_JOURNAL, null)?.toSet().orEmpty()
        set(v) { prefs.edit().putStringSet(LEARN_PURGE_JOURNAL, HashSet(v)).commit() }

    /** Apps the user chose "do not read" whose list file could not be written (package names only); done at start ([AllowEdits.replay]). */
    override var allowRevoked: Set<String>
        get() = prefs.getStringSet(ALLOW_REVOKED, null)?.toSet().orEmpty()
        set(v) { prefs.edit().putStringSet(ALLOW_REVOKED, HashSet(v)).commit() }

    companion object {
        const val FILE = "proactive"
        private const val ENABLED_AT = "enabled_at_ms"
        private const val LAST_LOCKED_AT = "last_locked_at_ms"
        private const val DEDUP = "dedup_v2"
        // The key name says only triage, but what is stored is the one consent shared by triage and digest
        private const val CONSENT_PROVIDER = "triage_consent_provider"
        private const val CONSENT_MODEL = "triage_consent_model"
        private const val LEARN_OPT_OUT = "learn_opt_out"
        private const val LEARN_SENSITIVE = "learn_sensitive"
        private const val LEARN_DIGEST = "learn_digest"
        private const val LEARN_LEVEL = "learn_level"
        private const val LEARN_HIGH = "learn_high"
        private const val LEARN_PURGE_TOPICS = "learn_purge_topics"
        /** The order of those remembered (see [ordered]): the key name is the set's key plus this. */
        private const val ORDER = "_order"
        private const val HINT_TALK_ID = "hint_talk_id"
        private const val HINT_TALK_DAY = "hint_talk_day"
        private const val LEARN_PURGE_CONTACTS = "learn_purge_contacts"
        private const val LEARN_PURGE_DIGEST = "learn_purge_digest"
        private const val LEARN_PURGE_JOURNAL = "learn_purge_journal"
        private const val ALLOW_REVOKED = "allow_revoked"
    }
}

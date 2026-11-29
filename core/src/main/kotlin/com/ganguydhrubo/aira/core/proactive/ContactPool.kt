package com.ganguydhrubo.aira.core.proactive

import java.time.ZoneId
import kotlin.math.exp
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Whether a contact is a person or a group (members of a group are not recorded separately). */
@Serializable
enum class ContactType(val wire: String) {
    @SerialName("person") Person("person"),
    @SerialName("group") Group("group");

    companion object {
        fun ofWire(s: String?): ContactType? = entries.firstOrNull { it.wire == s }
    }
}

/** The relation to the user (a fixed set); groups use the same set (family group, work group, classmates group). */
@Serializable
enum class ContactRelation(val wire: String) {
    @SerialName("family") Family("family"),
    /** Partner: counts as a sensitive inference, the model may give it only when "sensitive inferences" is on. */
    @SerialName("partner") Partner("partner"),
    @SerialName("friend") Friend("friend"),
    @SerialName("colleague") Colleague("colleague"),
    @SerialName("classmate") Classmate("classmate"),
    @SerialName("other") Other("other"),
    @SerialName("unknown") Unknown("unknown");

    companion object {
        fun ofWire(s: String?): ContactRelation? = entries.firstOrNull { it.wire == s }
    }
}

/**
 * One accumulated contact (a person or a group). [id] is computed by [ContactIdentity], [name] is the latest usable display name from a notification title,
 * neither comes from the model; the model only votes for type and relation. Votes are recorded per day: [typeVotes] and [relationVotes] give the days (epoch days of the local date, ascending) on which each value was voted,
 * the same value on the same day counts as one vote (ten messages in one day are one vote). [days] are the days it appeared. Message text is not stored, nor how many per day.
 * [topics] are linked topic ids: linked mechanically by us from "which topic this conversation's notifications were filed under", not given by the model.
 * [userRelation] is set by the user and always overrides the votes.
 */
@Serializable
data class ObservedContact(
    val id: String,
    val packageName: String,
    val name: String,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val typeVotes: Map<ContactType, List<Long>> = emptyMap(),
    val relationVotes: Map<ContactRelation, List<Long>> = emptyMap(),
    val days: List<Long> = emptyList(),
    val topics: List<String> = emptyList(),
    val userRelation: ContactRelation? = null,
) {
    /** Sensitive: someone voted "partner", or the user set it to partner. */
    val sensitive: Boolean get() = userRelation == ContactRelation.Partner || ContactRelation.Partner in relationVotes

    /** Type: the most voted (the most recently voted on a tie); a person while there are no votes. */
    val type: ContactType
        get() = typeVotes.entries.maxWithOrNull(compareBy({ it.value.size }, { it.value.lastOrNull() ?: Long.MIN_VALUE }))?.key
            ?: ContactType.Person

    /**
     * Displayed relation: the user's setting if there is one; otherwise the most voted kind, shown only if it was voted on at least [LearnTuning.RELATION_MIN_DAYS] different days
     * and has more than half of all relation votes ("unsure" votes count in the total), else it is [ContactRelation.Unknown].
     */
    val relation: ContactRelation
        get() {
            userRelation?.let { return it }
            val total = relationVotes.values.sumOf { it.size }
            val top = relationVotes.entries.maxByOrNull { it.value.size } ?: return ContactRelation.Unknown
            return if (top.value.size >= LearnTuning.RELATION_MIN_DAYS && top.value.size * 2 > total) top.key else ContactRelation.Unknown
        }

    /** Whether the displayed relation was set by the user (otherwise it is a guess). */
    val userSet: Boolean get() = userRelation != null

    /** Established once it has appeared on at least [LearnTuning.CONTACT_ESTABLISHED_DAYS] different days. */
    val established: Boolean get() = days.size >= LearnTuning.CONTACT_ESTABLISHED_DAYS

    /** Strength: the number of different days it appeared. */
    val strength: Double get() = days.size.toDouble()

    /** Retention: like topics, exp(-Δt / S), S = [LearnTuning.STABILITY_DAYS] days × (1 + strength). */
    fun retention(nowMs: Long): Double {
        val dtDays = (nowMs - lastSeenMs).coerceAtLeast(0L).toDouble() / LearnTuning.DAY_MS
        return exp(-dtDays / (LearnTuning.STABILITY_DAYS * (1 + strength)))
    }

    fun score(nowMs: Long): Double = strength * retention(nowMs)
}

/** What a contact looks like on disk: someone's display name, type and relation votes, days, linked topics; [blocked] holds the identity ids deleted into "stop recording" (ids only). */
@Serializable
data class ContactPoolData(
    val version: Int = 1,
    val contacts: List<ObservedContact> = emptyList(),
    val blocked: List<String> = emptyList(),
)

/** One validated contact classification: cites some notifications in this batch ([events] are indexes), says who sent them (type) and their relation to the user. No name. */
data class ContactSignal(val events: List<Int>, val type: ContactType, val relation: ContactRelation)

/** Why a contact classification was dropped (for counting, contains no content). */
enum class ContactDrop {
    /** Beyond [LearnTuning.CONTACTS_MAX]. */
    OverLimit,
    /** Not an object, or the type is unrecognised or missing. */
    Malformed,
    /** Some cited notification id is not in this batch: the whole entry is dropped (counted once per entry). */
    UnknownId,
    /** Not a single valid notification id. */
    NoIds,
    /** "Summarise contacts and relations" is off (at request time or at apply time). */
    Off,
    /** A cited notification has no computable identity, or the title gave no usable display name on first sight. */
    NoIdentity,
    /** The user deleted this contact ("stop recording"). */
    Blocked,
}

/**
 * Contact pool: pure logic, not thread-safe (used on the serial coroutine of ProactiveRuntime).
 * Who a contact is is decided by [ContactIdentity], the model only gives type and relation votes; relations are always a guess unless the user set one.
 * The type (person or group) follows the notification's form when it is clear ([LearnEvent.group], see [NoticeShapes]); the model's vote is used only when it is not clear.
 * Maintenance is not on a timer: it runs when a summary result is applied or a page is opened ([maintain]).
 */
class ContactPool(data: ContactPoolData = ContactPoolData()) {
    private val contacts = LinkedHashMap<String, ObservedContact>().apply { data.contacts.forEach { put(it.id, it) } }
    private val blocked = LinkedHashSet(data.blocked)

    fun data(): ContactPoolData = ContactPoolData(contacts = contacts.values.toList(), blocked = blocked.toList())

    fun all(): List<ObservedContact> = contacts.values.toList()

    operator fun get(id: String): ObservedContact? = contacts[id]

    val blockedCount: Int get() = blocked.size

    data class Applied(val accepted: Int, val dropped: Map<ContactDrop, Int>, val changed: Boolean)

    /**
     * Applies a batch of contact classifications to the pool. [events] is how this batch looks now (titles still present); identities are computed by [strategy].
     * If a classification cites notifications that land on several identities, each identity records a vote. When "sensitive inferences" is off ([allowSensitive] false), "partner" is treated as unsure.
     * [topicsByEvent] is the topic each notification of this batch was filed under: for a notification that belongs to a contact, its topic is linked to that contact (mechanical, not given by the model).
     *
     * One reply records at most one day per contact and at most one vote per type and relation: when several classifications land on the same identity they are merged and recorded on the day
     * of the newest notification they cite. So a batch that crosses midnight cannot reach the two days a displayed relation needs from a single judgement. The day is the day the notification was posted, not the day of the judgement.
     */
    fun apply(
        events: List<LearnEvent>,
        signals: List<ContactSignal>,
        topicsByEvent: Map<Int, Set<String>>,
        nowMs: Long,
        zone: ZoneId,
        allowSensitive: Boolean = false,
        strategy: ContactIdStrategy = LearnTuning.CONTACT_ID,
    ): Applied {
        // A title that is a speaker, not a conversation name (a group chat without a conversation name) cannot tell which conversation it is: not recorded
        val ids = events.map { if (it.titleIsSpeaker) null else ContactIdentity.of(it.packageName, it.key, it.title, strategy) }
        // An id in the "stop recording" list may still have been recorded by the earlier algorithm (with the notification key): if this notification under the earlier algorithm gives exactly that id, record the current id too.
        // Otherwise, after the algorithm change, a contact the user deleted would quietly come back
        // The list growing counts as a change too: it must be saved. Otherwise, after a process restart the notification key changes again, the earlier id no longer matches, and the deleted contact comes back
        var carried = false
        if (strategy != ContactIdStrategy.KeyAndTitle) events.forEachIndexed { i, e ->
            val now = ids[i]?.id ?: return@forEachIndexed
            if (now in blocked) return@forEachIndexed
            // There is already a contact on the current id (the one the user kept got swapped in, or newly recorded after a key change): do not carry over. If carried over it would be both in the list
            // and in the contact list: stuck on the page, never updating, with no explanation. If the user does not want it they can delete it again, this time recorded by conversation name, which holds even if the key changes
            if (now in contacts) return@forEachIndexed
            val before = ContactIdentity.of(e.packageName, e.key, e.title, ContactIdStrategy.KeyAndTitle)?.id
            // Swap to the current id instead of adding another: the old one is no longer needed (the current id holds even if the key changes), and keeping both
            // would make one deletion take two places in the list, and when the list is full each swap would push out another deletion that has not been swapped yet
            if (before != null && before in blocked) { blocked.remove(before); block(now); carried = true }
        }
        // Display name: the latest one this conversation gave in this batch; if none, keep the old one; one that gives nothing on first sight is not recorded
        fun nameOf(id: String): String? = events.indices.filter { ids[it]?.id == id }.sortedBy { events[it].postedAtMs }
            .mapNotNull { ids[it]?.name }.lastOrNull()
        val dropped = LinkedHashMap<ContactDrop, Int>()
        fun drop(d: ContactDrop) { dropped[d] = (dropped[d] ?: 0) + 1 }
        // The notifications (indexes) cited for each identity in this round, and the types and relations voted
        class Cite {
            val cited = LinkedHashSet<Int>()
            val types = LinkedHashSet<ContactType>()
            val relations = LinkedHashSet<ContactRelation>()
        }
        val cites = LinkedHashMap<String, Cite>()
        var accepted = 0
        for (s in signals) {
            val cited = s.events.distinct().filter { it in events.indices }
            val relation = if (!allowSensitive && s.relation == ContactRelation.Partner) ContactRelation.Unknown else s.relation
            var used = false
            for ((id, idx) in cited.groupBy { ids[it]?.id }) {
                if (id == null) { drop(ContactDrop.NoIdentity); continue }
                if (id in blocked) { drop(ContactDrop.Blocked); continue }
                if (id !in contacts && nameOf(id) == null) { drop(ContactDrop.NoIdentity); continue }
                val c = cites.getOrPut(id) { Cite() }
                c.cited += idx
                // Group or person: if the notification's form is clear (all cited ones agree), use that and ignore the model; the model's vote is used only when it is not clear
                c.types += knownType(idx.map { events[it].group }) ?: s.type
                c.relations += relation
                used = true
            }
            if (used) accepted++
        }
        var changed = false
        for ((id, cite) in cites) {
            val name = nameOf(id)
            val first = cite.cited.minOf { events[it].postedAtMs }.coerceAtMost(nowMs)
            val seen = cite.cited.maxOf { events[it].postedAtMs }.coerceAtMost(nowMs)
            val day = listOf(TopicPool.dayOf(seen, zone))
            val c = contacts[id] ?: ObservedContact(id, events[cite.cited.first()].packageName, name!!, firstSeenMs = first, lastSeenMs = seen)
            contacts[id] = c.copy(
                name = name ?: c.name,
                firstSeenMs = minOf(c.firstSeenMs, first),
                lastSeenMs = maxOf(c.lastSeenMs, seen),
                days = addDays(c.days, day),
                typeVotes = cite.types.fold(c.typeVotes) { votes, type -> vote(votes, type, day) },
                relationVotes = cite.relations.fold(c.relationVotes) { votes, relation -> vote(votes, relation, day) },
            )
            changed = true
        }
        // Link topics to contacts: for notifications in this batch belonging to contacts (currently in the pool), the topic they were filed under
        for ((i, topicIds) in topicsByEvent) {
            val id = ids.getOrNull(i)?.id ?: continue
            val c = contacts[id] ?: continue
            val next = (c.topics - topicIds + topicIds).takeLast(LearnTuning.CONTACT_TOPICS)
            if (next != c.topics) { contacts[id] = c.copy(topics = next); changed = true }
        }
        return Applied(accepted, dropped, changed || carried)
    }

    /**
     * Maintenance: removes links to topics that no longer exist (not checked when [liveTopics] is null: the topic pool could not be read); drops those with retention below [LearnTuning.FORGET_BELOW] (never those with a user-set relation);
     * when over [LearnTuning.CONTACT_CAP], drops the lowest strength × retention (again never those with a user-set relation). Returns true if anything changed.
     */
    fun maintain(nowMs: Long, liveTopics: Set<String>?): Boolean {
        var changed = liveTopics != null && forgetTopicsWhere { it !in liveTopics }
        val auto = contacts.values.filter { it.userRelation == null }
        auto.filter { it.retention(nowMs) < LearnTuning.FORGET_BELOW }.forEach { contacts.remove(it.id); changed = true }
        if (contacts.size > LearnTuning.CONTACT_CAP) {
            contacts.values.filter { it.userRelation == null }.sortedBy { it.score(nowMs) }
                .take(contacts.size - LearnTuning.CONTACT_CAP).forEach { contacts.remove(it.id); changed = true }
        }
        return changed
    }

    /** Topic [from] was merged into [into] by the user: links to it now link to that one (kept in the original position; when both were linked only one is kept). Returns true if anything changed. */
    fun remapTopic(from: String, into: String): Boolean {
        var changed = false
        for (c in contacts.values.toList()) {
            if (from !in c.topics) continue
            contacts[c.id] = c.copy(topics = c.topics.map { if (it == from) into else it }.distinct())
            changed = true
        }
        return changed
    }

    /** A topic was deleted: contacts no longer link to it. Returns true if anything changed. */
    fun forgetTopics(ids: Set<String>): Boolean = ids.isNotEmpty() && forgetTopicsWhere { it in ids }

    private fun forgetTopicsWhere(gone: (String) -> Boolean): Boolean {
        var changed = false
        for (c in contacts.values.toList()) {
            if (c.topics.none(gone)) continue
            contacts[c.id] = c.copy(topics = c.topics.filterNot(gone))
            changed = true
        }
        return changed
    }

    /** The user sets the relation; null hands it back to the vote-based guess. */
    fun setRelation(id: String, relation: ContactRelation?): Boolean {
        val c = contacts[id] ?: return false
        if (c.userRelation == relation) return false
        contacts[id] = c.copy(userRelation = relation)
        return true
    }

    /**
     * The user deletes one: the same conversation is not recorded again (only the id is kept). When the one deleted was stored under an earlier algorithm (replaying a deletion that was not saved earlier),
     * the id it would have under the current algorithm is recorded too: the same-named ones will be merged into one ([adoptIdentities]), and it must not come back through the algorithm change.
     */
    fun delete(id: String, strategy: ContactIdStrategy = LearnTuning.CONTACT_ID): Boolean {
        val c = contacts.remove(id) ?: return false
        block(id)
        if (fromAnOlderStrategy(id)) ContactIdentity.ofStored(c.packageName, c.name, strategy)?.let(::block)
        return true
    }

    /**
     * Replays a remembered deletion ([id] is the contact deleted at that time): if it is still there, delete as usual; if it is gone, still record [id] in "stop recording".
     * It can be gone: after earlier entries were swapped to the current identity ([adoptIdentities]) without being saved, and the user then deleted the swapped one, also not saved,
     * and the process died, the next read gives the file from before the swap, without this id. Merely skipping it would swap the identities again and the deleted contact would come back.
     * Returns true if anything changed.
     */
    fun forget(id: String, strategy: ContactIdStrategy = LearnTuning.CONTACT_ID): Boolean {
        if (delete(id, strategy)) return true
        if (id in blocked) return false
        block(id)
        return true
    }

    private fun block(id: String) {
        blocked.remove(id)
        blocked += id
        while (blocked.size > LearnTuning.CONTACT_BLOCKED_CAP) blocked.remove(blocked.first())
    }

    /**
     * Swaps contacts stored under the earlier algorithm (with the notification key) to the current identity ([strategy], conversation name only): same-named ones in the same app are merged into one.
     * Earlier, the same group got one more entry each time its notification key changed; this merges them back. Ones whose current identity cannot be computed (empty name) are left as they are to fade.
     * When merging: the days they appeared and the type and relation votes are united; the name and the user-set relation come from the most recently seen entry, and if it has none the other's is used;
     * linked topics are all kept (the most recent when over the limit). Ones whose current identity is in "stop recording" are not kept.
     * Does nothing when all are already current identities. Returns true if anything changed. Call it after replaying remembered deletions (those deletions recorded earlier ids).
     */
    fun adoptIdentities(strategy: ContactIdStrategy = LearnTuning.CONTACT_ID): Boolean {
        if (strategy != ContactIdStrategy.Title || contacts.keys.none(::fromAnOlderStrategy)) return false
        val out = LinkedHashMap<String, ObservedContact>()
        for (c in contacts.values) {
            val id = if (fromAnOlderStrategy(c.id)) ContactIdentity.ofStored(c.packageName, c.name, strategy) ?: c.id else c.id
            if (id in blocked) continue
            val moved = if (id == c.id) c else c.copy(id = id)
            out[id] = out[id]?.let { merge(it, moved) } ?: moved
        }
        contacts.clear()
        contacts.putAll(out)
        return true
    }

    /** Allow deleted contacts again (all at once). */
    fun allowAgain(): Boolean {
        if (blocked.isEmpty()) return false
        blocked.clear()
        return true
    }

    /** Clear everything: a fresh start, not recorded in "stop recording". */
    fun clear(): Boolean {
        if (contacts.isEmpty()) return false
        contacts.clear()
        return true
    }

    /** Clear one app's contacts: likewise not recorded in "stop recording". */
    fun clearApp(packageName: String): Boolean = contacts.values.removeAll { it.packageName == packageName }

    /**
     * "Sensitive inferences" turned off and deletion chosen: removes the "partner" votes (user-set ones stay, that is not an inference). Returns true if anything changed.
     */
    fun deleteSensitive(): Boolean {
        var changed = false
        for (c in contacts.values.toList()) {
            if (ContactRelation.Partner !in c.relationVotes) continue
            contacts[c.id] = c.copy(relationVotes = c.relationVotes - ContactRelation.Partner)
            changed = true
        }
        return changed
    }

    companion object {
        /** The type when several notifications all say group (or all say private chat); null when some are unclear or disagree. */
        private fun knownType(groups: List<Boolean?>): ContactType? = when {
            groups.isEmpty() || groups.any { it == null } -> null
            groups.all { it == true } -> ContactType.Group
            groups.none { it == true } -> ContactType.Person
            else -> null
        }

        // The id given by the earlier algorithm (key plus title; only this one was used in released versions): its letter followed by a hex hash. Compared character by character, no regex
        private fun fromAnOlderStrategy(id: String): Boolean {
            val prefix = ContactIdStrategy.KeyAndTitle.prefix
            return id.length == prefix.length + NoticeDedup.ID_HEX && id.startsWith(prefix) &&
                id.drop(prefix.length).all { it in '0'..'9' || it in 'a'..'f' }
        }

        /** The two are actually the same contact: merged into one (rules in [adoptIdentities]). id and app are taken from [a]. */
        private fun merge(a: ObservedContact, b: ObservedContact): ObservedContact {
            val (older, newer) = if (b.lastSeenMs >= a.lastSeenMs) a to b else b to a
            fun <K> votes(x: Map<K, List<Long>>, y: Map<K, List<Long>>): Map<K, List<Long>> =
                (x.keys + y.keys).associateWith { addDays(x[it].orEmpty(), y[it].orEmpty()) }
            return a.copy(
                name = newer.name,
                firstSeenMs = minOf(a.firstSeenMs, b.firstSeenMs),
                lastSeenMs = maxOf(a.lastSeenMs, b.lastSeenMs),
                typeVotes = votes(a.typeVotes, b.typeVotes),
                relationVotes = votes(a.relationVotes, b.relationVotes),
                days = addDays(a.days, b.days),
                // When over the limit keep the most recent: topics linked on both sides use the position in the newer entry (same rule as the usual link refresh)
                topics = (older.topics - newer.topics.toSet() + newer.topics).distinct().takeLast(LearnTuning.CONTACT_TOPICS),
                userRelation = newer.userRelation ?: older.userRelation,
            )
        }

        private fun addDays(old: List<Long>, days: List<Long>): List<Long> =
            (old + days).toSortedSet().toList().takeLast(LearnTuning.CONTACT_DAYS)

        /** One value counts one vote per day: the votes are the days it was voted. */
        private fun <T> vote(votes: Map<T, List<Long>>, value: T, days: List<Long>): Map<T, List<Long>> {
            val out = LinkedHashMap(votes)
            out[value] = addDays(votes[value].orEmpty(), days)
            return out
        }
    }
}

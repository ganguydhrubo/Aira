package com.ganguydhrubo.aira.core.proactive

import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.math.exp
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The kind of a topic (a fixed set; anything else the model gives is not accepted). */
@Serializable
enum class TopicKind(val wire: String) {
    /** A subject the user seems interested in. */
    @SerialName("interest") Interest("interest"),
    /** Accounts, authors, channels the user follows. */
    @SerialName("follow") Follow("follow"),
    /** Things the user is looking at or wants to buy. */
    @SerialName("shopping") Shopping("shopping"),
    /** Services and subscriptions in use. */
    @SerialName("service") Service("service"),
    /** Personal matters that keep coming up (parcels, commute, bills), by category only, with no amounts, tracking numbers or addresses. */
    @SerialName("routine") Routine("routine");

    companion object {
        fun ofWire(s: String?): TopicKind? = entries.firstOrNull { it.wire == s }
    }
}

/**
 * A topic that has been gathered. [label] is a short phrase the model summarised from untrusted notification text (cleaned, validated), and is shown only as ordinary text.
 * [evidence]: app package name -> on which days (epoch days of the local date, ascending) this app confirmed it; evidence is counted by "app x day", not by number of notifications.
 * The app is always a package name from the set we gave, never from the model. [opened], [dismissed] are how many notifications classified here the user opened or swiped away.
 * No original notification text is stored.
 */
@Serializable
data class ObservedTopic(
    val id: String,
    val kind: TopicKind,
    val label: String,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val evidence: Map<String, List<Long>> = emptyMap(),
    val opened: Int = 0,
    val dismissed: Int = 0,
    /** Sensitive-category inference (health, finance, religion, politics, sexual orientation): only exists when the user turned on "sensitive-category inference". */
    val sensitive: Boolean = false,
) {
    /** How many distinct "app x day" entries there are. */
    val evidenceCount: Int get() = evidence.values.sumOf { it.size }

    /** On how many different days it appeared (whichever app). */
    val days: Int get() = evidence.values.flatten().toSet().size

    /** How many apps have confirmed it. */
    val apps: Int get() = evidence.size

    /** It counts as established only after appearing on at least [LearnTuning.ESTABLISHED_DAYS] different days; one that appeared on a single day is still uncertain. */
    val established: Boolean get() = days >= LearnTuning.ESTABLISHED_DAYS

    /** Strength: the number of evidence entries, plus a little for each opened and minus a little for each swiped away, not below 0. */
    val strength: Double
        get() = (evidenceCount + LearnTuning.OPENED_BONUS * opened - LearnTuning.DISMISSED_PENALTY * dismissed).coerceAtLeast(0.0)

    /** Retention: exp(-dt / S), dt is how long since it last appeared, S = [LearnTuning.STABILITY_DAYS] days x (1 + strength). */
    fun retention(nowMs: Long): Double {
        val dtDays = (nowMs - lastSeenMs).coerceAtLeast(0L).toDouble() / LearnTuning.DAY_MS
        return exp(-dtDays / (LearnTuning.STABILITY_DAYS * (1 + strength)))
    }

    fun score(nowMs: Long): Double = strength * retention(nowMs)
}

/**
 * What the topic pool looks like when saved to disk: only topic names, kinds, counts and times. [blocked] is the fingerprints of topic names the user deleted and so "no longer record"
 * (see [TopicPool.fingerprint]: only fingerprints, no names are kept). [merged] is the fingerprints of topic names the user merged away -> the id of the topic they were merged into
 * (see [TopicPool.merge]; also only fingerprints).
 */
@Serializable
data class TopicPoolData(
    val version: Int = 1,
    val topics: List<ObservedTopic> = emptyList(),
    val blocked: List<String> = emptyList(),
    val merged: Map<String, String> = emptyMap(),
)

/** One validated summarised item: it cites an existing topic ([topicId]), or starts a new one ([newKind] + [newLabel]). [events] are the indexes in this batch. It has no app field. */
data class LearnSignal(
    val events: List<Int>,
    val topicId: String? = null,
    val newKind: TopicKind? = null,
    val newLabel: String? = null,
    /** A new topic the model marked sensitive. */
    val sensitive: Boolean = false,
)

/**
 * Topic pool: pure logic, not thread-safe (used on the single serial coroutine of ProactiveRuntime).
 * The model can only "add a topic" or "cite a topic"; renaming, merging and deleting can only be done by the user. The one deliberate exception: when a new topic the model started is marked sensitive
 * and has the same name as an existing one, the existing one is also marked sensitive (it only gets stricter, never looser; one that was missed earlier can be corrected this way).
 * No scheduled tidying: it is tidied every time a summary result is applied, or when that page is opened ([maintain]).
 *
 * A topic the user deleted individually is not learned again: the fingerprint of its name is recorded, and when the model later starts a topic with the same name (whichever kind it is put under) it is not accepted.
 * It only matches by name: a different wording cannot be stopped. "Clear all", "clear one app's", "delete the sensitive ones" and ones forgotten on their own over time are different matters, and are not recorded.
 *
 * After the user merges one topic into another ([merge]), the merged-away name is recorded as an alias: when the model later starts a topic with that name, it counts as citing the one it was merged into.
 * "No longer record" and an alias are two decisions on the same name, and the later one counts: when a name is merged away it is taken out of "no longer record"; when a topic is deleted,
 * its name and the names merged into it are all put into "no longer record" (the user deleted the merged result, and those names should not be learned again just because the alias is gone).
 *
 * Topic ids are random ([randomId]), not a sequence number counting up: a sequence number would be issued again after "a topic was started but not saved" or "the pool could not be read and restarted from empty",
 * and the topics linked on contacts and recorded on events are recognised only by id, so they would link to unrelated topics.
 */
class TopicPool(data: TopicPoolData = TopicPoolData(), private val newId: () -> String = ::randomId) {
    private val topics = LinkedHashMap<String, ObservedTopic>().apply { data.topics.forEach { put(it.id, it) } }
    private val blocked = LinkedHashSet(data.blocked)
    /** The fingerprints of merged-away topic names -> the id of the topic they were merged into. Those pointing to a topic that is gone (forgotten, cleared) do not count; saving and recognising names only look at those still there. */
    private val aliases = LinkedHashMap(data.merged)
    /** Merged-away topic id -> merged-into id in this process: a request in flight at the moment of the merge still cites the merged-away one. Not saved to disk (a request does not cross processes). */
    private val moved = HashMap<String, String>()

    fun data(): TopicPoolData =
        TopicPoolData(topics = topics.values.toList(), blocked = blocked.toList(), merged = aliases.filterValues { it in topics })

    /** How many topics the user deleted and so no longer records. */
    val blockedCount: Int get() = blocked.size

    fun all(): List<ObservedTopic> = topics.values.toList()

    operator fun get(id: String): ObservedTopic? = topics[id]

    /**
     * The existing topics shown to the model, [limit] in total, all picked from high to low by strength x retention: first those confirmed by [packageName] (the app of this batch), taking at most two thirds of the places;
     * the remaining places go to the strongest of the rest (whichever app; when this app's own do not fill its share, the places also go here).
     * The model can only cite what it can see: when the pool has far more topics than [limit], picking by strength alone would mostly leave out the topic this app pushed before,
     * and when it pushes the same thing again, the model could only start another one with a nearly identical wording. The same app mostly pushes the same subjects, so its own are given first;
     * but not all to it: an app with many topics (such as a chat app) should not push out all the strong topics of other apps - the same subject also comes from other apps.
     */
    fun strongest(
        nowMs: Long,
        limit: Int = LearnTuning.EXISTING_MAX,
        includeSensitive: Boolean = false,
        packageName: String? = null,
    ): List<ObservedTopic> {
        val byScore = topics.values.filter { includeSensitive || !it.sensitive }.sortedByDescending { it.score(nowMs) }
        val own = if (packageName == null) emptyList() else byScore.filter { packageName in it.evidence }.take(limit * 2 / 3)
        val ownIds = own.mapTo(HashSet()) { it.id }
        return own + byScore.filter { it.id !in ownIds }.take(limit - own.size)
    }

    /** The statistics after applying one result. [byEvent]: index in this batch -> the topic id it was put under. [blocked]: how many new topics were not accepted because the user had deleted them. */
    data class Applied(val byEvent: Map<Int, Set<String>>, val applied: Int, val missing: Int, val blocked: Int = 0)

    /**
     * Applies one batch's summary to the pool. [packageName] is the app of this batch (the batches are split by us), and evidence is recorded only under it.
     * A cited topic that the user deleted during the request is dropped and not revived; one the user merged into another counts as citing that one.
     * A new topic with the same kind and the same name (case, full/half width, whitespace ignored) as an existing one counts as citing it; one with no same name whose name the user merged away (whichever kind) counts as citing the one it was merged into;
     * one that is neither but whose name the user deleted before (whichever kind it was then) is not accepted.
     * The same notification counts only once towards opened/swiped-away for the same topic.
     *
     * One reply records at most one day of evidence for a topic: when several summarised items fall on the same topic they are merged, and recorded on the day the newest of the notifications they cite was posted.
     * So a batch that crosses midnight (last night's and this morning's received after unlocking in the morning) cannot make a topic "established" on a single judgement. The day taken is the day the notification was posted, not the day of the judgement.
     */
    fun apply(
        packageName: String,
        events: List<LearnEvent>,
        signals: List<LearnSignal>,
        nowMs: Long,
        zone: ZoneId,
        allowSensitive: Boolean = false,
    ): Applied {
        // for each topic in this round, the notifications (indexes) that cite it, and whether any of them marked it sensitive
        val cites = LinkedHashMap<String, LinkedHashSet<Int>>()
        val flagged = HashSet<String>()
        var applied = 0
        var missing = 0
        var refused = 0
        for (s in signals) {
            val cited = s.events.distinct().filter { it in events.indices }
            if (cited.isEmpty()) continue
            // when "sensitive-category inference" is off: a new topic marked sensitive is not accepted, and an existing sensitive topic gets no evidence (the switch at the moment the result is applied is used)
            if (!allowSensitive && s.sensitive) { missing++; continue }
            val id = when {
                s.topicId != null -> (moved[s.topicId] ?: s.topicId).takeIf { it in topics }
                // first recognise an existing topic with the same name (kept ones are used as usual), then names the user merged away; only when a new one must be started is it checked whether the user deleted this name
                s.newKind != null && s.newLabel != null -> findSame(s.newKind, s.newLabel)?.id
                    ?: aliases[fingerprint(s.newLabel)]?.takeIf { it in topics }
                    ?: if (fingerprint(s.newLabel) in blocked) { refused++; continue } else create(s.newKind, s.newLabel, s.sensitive, nowMs)
                else -> null
            }
            if (id == null || (!allowSensitive && topics.getValue(id).sensitive)) { missing++; continue }
            cites.getOrPut(id) { LinkedHashSet() } += cited
            if (s.sensitive) flagged += id
            applied++
        }
        val byEvent = HashMap<Int, MutableSet<String>>()
        for ((id, cited) in cites) {
            val t = topics.getValue(id)
            val seen = cited.maxOf { events[it].postedAtMs }.coerceAtMost(nowMs)
            topics[id] = t.copy(
                evidence = addDays(t.evidence, packageName, listOf(dayOf(seen, zone))),
                lastSeenMs = maxOf(t.lastSeenMs, seen),
                opened = t.opened + cited.count { events[it].outcome == LearnOutcome.Opened },
                dismissed = t.dismissed + cited.count { events[it].outcome == LearnOutcome.Dismissed },
                sensitive = t.sensitive || id in flagged,
            )
            cited.forEach { byEvent.getOrPut(it) { HashSet() } += id }
        }
        maintain(nowMs)
        // topics dropped during tidying are no longer pointed to
        return Applied(byEvent.mapValues { (_, ids) -> ids.filterTo(HashSet()) { it in topics } }, applied, missing, refused)
    }

    /**
     * A summarised notification was opened/swiped away only later: this is added to the topic it was put under. Returns true if anything changed.
     * When "sensitive-category inference" is off ([allowSensitive] is false) sensitive topics are not touched: off means nothing more is added to them.
     */
    fun addOutcome(ids: Set<String>, outcome: LearnOutcome, allowSensitive: Boolean = false): Boolean {
        var changed = false
        for (id in ids) {
            val t = topics[id] ?: continue
            if (t.sensitive && !allowSensitive) continue
            topics[id] = when (outcome) {
                LearnOutcome.Opened -> t.copy(opened = t.opened + 1)
                LearnOutcome.Dismissed -> t.copy(dismissed = t.dismissed + 1)
                LearnOutcome.None -> continue
            }
            changed = true
        }
        return changed
    }

    /** Tidying: those with retention below [LearnTuning.FORGET_BELOW] are dropped; when there are more than [LearnTuning.POOL_CAP], those with the lowest strength x retention are dropped. Returns the dropped ids. */
    fun maintain(nowMs: Long): Set<String> {
        val dropped = HashSet<String>()
        topics.values.filter { it.retention(nowMs) < LearnTuning.FORGET_BELOW }.forEach { dropped += it.id }
        dropped.forEach(topics::remove)
        if (topics.size > LearnTuning.POOL_CAP) {
            topics.values.sortedBy { it.score(nowMs) }.take(topics.size - LearnTuning.POOL_CAP).forEach {
                dropped += it.id
                topics.remove(it.id)
            }
        }
        return dropped
    }

    /** The user deletes one: topics with the same name are also not recorded afterwards (only the fingerprint of the name is recorded); the names merged into it likewise. */
    fun delete(id: String): Boolean {
        val t = topics.remove(id) ?: return false
        // its own name goes last (when the list is full the earliest is dropped first)
        val names = aliases.filterValues { it == id }.keys + fingerprint(t.label)
        for (f in names) {
            // this name is no longer anyone's alias (also when another topic with the same name was merged away before: the later decision counts)
            aliases.remove(f)
            blocked.remove(f)
            blocked += f
        }
        while (blocked.size > LearnTuning.TOPIC_BLOCKED_CAP) blocked.remove(blocked.first())
        return true
    }

    /**
     * The user merges [fromId] into [intoId]: the two are really the same thing (the model started another with a different wording). After merging only [intoId] is left, with its name and kind;
     * evidence is merged by "app x day" (a day of the same app that both sides have counts once), the opened and swiped-away counts are added (a notification counted on both sides is counted one extra time,
     * which cannot be told apart and is left alone), if either is sensitive it counts as sensitive (it only gets stricter), and the earliest and the latest appearance times are taken from the two sides.
     * The name of [fromId] is recorded as an alias (see the class comment); names merged into [fromId] earlier are changed to point to [intoId].
     * When the two are the same one, or one is already gone (the page shows an earlier state), it does nothing and returns false. It cannot be undone: there is no reverse operation.
     */
    fun merge(fromId: String, intoId: String): Boolean {
        if (fromId == intoId) return false
        val from = topics[fromId] ?: return false
        val into = topics[intoId] ?: return false
        topics.remove(fromId)
        val union = LinkedHashMap<String, List<Long>>()
        for (pkg in into.evidence.keys + from.evidence.keys) {
            union[pkg] = (into.evidence[pkg].orEmpty() + from.evidence[pkg].orEmpty()).toSortedSet().toList().takeLast(LearnTuning.DAYS_PER_APP)
        }
        // when there are too many apps, keep those that appeared most recently
        val kept = union.entries.sortedByDescending { it.value.lastOrNull() ?: Long.MIN_VALUE }.take(LearnTuning.APPS_PER_TOPIC).map { it.key }.toSet()
        topics[intoId] = into.copy(
            firstSeenMs = minOf(into.firstSeenMs, from.firstSeenMs),
            lastSeenMs = maxOf(into.lastSeenMs, from.lastSeenMs),
            evidence = union.filterKeys { it in kept },
            opened = into.opened + from.opened,
            dismissed = into.dismissed + from.dismissed,
            sensitive = into.sensitive || from.sensitive,
        )
        // aliases whose target topic is gone are removed at this time; those merged into from earlier are changed to point to into
        aliases.values.removeAll { it != fromId && it !in topics }
        aliases.replaceAll { _, id -> if (id == fromId) intoId else id }
        val f = fingerprint(from.label)
        aliases.remove(f)
        aliases[f] = intoId
        blocked.remove(f)
        while (aliases.size > LearnTuning.TOPIC_MERGED_CAP) aliases.remove(aliases.keys.first())
        moved.replaceAll { _, id -> if (id == fromId) intoId else id }
        moved[fromId] = intoId
        return true
    }

    /** Allows deleted topics again (all at once). */
    fun allowAgain(): Boolean {
        if (blocked.isEmpty()) return false
        blocked.clear()
        return true
    }

    /** Clear all: this is starting over, and is not recorded into "no longer record" (what is already recorded stays); merged-away names are no longer remembered either. */
    fun clear() {
        topics.clear()
        aliases.clear()
        moved.clear()
    }

    /** Deletes all sensitive topics (the user turned off "sensitive-category inference" and chose to delete). Returns the deleted ids. */
    fun deleteSensitive(): Set<String> {
        val ids = topics.values.filter { it.sensitive }.map { it.id }.toSet()
        ids.forEach(topics::remove)
        return ids
    }

    /** Removes all evidence of one app; topics left with no evidence are deleted. Returns the deleted topic ids. */
    fun clearApp(packageName: String): Set<String> {
        val dropped = HashSet<String>()
        for (t in topics.values.toList()) {
            if (packageName !in t.evidence) continue
            val left = t.evidence - packageName
            if (left.isEmpty()) {
                topics.remove(t.id)
                dropped += t.id
            } else {
                topics[t.id] = t.copy(evidence = left)
            }
        }
        return dropped
    }

    private fun findSame(kind: TopicKind, label: String): ObservedTopic? {
        val n = normalize(label)
        return topics.values.firstOrNull { it.kind == kind && normalize(it.label) == n }
    }

    private fun create(kind: TopicKind, label: String, sensitive: Boolean, nowMs: Long): String {
        var id = newId()
        while (id in topics) id = newId()
        topics[id] = ObservedTopic(id, kind, label, firstSeenMs = nowMs, lastSeenMs = nowMs, sensitive = sensitive)
        return id
    }

    companion object {
        /** The id of a new topic: `k` plus 12 random hexadecimal digits. */
        fun randomId(): String = "k" + UUID.randomUUID().toString().replace("-", "").take(12)

        private val SPACES = Regex("[\\s\\p{Z}\\u200B\\uFEFF]+")

        /** The fingerprint of a topic name: computed from the name after [normalize], independent of kind. It is stored instead of the name: what the user deleted should not be kept as it was. */
        fun fingerprint(label: String): String = NoticeDedup.idOf("topic:" + normalize(label))

        /**
         * The other topics listed for the user to pick from when merging: those whose name is similar to [of] come first (the more identical adjacent character pairs, the earlier; the one to merge is mostly the one with a similar wording,
         * and when there are many topics people should not have to scroll from the top), the rest from high to low by strength x retention.
         */
        fun mergeCandidates(of: ObservedTopic, all: List<ObservedTopic>, nowMs: Long): List<ObservedTopic> {
            val pairs = pairsOf(of.label)
            return all.filter { it.id != of.id }
                .sortedWith(compareByDescending<ObservedTopic> { t -> pairsOf(t.label).count { it in pairs } }.thenByDescending { it.score(nowMs) })
        }

        private fun pairsOf(label: String): Set<String> = normalize(label).windowed(2).toSet()

        /** For comparing topic names: full/half width and compatibility characters are unified, case is ignored, whitespace is not counted. */
        fun normalize(label: String): String =
            SPACES.replace(Normalizer.normalize(label, Normalizer.Form.NFKC).lowercase(Locale.ROOT), "")

        fun dayOf(ms: Long, zone: ZoneId): Long = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay()

        /** Adds this app's days (de-duplicated, ascending, only the latest [LearnTuning.DAYS_PER_APP] days are kept); when there are too many apps the one that has not appeared for the longest is dropped. */
        internal fun addDays(evidence: Map<String, List<Long>>, packageName: String, days: List<Long>): Map<String, List<Long>> {
            val merged = (evidence[packageName].orEmpty() + days).toSortedSet().toList().takeLast(LearnTuning.DAYS_PER_APP)
            val out = LinkedHashMap(evidence)
            out[packageName] = merged
            while (out.size > LearnTuning.APPS_PER_TOPIC) {
                val stalest = out.entries.filter { it.key != packageName }.minByOrNull { it.value.lastOrNull() ?: Long.MIN_VALUE } ?: break
                out.remove(stalest.key)
            }
            return out
        }
    }
}

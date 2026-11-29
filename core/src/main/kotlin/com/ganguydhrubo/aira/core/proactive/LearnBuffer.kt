package com.ganguydhrubo.aira.core.proactive

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the user did with this system notification: seen by us from the system itself (the listener's removal reason), not written in the notification. */
enum class LearnOutcome {
    /** Still in the shade, or cleared together by "clear all" (says nothing). */
    None,
    /** Opened. */
    Opened,
    /** Swiped away individually. */
    Dismissed,
}

/**
 * A notification kept waiting to be summarised. [title] and [text] are the cleaned notification text (written by a third party, untrusted); once summarised ([state] is Done) they are emptied,
 * leaving only the topics it was filed under ([topics]), so that an open/swipe arriving later can still be counted for those topics.
 * [sig] is a fingerprint of the text under this key at that time (first 8 bytes of SHA-256; the text is cleared after summarising, so only this can be compared); the same text under the same key
 * is recorded only once within [LearnTuning.REPEAT_WINDOW_MS].
 */
data class LearnEvent(
    val seq: Long,
    val key: String,
    val packageName: String,
    val postedAtMs: Long,
    val title: String,
    val text: String,
    val outcome: LearnOutcome = LearnOutcome.None,
    val state: State = State.Pending,
    val topics: Set<String> = emptySet(),
    val sig: Long = 0,
    /** Whether this notification comes from a group chat (true) or a private chat (false); null when it cannot be told (see [NoticeRecord.group]). Split out by us from the notification's form, not said by the model. */
    val group: Boolean? = null,
    /** When this text last appeared (a verbatim repost counts): it must reappear after enough time to count as a new occurrence (see [LearnTuning.REPEAT_WINDOW_MS]). */
    val seenAtMs: Long = postedAtMs,
    /** [title] is a speaker, not the conversation name (see [NoticeRecord.titleIsSpeaker]): not used to identify a contact. */
    val titleIsSpeaker: Boolean = false,
) {
    enum class State { Pending, Sending, Done }
}

/**
 * Event buffer for summarising: in memory only (lost with the process, which is acceptable: summarising is only gathering statistics), separate from the inbox —
 * events here remain after the inbox record is opened or swiped away. At most [capacity]; when full, drops the oldest already-summarised first, then the oldest waiting (never ones being sent).
 * Not thread-safe: always called on the serial coroutine of ProactiveRuntime; the UI only reads [state].
 */
class LearnBuffer(private val capacity: Int = LearnTuning.BUFFER_CAP) {
    /** Numbers for the UI: how many are kept in total and how many are waiting to be summarised. */
    data class Summary(val total: Int = 0, val pending: Int = 0)

    private val events = ArrayList<LearnEvent>()
    /** A key just recognised as a status display, whose events were removed (see [forgetKey]): when it is opened or swiped, do not look back. */
    private val withdrawn = HashSet<String>()
    private var seq = 0L
    private val mutable = MutableStateFlow(Summary())
    val state: StateFlow<Summary> = mutable.asStateFlow()

    /**
     * The inbox accepted one (already cleaned). The same title and body under the same key are recorded only once within [LearnTuning.REPEAT_WINDOW_MS]
     * (after a longer gap it is a new occurrence, e.g. the same sentence sent again the next day); an empty one is not recorded. Returns true when recorded.
     *
     * [newMessages] are the messages in this notification's message list seen for the first time now (conversation-style notifications; see [NoticeDedup.admit]): when present,
     * the sentence used for summarising is those (oldest to newest, keeping the newest when they do not fit), not the notification body — the body is often empty or only the last line,
     * and if only the body were used, the first few sentences accumulated during a lock would never be summarised. The decision and the notification original also look at the message list.
     */
    fun capture(record: NoticeRecord, newMessages: List<NoticeMessage> = emptyList()): Boolean {
        val title = NoticeFilter.clean(record.title, LearnTuning.TITLE_MAX)
        val text = NoticeFilter.clean(if (newMessages.isEmpty()) record.said else lines(newMessages), LearnTuning.TEXT_MAX)
        if (title.isEmpty() && text.isEmpty()) return false
        val sig = fingerprint(title + "\u0000" + text)
        // Same text: if it is soon after its last appearance it is only a repost (an unattended notification reposted over and over by an app must not count every half day), just record "appeared again";
        // one appearing after being quiet long enough is a new occurrence
        val i = events.indexOfLast { it.key == record.key && it.sig == sig }
        if (i >= 0 && kotlin.math.abs(record.postedAtMs - events[i].seenAtMs) < LearnTuning.REPEAT_WINDOW_MS) {
            events[i] = events[i].copy(seenAtMs = maxOf(events[i].seenAtMs, record.postedAtMs))
            return false
        }
        withdrawn.remove(record.key)
        events += LearnEvent(
            ++seq, record.key, record.packageName, record.postedAtMs, title, text, sig = sig, group = record.group,
            titleIsSpeaker = record.titleIsSpeaker,
        )
        evict()
        publish()
        return true
    }

    /** Merges several messages into one sentence (with who said it, oldest to newest): at most [LearnTuning.NEW_LINES_MAX] messages and [LearnTuning.TEXT_MAX] characters in total, keeping the newest when they do not fit. */
    private fun lines(messages: List<NoticeMessage>): String {
        val picked = ArrayList<String>()
        var chars = 0
        for (m in messages.asReversed()) {
            if (picked.size >= LearnTuning.NEW_LINES_MAX) break
            val line = NoticeFilter.clean(listOfNotNull(m.sender, m.text).joinToString(": "), LearnTuning.TEXT_MAX)
            if (line.isEmpty()) continue
            val cost = line.length + if (picked.isEmpty()) 0 else LINE_BREAK.length
            if (picked.isNotEmpty() && chars + cost > LearnTuning.TEXT_MAX) break
            picked += line
            chars += cost
        }
        return picked.asReversed().joinToString(LINE_BREAK)
    }

    /**
     * The system says this notification was opened/swiped: recorded on the newest event of this key (the user tapped the text now in the shade), only once.
     * If that event was already summarised, returns the topics it was filed under (the caller adds them to the topic pool); otherwise returns empty.
     */
    fun outcome(key: String, outcome: LearnOutcome): Set<String> {
        // The one handled is a status display: its events were already removed, and looking back would only find an earlier unrelated notification under the same key and credit this open/swipe to that topic
        if (withdrawn.remove(key)) return emptySet()
        if (outcome == LearnOutcome.None) return emptySet()
        val i = events.indexOfLast { it.key == key }
        if (i < 0) return emptySet()
        val e = events[i]
        if (e.outcome != LearnOutcome.None) return emptySet()
        events[i] = e.copy(outcome = outcome)
        return if (e.state == LearnEvent.State.Done) e.topics else emptySet()
    }

    /**
     * Which app to send now: only waiting events of apps accepted by [eligible]; it is due when [LearnTuning.DUE_COUNT] are gathered, or the oldest has passed
     * [LearnTuning.DUE_AGE_MS]. When several are due, the one with the oldest goes first. Null when none is due.
     */
    fun due(nowMs: Long, eligible: (String) -> Boolean): String? = events
        .filter { it.state == LearnEvent.State.Pending && eligible(it.packageName) }
        .groupBy { it.packageName }
        .filter { (_, list) -> list.size >= LearnTuning.DUE_COUNT || nowMs - list.minOf { it.postedAtMs } >= LearnTuning.DUE_AGE_MS }
        .minByOrNull { (_, list) -> list.minOf { it.postedAtMs } }
        ?.key

    val pendingCount: Int get() = events.count { it.state == LearnEvent.State.Pending }

    /**
     * This key is in fact a status display reposted over and over (see [LiveUpdates]): removes the ones received from [sinceMs] that have not been sent for summarising.
     * Earlier ones and the batch being sent are left alone (the caller cancels the one being sent first). Returns true if anything was removed.
     * An open/swipe of this notification afterwards is not feedback on any topic (see [outcome]), until a new one is accepted under this key.
     */
    fun forgetKey(key: String, sinceMs: Long): Boolean {
        withdrawn += key
        // Remove only what came in during this repost spell: many apps share one notification key for all pushes, and an earlier normal notification under the same key must not be lost with them
        val gone = events.removeAll { it.key == key && it.state == LearnEvent.State.Pending && it.postedAtMs >= sinceMs }
        if (gone) publish()
        return gone
    }

    /** Opens a batch: this app's oldest waiting events, at most [LearnTuning.BATCH_MAX], marked as being sent. */
    fun begin(packageName: String): List<LearnEvent> {
        check(events.none { it.state == LearnEvent.State.Sending }) { "a batch is already in flight" }
        val picked = events.filter { it.state == LearnEvent.State.Pending && it.packageName == packageName }
            .sortedWith(compareBy({ it.postedAtMs }, { it.seq }))
            .take(LearnTuning.BATCH_MAX)
            .map { it.seq }.toSet()
        events.replaceAll { if (it.seq in picked) it.copy(state = LearnEvent.State.Sending) else it }
        publish()
        return sending()
    }

    /** How the batch being sent looks now (opens/swipes may have arrived after sending), in the order sent. */
    fun sending(): List<LearnEvent> = events.filter { it.state == LearnEvent.State.Sending }
        .sortedWith(compareBy({ it.postedAtMs }, { it.seq }))

    /** This batch was not sent (cancelled by lock, budget used up, switch changed): back to waiting as before. */
    fun abort() {
        events.replaceAll { if (it.state == LearnEvent.State.Sending) it.copy(state = LearnEvent.State.Pending) else it }
        publish()
    }

    /** This batch failed (timeout, model error, reply unreadable): dropped, not retried. Returns how many were dropped. */
    fun fail(): Int {
        val before = events.size
        events.removeAll { it.state == LearnEvent.State.Sending }
        publish()
        return before - events.size
    }

    /** This batch was summarised: records the topics each was filed under by seq, text cleared. */
    fun finish(topicsBySeq: Map<Long, Set<String>>) {
        events.replaceAll {
            if (it.state != LearnEvent.State.Sending) it
            else it.copy(state = LearnEvent.State.Done, title = "", text = "", topics = topicsBySeq[it.seq].orEmpty())
        }
        publish()
    }

    /** Topic [from] was merged into [into] by the user: events pointing at it now point at that one (opens/swipes arriving later count for that one). */
    fun remapTopic(from: String, into: String) {
        events.replaceAll { if (from in it.topics) it.copy(topics = it.topics - from + into) else it }
    }

    /** A topic was deleted: events no longer point at it. */
    fun forgetTopics(ids: Set<String>) {
        if (ids.isEmpty()) return
        events.replaceAll { if (it.topics.any(ids::contains)) it.copy(topics = it.topics - ids) else it }
    }

    /** Events of apps no longer accepted (unticked, not summarised from) are removed too; the batch being sent is left alone (the caller cancels it first). */
    fun purge(keep: (String) -> Boolean) {
        if (events.removeAll { it.state != LearnEvent.State.Sending && !keep(it.packageName) }) publish()
    }

    fun clear() {
        events.clear()
        publish()
    }

    private fun evict() {
        while (events.size > capacity) {
            val i = events.indexOfFirst { it.state == LearnEvent.State.Done }
                .takeIf { it >= 0 } ?: events.indexOfFirst { it.state == LearnEvent.State.Pending }
            if (i < 0) break
            events.removeAt(i)
        }
    }

    private fun publish() {
        mutable.value = Summary(events.size, pendingCount)
    }

    private companion object {
        /** Separator between two messages when merged into one sentence (cleaning merges line breaks into spaces, so no line break is used). */
        const val LINE_BREAK = " / "

        /** Text fingerprint: first 8 bytes of SHA-256 (with the 32-bit hashCode, two different sentences like "Aa" and "BB" would collide). In memory only. */
        fun fingerprint(s: String): Long {
            val d = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
            var out = 0L
            for (i in 0 until 8) out = (out shl 8) or (d[i].toLong() and 0xff)
            return out
        }
    }
}

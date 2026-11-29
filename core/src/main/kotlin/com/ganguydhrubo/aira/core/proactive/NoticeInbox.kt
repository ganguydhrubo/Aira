package com.ganguydhrubo.aira.core.proactive

import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One piece of text the same notification (same key) showed over time; [atMs] is when it was posted. */
data class NoticeLine(val title: String, val text: String, val atMs: Long)

/**
 * Inbox: in memory only, at most [capacity] records; when full the oldest is dropped. An update to the same notification key keeps only the latest (moved to the newest position).
 * Some chat apps re-post the same notification for every new line, only changing the body, without a messaging-style message list:
 * for these, the different texts seen over time are also kept by key (oldest to newest, at most [historyLimit] pieces, one equal to the previous piece is not kept), so earlier lines are not overwritten.
 * A notification with a message list already carries the earlier messages, so nothing extra is kept for it.
 * Two counters for the current day are also kept: received (passed the allow-list) and kept (passed filtering and de-duplication and entered the inbox); they restart from zero on a new day.
 */
class NoticeInbox(
    private val capacity: Int = DEFAULT_CAPACITY,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val historyLimit: Int = HISTORY_LIMIT,
) {
    /**
     * [records] oldest to newest, each is the latest state of its key; [day] is the day the counters belong to (epoch day of the local date).
     * [history] gives, by key, the texts seen over time for notifications without a message list (oldest to newest, the last piece is the record's current text).
     */
    data class Snapshot(
        val records: List<NoticeRecord>,
        val day: Long,
        val received: Int,
        val kept: Int,
        val history: Map<String, List<NoticeLine>> = emptyMap(),
    )

    private val records = LinkedHashMap<String, NoticeRecord>()
    private val history = HashMap<String, List<NoticeLine>>()
    private var day = today()
    private var received = 0
    private var kept = 0
    private val mutable = MutableStateFlow(Snapshot(emptyList(), day, 0, 0))
    val state: StateFlow<Snapshot> = mutable.asStateFlow()

    /** A notification that passed the allow-list arrived (whether or not it is kept later). */
    @Synchronized fun noteReceived() {
        rollDay()
        received++
        publish()
    }

    /** Adds a record that has been filtered and de-duplicated. */
    @Synchronized fun add(record: NoticeRecord) {
        rollDay()
        kept++
        records.remove(record.key)
        records[record.key] = record
        remember(record)
        while (records.size > capacity) records.remove(records.keys.first())
        dropOrphanHistory()
        publish()
    }

    /** A notification the user has already seen (opened or swiped away). */
    @Synchronized fun remove(key: String) {
        history.remove(key)
        if (records.remove(key) != null) publish()
    }

    /**
     * Compares with the notification shade: [active] is the keys of all notifications currently in the shade; records not in it are dropped (handled by the user while the screen was locked, withdrawn by the app,
     * or timed out - the listener was unbound during that time and did not get the removal callback). Returns how many were dropped. Only compare against a shade that was read successfully: a failed read is not "empty".
     */
    @Synchronized fun retainKeys(active: Set<String>): Int {
        val gone = records.keys.filter { it !in active }
        if (gone.isEmpty()) return 0
        gone.forEach { records.remove(it); history.remove(it) }
        publish()
        return gone.size
    }

    /** When an app is no longer ticked, its records are dropped too. */
    @Synchronized fun removePackages(keep: (String) -> Boolean) {
        if (records.values.removeAll { !keep(it.packageName) }) {
            dropOrphanHistory()
            publish()
        }
    }

    @Synchronized fun clear() {
        records.clear()
        history.clear()
        publish()
    }

    @Synchronized fun snapshot(): Snapshot {
        rollDay()
        publish()
        return mutable.value
    }

    /** A notification with a message list keeps no extra history (and earlier history is dropped); one equal to the previous text is not kept; only the latest [historyLimit] pieces are kept. */
    private fun remember(record: NoticeRecord) {
        if (record.messages.isNotEmpty()) {
            history.remove(record.key)
            return
        }
        val before = history[record.key].orEmpty()
        val last = before.lastOrNull()
        // in a group, each piece carries who said it (see [NoticeRecord.said])
        if (last != null && last.title == record.title && last.text == record.said) return
        history[record.key] = (before + NoticeLine(record.title, record.said, record.postedAtMs)).takeLast(historyLimit)
    }

    /** When a record is gone (squeezed out when full, or removed by package name), its text history is not kept either. */
    private fun dropOrphanHistory() {
        history.keys.retainAll(records.keys)
    }

    private fun today(): Long = Instant.ofEpochMilli(clock()).atZone(zone()).toLocalDate().toEpochDay()

    private fun rollDay() {
        val now = today()
        if (now != day) { day = now; received = 0; kept = 0 }
    }

    private fun publish() {
        mutable.value = Snapshot(records.values.toList(), day, received, kept, HashMap(history))
    }

    companion object {
        const val DEFAULT_CAPACITY = 200
        const val HISTORY_LIMIT = 10
    }
}

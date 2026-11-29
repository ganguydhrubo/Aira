package com.ganguydhrubo.aira.core.proactive

import kotlinx.serialization.Serializable

/**
 * A piece of notification text that was received. [title] is the conversation name (a person or group, or something like "payment notice"), [sender] is the speaker in a group (null if none),
 * [text] is that line. All the text is written by other apps and other people.
 *
 * [keyId] is the hash of the notification key ([NoticeDedup.idOf], the original key cannot be recovered), [sig] is the fingerprint of this piece of content, [styled] says it came from a messaging-style notification:
 * these three are only used to tell whether "this piece of this notification was already recorded", and are still recognised after being saved and restarted.
 */
@Serializable
data class NoticeEntry(
    val packageName: String,
    val atMs: Long,
    val title: String,
    val sender: String? = null,
    val text: String,
    val keyId: String = "",
    val sig: Int = 0,
    val styled: Boolean = false,
    /** This piece has already been through the segment summary (level 1, see [NoticeNotes]); one where the summary failed also counts as done and is not sent again. */
    val noted: Boolean = false,
    /** Group chat (true), private chat (false), null if it cannot be told (see [NoticeRecord.group]). */
    val group: Boolean? = null,
)

/**
 * What the notification journal looks like when saved: [sinceMs] is when this copy started recording, [entries] oldest to newest;
 * [cutMs] is the time of the latest piece among those squeezed out because the count was full (0 if nothing was ever squeezed out).
 */
@Serializable
data class NoticeJournalData(val version: Int = 1, val sinceMs: Long, val entries: List<NoticeEntry> = emptyList(), val cutMs: Long = 0)

/**
 * Notification journal (level 0 of the daily message summary): every piece of incoming notification text is recorded by time (already through the allow-list, filtering, de-duplication, cleaning and splitting).
 * Unlike [NoticeInbox], what is here stays after the user opens or swipes away the notification - "what did I receive today" reads from it.
 *
 * Pure logic, not thread-safe (used on the single serial coroutine of ProactiveRuntime). Whether and when to save to disk is decided by the caller ([data] gives the shape to save,
 * and what is given back at construction continues from last time). Notifications are not read while the screen is locked (after unlocking only those still in the shade can be filled in), so [sinceMs] records when this copy started recording,
 * and whoever reads it must say clearly "from what time, possibly incomplete".
 *
 * Only the latest [keepMs] is kept ([expire]; someone must call it even when no new notification arrives), at most [capacity] entries, the oldest is dropped when full.
 *
 * The same content in the same notification is recorded only once: a messaging-style notification carries the previous messages on every re-post, recognised by (who said it, text, time);
 * other notifications (some chat apps re-post the same notification for each new line) are recognised by conversation name, speaker and body, and one equal to the previous one of this notification is not recorded.
 * The basis for recognising ([NoticeEntry.keyId], [NoticeEntry.sig]) is saved with the entry, so after a restart the same notification re-posted unchanged is not recorded again.
 */
class NoticeJournal(
    data: NoticeJournalData? = null,
    private val capacity: Int = CAPACITY,
    private val keepMs: Long = KEEP_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val entries = ArrayDeque<NoticeEntry>()

    /** When this copy started recording (first created, or the time of the last [clear]). */
    var sinceMs: Long = data?.sinceMs ?: clock()
        private set

    /** The time of the latest piece among those squeezed out because the count was full; 0 if nothing was ever squeezed out. */
    private var cutMs: Long = data?.cutMs ?: 0L

    /** From when this copy is complete: the time it started recording, or, if older entries were squeezed out when full, after the ones that were squeezed out. */
    val completeSinceMs: Long get() = maxOf(sinceMs, cutMs)

    /**
     * Whether the loaded copy had entries past the retention period (already removed from memory when built). If so they are still in the file:
     * the reader must save at once, otherwise [expire] will never report "changed" again and the expired original text would stay in the file.
     */
    val expiredOnLoad: Boolean

    init {
        expiredOnLoad = if (data != null) {
            entries.addAll(data.entries)
            expire()
        } else false
    }

    val size: Int get() = entries.size

    fun data(): NoticeJournalData = NoticeJournalData(sinceMs = sinceMs, entries = entries.toList(), cutMs = cutMs)

    /** Records the new content of one cleaned, split record. Returns how many pieces were newly recorded. */
    fun add(record: NoticeRecord): Int {
        val keyId = NoticeDedup.idOf(record.key)
        var added = 0
        if (record.messages.isNotEmpty()) {
            val seen = entries.filterTo(ArrayList()) { it.styled && it.keyId == keyId }
            for (m in record.messages) {
                if (m.text.isBlank()) continue
                val sig = listOf(m.sender, m.text, m.atMs).hashCode()
                // the fingerprint is only 32 bits, so two different lines can collide: on a collision compare the original text again (the journal keeps it), and only if really equal count it as recorded
                if (seen.any { it.sig == sig && it.sender == m.sender && it.text == m.text }) continue
                entries += NoticeEntry(
                    // the time a message carries is filled in by the app that posted the notification: if there is none use the notification's post time, and one later than the notification (filled in wrongly or on purpose into the future) is also replaced by the notification's time,
                    // otherwise it would never expire and would be counted in some future day
                    record.packageName, m.atMs.takeIf { NoticeDedup.trusted(it, record.postedAtMs) }?.coerceAtMost(record.postedAtMs) ?: record.postedAtMs, record.title, m.sender, m.text,
                    keyId = keyId, sig = sig, styled = true, group = record.group,
                )
                seen += entries.last()
                added++
            }
        } else if (record.title.isNotBlank() || record.text.isNotBlank()) {
            val sig = listOf(record.title, record.sender, record.text).hashCode()
            val last = entries.lastOrNull { !it.styled && it.keyId == keyId }
            // one equal to the previous one of this notification is not recorded (apps that re-post the same notification unchanged for each new line). "Equal" needs the original text to be really equal (the fingerprint is only 32 bits),
            // and not too far apart: one half a day or more later is a new occurrence (the same line sent again the next day) and is recorded, otherwise that day's summary would not have it
            val repeat = last != null && last.sig == sig && last.title == record.title && last.sender == record.sender &&
                last.text == record.text && record.postedAtMs - last.atMs < LearnTuning.REPEAT_WINDOW_MS
            if (!repeat) {
                entries += NoticeEntry(
                    record.packageName, record.postedAtMs, record.title, record.sender, record.text, keyId = keyId, sig = sig, group = record.group,
                )
                added++
            }
        }
        if (added > 0) {
            expire()
            while (entries.size > capacity) cutMs = maxOf(cutMs, entries.removeFirst().atMs)
        }
        return added
    }

    /** From [fromMs] (inclusive) to [toMs] (exclusive), oldest to newest. */
    fun between(fromMs: Long, toMs: Long): List<NoticeEntry> = entries.filter { it.atMs in fromMs until toMs }.sortedBy { it.atMs }

    /**
     * Which notifications a segment summary line ([DigestNote]) was written from: it only recorded the app, conversation name and start/end time, not which pieces - so what is given is
     * this app's notifications from [fromMs] to [toMs] (both inclusive); when [title] is not null only those of this conversation (compared by working out the conversation name from the title the same way as when the line was saved,
     * see [ContactIdentity.displayName]). It may have a few more pieces than were the basis at the time (those in the same period that were not cited). Oldest to newest.
     */
    fun around(packageName: String, title: String?, fromMs: Long, toMs: Long): List<NoticeEntry> = entries
        .filter { it.packageName == packageName && it.atMs in fromMs..toMs && (title == null || ContactIdentity.displayName(it.title) == title) }
        .sortedBy { it.atMs }

    // ---- what the segment summary (level 1) needs: which ones have not been summarised yet ----

    /** How many pieces have not been summarised yet. */
    val pendingCount: Int get() = entries.count { !it.noted }

    /**
     * Which app should be summarised now: only looks at apps accepted by [eligible] that still have un-summarised pieces; it is due when [dueCount] pieces have gathered, or the oldest piece is older than [dueAgeMs].
     * When several are due, the one with the oldest piece goes first. null if none is due. No timer: the caller asks when something happens.
     */
    fun due(nowMs: Long, eligible: (String) -> Boolean, dueCount: Int, dueAgeMs: Long): String? = entries
        .filter { !it.noted && eligible(it.packageName) }
        .groupBy { it.packageName }
        .filter { (_, list) -> list.size >= dueCount || nowMs - list.minOf { it.atMs } >= dueAgeMs }
        .minByOrNull { (_, list) -> list.minOf { it.atMs } }
        ?.key

    /** Whether there are un-summarised pieces (among apps accepted by [eligible]) from [fromMs] (inclusive) to [toMs] (exclusive): if so, the daily summary for this period waits. */
    fun hasPending(fromMs: Long, toMs: Long, eligible: (String) -> Boolean): Boolean =
        entries.any { !it.noted && it.atMs in fromMs until toMs && eligible(it.packageName) }

    /** This app's un-summarised pieces, oldest to newest, at most [limit]. */
    fun pending(packageName: String, limit: Int): List<NoticeEntry> =
        entries.filter { !it.noted && it.packageName == packageName }.sortedBy { it.atMs }.take(limit)

    /** [done] these pieces have been through the segment summary (whether it succeeded or not). Returns true if anything changed. */
    fun markNoted(done: List<NoticeEntry>): Boolean {
        if (done.isEmpty()) return false
        val ids = done.mapTo(HashSet()) { identity(it) }
        var changed = false
        for (i in entries.indices) {
            val e = entries[i]
            if (!e.noted && identity(e) in ids) {
                entries[i] = e.copy(noted = true)
                changed = true
            }
        }
        return changed
    }

    private fun identity(e: NoticeEntry) = listOf(e.packageName, e.keyId, e.sig, e.atMs, e.styled)

    /** Drops those past the retention period. Returns true if anything was dropped. Not only called when a new notification arrives: expired ones must be deleted even when there is none. */
    fun expire(): Boolean = removeBefore(clock() - keepMs)

    /** Drops those before [beforeMs] (past the retention period, or of a day that is already fully summarised). Returns true if anything was dropped. */
    fun removeBefore(beforeMs: Long): Boolean = entries.removeAll { it.atMs < beforeMs }

    /** When an app is no longer summarised (unticked, disabled, not summarised from it, or its data cleared), its records are dropped too. Returns true if anything was dropped. */
    fun removePackages(keep: (String) -> Boolean): Boolean = entries.removeAll { !keep(it.packageName) }

    /**
     * This key ([keyId] is the hash of the notification key) is really a status display that is re-posted again and again (see [LiveUpdates]): the pieces recorded from [sinceMs] that have not been through the segment summary are dropped.
     * Earlier ones (earlier normal notifications on the same key) and ones already summarised are not touched (the line is already written, and the original text stays as its basis). Returns true if anything was dropped.
     */
    fun removeKey(keyId: String, sinceMs: Long, untilMs: Long = Long.MAX_VALUE): Boolean =
        entries.removeAll { it.keyId == keyId && !it.noted && it.atMs in sinceMs..untilMs }

    /** Which apps' original notification text is kept now (package names only, no content). */
    fun packages(): Set<String> = entries.mapTo(LinkedHashSet()) { it.packageName }

    /** Clears everything and starts recording again from now. */
    fun clear() {
        entries.clear()
        sinceMs = clock()
        cutMs = 0L
    }

    companion object {
        const val CAPACITY = 2_000
        /** How long the original text is kept: today and yesterday. */
        const val KEEP_MS = 48 * 3_600_000L
    }
}

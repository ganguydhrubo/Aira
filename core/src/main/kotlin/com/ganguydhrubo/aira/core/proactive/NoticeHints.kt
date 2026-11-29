package com.ganguydhrubo.aira.core.proactive

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One "worth reminding": what the record looks like when triaged as [TriageDecision.Surface], and the reason the model wrote. The text all comes from the notification (and the model), and is shown only as plain text.
 * [seen] means the user opened the reminder and it has been written into the reminder conversation.
 */
data class NoticeHint(
    val key: String,
    val packageName: String,
    val postedAtMs: Long,
    val title: String,
    val text: String,
    val reason: String,
    val seen: Boolean = false,
)

/** The user's reaction to reminders, counted per app (in memory only, for now only shown, affects no behaviour). */
data class HintFeedback(
    /** Opened (seen) while the reminder was still there. */
    val seen: Int = 0,
    /** Before the reminder was opened, the user opened or swiped away that notification in the shade. */
    val dismissedUnseen: Int = 0,
)

/**
 * The "worth reminding, not yet seen" ones: pure logic, in memory only, touches nothing outside notifications.
 *
 * Fed by [sync] with inbox records and triage results (only ones whose post time matches and that were judged worth reminding count); [list] is the reminders still in the inbox (newest first, at most [limit]),
 * [unseen] is how many of them are not yet seen (the number on the capsule).
 * - Opening reminders ([markSeen]): the ones written into the reminder conversation are marked seen, the count goes to zero; they stay in [list] (for the count on the proactive page).
 * - When a record is gone from the inbox (the user opened or swiped the notification, the app is no longer ticked, the feature is off), its reminder goes with it; if the user opened or swiped it, it is first noted through [dismissed].
 * - Triage off ([sync]'s triageOn is false): the list is cleared; the record of how far it was seen is kept, so when turned on again the seen ones do not reappear.
 * - Feedback counts ([State.feedback]) follow the process and are not cleared when the feature is off (for now only two numbers shown on the proactive page).
 * - The same key judged worth reminding again: after being seen, it counts as new only if the notification's post time is newer than the one seen.
 * - A notification updated and the new one not yet judged (or the judgement failed): the original is kept for now; once judged and not worth reminding, it is removed.
 * - Over [limit], the oldest is pushed out, not counted, and does not reappear (unless that notification updates again and is again judged worth reminding).
 */
class NoticeHints(private val limit: Int = LIMIT) {
    data class State(val list: List<NoticeHint> = emptyList(), val feedback: Map<String, HintFeedback> = emptyMap()) {
        val unseen: Int get() = list.count { !it.seen }
        val seenTotal: Int get() = feedback.values.sumOf { it.seen }
        val dismissedUnseenTotal: Int get() = feedback.values.sumOf { it.dismissedUnseen }
    }

    private val items = HashMap<String, NoticeHint>()
    /** The post time seen for each key: a notification under the same key that is not newer than it no longer counts as a new reminder. */
    private val acked = HashMap<String, Long>()
    private val feedback = HashMap<String, HintFeedback>()
    private val mutable = MutableStateFlow(State())
    val state: StateFlow<State> = mutable.asStateFlow()

    /** The inbox and triage results changed: [marks] by notification key, counted only if the post time matches the record. */
    @Synchronized fun sync(records: List<NoticeRecord>, marks: Map<String, TriageMark>, triageOn: Boolean) {
        val byKey = records.associateBy { it.key }
        items.keys.retainAll(byKey.keys)
        acked.keys.retainAll(byKey.keys)
        if (!triageOn) {
            items.clear()
            publish()
            return
        }
        for (r in records) {
            val mark = marks[r.key]?.takeIf { it.postedAtMs == r.postedAtMs }
            val verdict = (mark as? TriageMark.Done)?.verdict
            val old = items[r.key]
            if (verdict == null) continue // Not yet judged, or failed: the original one (if any) is kept for now
            if (verdict.decision != TriageDecision.Surface) {
                items.remove(r.key)
                continue
            }
            if (old != null && old.postedAtMs >= r.postedAtMs) continue
            if ((acked[r.key] ?: Long.MIN_VALUE) >= r.postedAtMs) continue
            items[r.key] = NoticeHint(r.key, r.packageName, r.postedAtMs, r.title, r.said, verdict.reason)
        }
        trim()
        publish()
    }

    /** The user opened or swiped away this notification in the shade (the inbox then removes it): one that was not seen is noted as "handled without being seen". */
    @Synchronized fun dismissed(key: String) {
        val h = items.remove(key) ?: return
        if (!h.seen) bump(h.packageName) { it.copy(dismissedUnseen = it.dismissedUnseen + 1) }
        acked.remove(key)
        publish()
    }

    /** This notification should not have been accepted (recognised as a status display reposted over and over, see [LiveUpdates]): the reminder is removed. Not handled by the user, so not noted as "handled without being seen". */
    @Synchronized fun withdraw(key: String) {
        if (items.remove(key) == null) return
        acked.remove(key)
        publish()
    }

    /**
     * The user opened the reminder and the [shown] ones were written into the reminder conversation: mark them seen. Only ones matching on both key and post time count —
     * if the same notification updated while writing and a new reminder came, those were not yet shown to the user and still count as unseen.
     */
    @Synchronized fun markSeen(shown: List<NoticeHint>) {
        var changed = false
        for (s in shown) {
            val h = items[s.key] ?: continue
            if (h.seen || h.postedAtMs != s.postedAtMs) continue
            items[s.key] = h.copy(seen = true)
            acked[s.key] = maxOf(acked[s.key] ?: Long.MIN_VALUE, h.postedAtMs)
            bump(h.packageName) { it.copy(seen = it.seen + 1) }
            changed = true
        }
        if (changed) publish()
    }

    /** Keeps only the newest [limit] (by post time); the ones pushed out are treated as expired and marked handled (they do not reappear unless that notification updates again). */
    private fun trim() {
        if (items.size <= limit) return
        items.values.sortedByDescending { it.postedAtMs }.drop(limit).forEach {
            items.remove(it.key)
            acked[it.key] = maxOf(acked[it.key] ?: Long.MIN_VALUE, it.postedAtMs)
        }
    }

    private inline fun bump(pkg: String, f: (HintFeedback) -> HintFeedback) {
        feedback[pkg] = f(feedback[pkg] ?: HintFeedback())
    }

    private fun publish() {
        mutable.value = State(items.values.sortedByDescending { it.postedAtMs }, HashMap(feedback))
    }

    companion object {
        const val LIMIT = 50
    }
}

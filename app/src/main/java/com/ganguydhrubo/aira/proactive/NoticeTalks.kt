package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.chat.CurrentChat
import com.ganguydhrubo.aira.core.agent.NoticeTurn
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.proactive.NoticeHint
import com.ganguydhrubo.aira.core.proactive.NoticeHints
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Reminder conversation: when the user opens a reminder, Aira writes the picked notifications as one message of its own and puts it in (how the message is written: see
 * [com.ganguydhrubo.aira.core.proactive.NoticeTalk]; how that turn is recognised and treated: see [NoticeTurn]).
 *
 * - One per day: opening again the same day continues in the same conversation; after a day passes, or if the user deleted that conversation, a new one is opened.
 *   "Which one is today's" is kept in [ProactivePrefs.hintTalk] (only the conversation id and the day).
 * - After writing, it is set as "the conversation the user is in right now": the floating-window card follows it, and when the user replies in the card the task runs in this conversation;
 *   back inside Aira the user sees the same conversation and can carry on.
 * - Notification titles and bodies reach disk only at this moment (the conversation file, not encrypted like other conversations): reminders not opened are not written.
 */
class NoticeTalks(
    private val store: ConversationStore,
    private val prefs: ProactivePrefs,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * The message to write, and the title used when a new conversation is opened. [shown] is how many are really listed in the message (the first few of those handed over):
     * only those are marked seen. Ones that did not fit in one message must not count as seen -- the user never saw them but the reminder count would reset to zero, and they could never be seen again.
     */
    class Draft(val message: String, val title: String, val shown: Int)

    private val lock = Mutex()

    /**
     * The user opened the reminder: hand the not-yet-seen items in [board] (newest first) to [draft] to write as one message, put it in today's reminder conversation, and mark those as seen.
     * Returns that conversation's id. If [draft] gives null (nothing to write): write nothing, and return today's existing reminder conversation (null if none).
     *
     * One at a time: for a double tap or two entry points tapped together, the later one waits for the earlier one to finish writing and mark seen, so the same items are not written twice.
     * Only the items listed in the message are marked seen ([Draft.shown]; ones that arrived during writing, or did not fit in one message, do not count -- tap again to continue listing).
     * Writing the conversation file is on [io]; a failed write throws as usual, and those items do not count as seen.
     */
    suspend fun open(board: NoticeHints, nowMs: Long, draft: (List<NoticeHint>) -> Draft?): String? = lock.withLock {
        val fresh = board.state.value.list.filter { !it.seen }
        var shown = 0
        withContext(io) {
            val d = draft(fresh) ?: return@withContext today(nowMs)
            post(d.message, d.title, nowMs).also { shown = d.shown.coerceIn(0, fresh.size) }
        }.also { board.markSeen(fresh.take(shown)) }
    }

    /** Today's reminder conversation; null if never opened, already yesterday's, or deleted. */
    @Synchronized fun today(nowMs: Long): String? =
        prefs.hintTalk?.takeIf { (id, day) -> day == dayOf(nowMs) && store.turns(id).isNotEmpty() }?.first

    /**
     * Write [message] as one turn of Aira in the reminder conversation (no user words), and set this conversation as current; [title] is used only when a new conversation is opened.
     * Returns the conversation id. A failed write throws as usual, and the caller decides (those reminders then do not count as seen).
     */
    @Synchronized fun post(message: String, title: String, nowMs: Long): String {
        val existing = today(nowMs)
        val id = existing ?: store.newConversation()
        store.append(id, Turn("", message, "succeeded", runId = NoticeTurn.RUN_PREFIX + newId()))
        if (existing == null) {
            // The first turn has no user words so a title cannot be derived (auto-naming also only looks at conversations with no turns yet): write one ourselves
            store.setTitle(id, title)
            prefs.hintTalk = id to dayOf(nowMs)
        }
        store.setCurrent(CurrentChat.Open(id))
        return id
    }

    private fun dayOf(ms: Long): Long = Instant.ofEpochMilli(ms).atZone(zone()).toLocalDate().toEpochDay()
}

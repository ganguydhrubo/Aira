package com.ganguydhrubo.aira.core.proactive

/**
 * Recognises a "status display": the same notification reposted over and over by an app, changing a few words each time — navigation's "turn right in 300 m", how many delivery stops are left, a score, a countdown.
 * They are not individual events; if one were accepted for every change of words, a few minutes would give hundreds of useless items, and triage, summarising and the notification original would be full of them.
 *
 * Ongoing, foreground-service, non-clearable ones, and ones whose category says navigation or progress, are already not accepted by [NoticeFilter]. This handles the ones with no flag at all:
 * seen on a real device, a map app's navigation announcement was an ordinary clearable notification, no category, silent, reposted every two or three seconds.
 * The only thing left to recognise it by is how densely it is reposted, so only that is looked at, not which app it is or what the title says:
 * - a silent notification ([NoticeRecord.silent]): the [SILENT_POSTS]-th repost within a minute;
 * - a notification that makes sound: the [LOUD_POSTS]-th repost within a minute (a person sending messages cannot reach this density).
 * Once recognised, nothing under this key is accepted until it has been quiet for [QUIET_MS].
 *
 * Chat does not count: a conversation's notification is updated with every new line by nature. Ones with conversation style, with a category of message/email/social, or already split by chat form
 * ([NoticeRecord.group] not empty) are not looked at. A chat app without these markers and untested needs [LOUD_POSTS] on one key within a minute to be taken for a status display
 * ([SILENT_POSTS] when its notifications were set to silent by the user).
 *
 * In memory only, not stored; recognised by notification key, remembering at most [capacity] keys. Not thread-safe: used on the serial coroutine of ProactiveRuntime.
 */
class LiveUpdates(private val capacity: Int = 200) {
    enum class Verdict {
        /** Accepted as usual. */
        Normal,
        /** This repost made it recognised as a status display: this one is not accepted, and the few just accepted before it should be removed too. */
        BecameLive,
        /** Already recognised as a status display: not accepted. */
        Live,
    }

    private class Track(var lastPostedAtMs: Long = Long.MIN_VALUE, val posts: ArrayDeque<Long> = ArrayDeque(), var liveUntilMs: Long = Long.MIN_VALUE)

    private val tracks = object : LinkedHashMap<String, Track>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Track>) = size > capacity
    }

    /** [record] is cleaned and split. Looking again at the same posting (same post time) does not count twice. */
    fun observe(record: NoticeRecord): Verdict {
        if (conversation(record)) return Verdict.Normal
        val at = record.postedAtMs
        val t = tracks.getOrPut(record.key) { Track() }
        // The clock was set back a long way: what was recorded earlier cannot be compared, start over
        if (at < t.lastPostedAtMs - WINDOW_MS) { t.posts.clear(); t.liveUntilMs = Long.MIN_VALUE; t.lastPostedAtMs = Long.MIN_VALUE }
        val live = at <= t.liveUntilMs
        if (at != t.lastPostedAtMs) {
            t.lastPostedAtMs = maxOf(t.lastPostedAtMs, at)
            t.posts.addLast(at)
            while (t.posts.isNotEmpty() && t.posts.first() < at - WINDOW_MS) t.posts.removeFirst()
            while (t.posts.size > LOUD_POSTS) t.posts.removeFirst()
        }
        if (live) {
            t.liveUntilMs = maxOf(t.liveUntilMs, at + QUIET_MS)
            return Verdict.Live
        }
        if (t.posts.size >= if (record.silent) SILENT_POSTS else LOUD_POSTS) {
            t.liveUntilMs = at + QUIET_MS
            return Verdict.BecameLive
        }
        return Verdict.Normal
    }

    /**
     * The user opened or swiped away the notification under this key: this one ends here, and the next under the same key is counted from the start (one that was recognised as a status display is recognised again too).
     * Otherwise: many apps share one notification key for all pushes, and several unrelated notifications the user handled one by one would also be counted as "the same one being reposted".
     * An app withdrawing and reposting by itself does not count (that is most likely just reposting); this is called only for an action by the user. A real status display that keeps reposting after being swiped away is recognised again once it reaches the count.
     */
    fun ended(key: String) {
        tracks.remove(key)
    }

    fun clear() = tracks.clear()

    companion object {
        /** The window for counting reposts. */
        const val WINDOW_MS = 60_000L
        /** A silent notification: the repost number within the window at which it counts as a status display. */
        const val SILENT_POSTS = 4
        /** A notification that makes sound: the repost number within the window at which it counts. */
        const val LOUD_POSTS = 12
        /** After being recognised as a status display, how long it must be quiet before being accepted as usual again. */
        const val QUIET_MS = 5 * 60_000L

        private val CONVERSATION_CATEGORIES = setOf("msg", "email", "social")

        /** This is a conversation's notification (updating with every new line is how it normally looks). */
        internal fun conversation(r: NoticeRecord): Boolean =
            r.conversation || r.messages.isNotEmpty() || r.group != null || r.category in CONVERSATION_CATEGORIES
    }
}

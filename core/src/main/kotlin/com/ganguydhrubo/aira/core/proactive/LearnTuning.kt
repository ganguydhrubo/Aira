package com.ganguydhrubo.aira.core.proactive

/**
 * All tunable numbers for "summarising from notifications" are gathered here. All are provisional: try on a real device first to see whether what accumulates looks reasonable, then adjust.
 */
object LearnTuning {
    // ---- Collecting and sending ----
    /** How many events are kept in memory at most (when full, the oldest already-summarised go first). */
    const val BUFFER_CAP = 200
    /** How many per batch at most (one app only, oldest sent first). */
    const val BATCH_MAX = 12
    /** An app is due once it has gathered this many unsummarised ones. */
    const val DUE_COUNT = 12
    /** Or its oldest unsummarised one has passed this long (checked only when something happens, not on a timer). */
    const val DUE_AGE_MS = 30 * 60_000L
    /** How long one request may wait at most. */
    const val TIMEOUT_MS = 30_000L
    /**
     * After a batch failed to be summarised, how long to pause before sending the next: grows level by level with consecutive failures, then stays at the last level (same set of durations as triage).
     * Not on a timer: after the time is up, it still waits for the next event to look.
     */
    val FAILURE_HOLD_MS: List<Long> = listOf(2 * 60_000L, 5 * 60_000L, 15 * 60_000L, 30 * 60_000L)

    /** How long to pause after the [failures]-th consecutive failure (counted from 1). */
    fun failureHoldMs(failures: Int): Long = FAILURE_HOLD_MS[(failures - 1).coerceIn(0, FAILURE_HOLD_MS.lastIndex)]

    /** How long the notification title and body sent to the model are cut to. */
    const val TITLE_MAX = 120
    const val TEXT_MAX = 200
    /**
     * The same text under the same notification key, appearing again after being quiet this long, counts as a new occurrence. A chat app reposts the same notification verbatim for every new line,
     * which does not count as new; but the same sentence sent again the next day (a daily greeting, a fixed service reminder) is a new occurrence, and topics and contacts need it to gather "how many days it appeared".
     * Half a day: much longer than the interval at which one notification is reposted, and shorter than "once a day". The summarising buffer counts from the latest appearance (one reposted constantly does not count);
     * the notification original counts from the last recorded one (there is nowhere to keep "latest appearance").
     */
    const val REPEAT_WINDOW_MS = 12 * 3_600_000L
    /** In one notification's message list, how many messages first seen this time are taken for summarising at most (newest first). */
    const val NEW_LINES_MAX = 5

    // ---- Reply validation ----
    /** How many existing topics are shown to the model in one request at most (by strength × retention, highest first). */
    const val EXISTING_MAX = 30
    /** How many entries one reply may be accepted with at most. */
    const val SIGNALS_MAX = 8
    /** How long a topic name may be (UTF-16 units). */
    const val LABEL_MAX = 24
    /** A topic name may not contain a digit run this long (order numbers, phone numbers, verification codes and the like). */
    const val DIGIT_RUN_MAX = 5

    // ---- Topic pool ----
    /** How many different days to keep per app at most (only the most recent). */
    const val DAYS_PER_APP = 60
    /** How many apps' evidence a topic keeps at most (when over, the app that appeared longest ago is dropped). */
    const val APPS_PER_TOPIC = 20
    /** How much strength is added when the user opens it once. */
    const val OPENED_BONUS = 0.5
    /** How much strength is subtracted when the user swipes it away once (strength never goes below 0). */
    const val DISMISSED_PENALTY = 0.25
    /** Time scale of forgetting: S = this many days × (1 + strength); the more often it is confirmed, the slower it is forgotten (the Ebbinghaus / MemoryBank idea). */
    const val STABILITY_DAYS = 7.0
    /** Retention exp(-Δt / S) below this is dropped at the next maintenance. */
    const val FORGET_BELOW = 0.1
    /** How many topics the pool keeps at most; when over, the lowest strength × retention go first. */
    const val POOL_CAP = 300
    /** Must have appeared on at least this many different days to count as "established". */
    const val ESTABLISHED_DAYS = 2

    // ---- Contacts and relations ----
    /**
     * How a contact's identity is computed (see [ContactIdentity]): conversation name only. Verified on real devices: the notification key is not one per conversation — in some chat apps the notification id
     * keeps counting up, and the same group gets a new key after a while; computing with the key, the same group would add one more contact each time the key changes, and none would ever gather enough days.
     */
    val CONTACT_ID = ContactIdStrategy.Title
    /** How many contacts one reply may be accepted with at most. */
    const val CONTACTS_MAX = 6
    /** How long a display name may be (UTF-16 units). */
    const val CONTACT_NAME_MAX = 40
    /** How many different days each contact keeps at most (only the most recent; the votes for each type and each relation are also recorded per day, keeping the same number). */
    const val CONTACT_DAYS = 60
    /** How many topics each contact links at most (when over, the earliest linked is dropped). */
    const val CONTACT_TOPICS = 12
    /** Must have appeared on at least this many different days to count as an "established" contact. */
    const val CONTACT_ESTABLISHED_DAYS = 3
    /** To show a guessed relation, it must have been voted on at least this many different days. */
    const val RELATION_MIN_DAYS = 2
    /** How many contacts to keep at most; when over, the lowest strength × retention go first (ones with a user-set relation are never dropped). */
    const val CONTACT_CAP = 300
    /** How many topic names deleted into "stop recording" are kept at most (when over, the earliest is dropped). */
    const val TOPIC_BLOCKED_CAP = 500
    /** How many merged-away topic names are kept at most (when over, the earliest is dropped; see [TopicPool.merge]). */
    const val TOPIC_MERGED_CAP = 500
    /** How many identity ids in "stop recording" are kept at most (when over, the earliest is dropped). */
    const val CONTACT_BLOCKED_CAP = 500

    // ---- Day digest: level 1, segment digest ----
    /** How many segments of original notification text per batch at most (one app only, oldest sent first). Larger than a topic-summarising batch: here only a few sentences are wanted. */
    const val NOTES_BATCH_MAX = 20
    /** An app is due once it has gathered this many segments not yet summarised. */
    const val NOTES_DUE_COUNT = 20
    /** Or its oldest segment has passed this long (checked only when something happens, not on a timer). */
    const val NOTES_DUE_AGE_MS = 2 * 3_600_000L
    /** How many sentences one reply may be accepted with at most. */
    const val NOTES_MAX = 10
    /** How long one sentence may be (UTF-16 units). On a real device 120 was too short: a group discussion shrank to "talking about so-and-so"; it must keep who said what and the conclusion. */
    const val NOTE_MAX = 240
    /** A digit run longer than this in a sentence is replaced with "…" (order numbers, card numbers, phones; amounts and dates are short and stay). */
    const val NOTE_DIGIT_RUN_MAX = 6
    /** How many days of segment digests to keep (needed until the week digest is done). */
    const val NOTES_KEEP_DAYS = 8L

    // ---- Day digest: level 2, daily digest ----
    /** How many segment-digest sentences one request holds at most (when more, only the newest this many). */
    const val DAY_NOTES_MAX = 60
    /** How many sentences the daily digest has at most and how long each may be. */
    const val DAY_LINES_MAX = 15
    const val DAY_LINE_MAX = 300
    /**
     * How long the one-line overview of a digest (day, week, month) may be: mainly for Japanese/Korean text [BRIEF_MAX_CJK] characters; in other scripts a word takes several letters,
     * so it is relaxed to [BRIEF_MAX]. Cut when over.
     */
    const val BRIEF_MAX_CJK = 50
    const val BRIEF_MAX = 120
    /** How many days of daily digests to keep (needed by the week and month digests). */
    const val DAYS_KEEP = 35L
    /**
     * While today is not over, when the "so far" daily digest is made automatically (the user need not tap): at least [TODAY_AUTO_MIN_NOTES] sentences newly written since the last one,
     * and either [TODAY_AUTO_READY_NOTES] sentences already, or the earliest of them has waited
     * [TODAY_AUTO_WAIT_MS]; at least [TODAY_AUTO_INTERVAL_MS] since the last one (about three or four times a day, so the budget is not spent on rewriting over and over).
     * Like everything else it only looks when something happens, no timer.
     */
    const val TODAY_AUTO_MIN_NOTES = 2
    const val TODAY_AUTO_READY_NOTES = 5
    const val TODAY_AUTO_WAIT_MS = 2 * 3_600_000L
    const val TODAY_AUTO_INTERVAL_MS = 4 * 3_600_000L
    /** The daily digest of the same day is tried at most this many times in one process (do not keep trying when the reply is always unreadable). */
    const val DAY_TRIES_MAX = 3

    // ---- Day digest: level 3 (week), level 4 (month) ----
    /** In one request, the next level's sentences total at most this many characters; when over, the digests take turns, each keeping its earlier-ranked sentences. */
    const val SPAN_INPUT_CHARS = 16_000
    /** How many sentences the week and month digests have at most and how long each may be. */
    const val SPAN_LINES_MAX = 20
    const val SPAN_LINE_MAX = 300
    /** How long a week or month digest request waits: its input is much longer than the other batches, and 30 seconds is not enough for a slower model to read it. */
    const val SPAN_TIMEOUT_MS = 90_000L
    /** How many days of week digests to keep (26 weeks). */
    const val WEEKS_KEEP_DAYS = 182L
    /** How many days of month digests to keep (two years). */
    const val MONTHS_KEEP_DAYS = 730L
    /** The digest of the same week (same month) is tried at most this many times in one process. */
    const val SPAN_TRIES_MAX = 3

    const val DAY_MS = 86_400_000L
}

package com.ganguydhrubo.aira.core.proactive

import java.time.ZoneId

/**
 * The source a task uses to read notifications (read-only): the original notifications and segment summaries of the last two days, and the stored summaries of days, weeks and months (kept longer than the original text, month summaries for two years). Given by the app (see ProactiveRuntime): only present when the proactive ability and "daily message summary" are both on,
 * and the aggressiveness level allows bringing things into a task; when not given, the tool for reading notifications does not appear. What is given out is only from apps whose source level is high enough.
 */
interface NoticeSource {
    val zone: ZoneId

    /** What time it is now ("today" and "yesterday" are worked out from it and [zone]). */
    fun now(): Long = System.currentTimeMillis()

    /** The app's name (read from the system by package name, not from a notification). */
    fun appLabel(packageName: String): String

    /**
     * The original notifications and segment summaries from [fromMs] (inclusive) to [toMs] (exclusive).
     * null when it cannot be read (turned off while the task was running, the stored copy could not be read for the moment, waited too long): it must not be taken as "nothing was received in this period".
     */
    suspend fun read(fromMs: Long, toMs: Long): NoticeView?

    /**
     * The stored summaries of days (weeks, months), newest first; only lines of apps whose source level is high enough. null if it cannot be read (same as [read]).
     */
    suspend fun digests(level: DigestLevel): DigestsView?
}

/** Which level of summary: day, week, month. */
enum class DigestLevel { Day, Week, Month }

/**
 * A summary given for a task to read: [start] to [end] are the days it covers (epoch days, both included); [partial] true means it was made while the period was not over yet,
 * "up to now" ([madeAtMs] is up to what time); [lines] are the lines that are allowed to be given out, together with which apps (package names) each line came from.
 * [leftOut]: how many next-level lines did not fit and were not seen when making this one (more than 0 means this one was not written from all of them).
 */
class DigestView(val start: Long, val end: Long, val madeAtMs: Long, val partial: Boolean, val lines: List<DigestViewLine>, val leftOut: Int = 0)

class DigestViewLine(val text: String, val apps: List<String>)

/** [withheldLines]: how many lines were not given out because the source level was not high enough (only the number is given). */
class DigestsView(val digests: List<DigestView>, val withheldLines: Int = 0)

/**
 * [sinceMs] is from when the notification record is complete (earlier ones do not exist, or some were squeezed out because there were too many); [entries] is the original notification text (oldest to newest),
 * [notes] is the segment summaries of this period (oldest to newest). All the text is written by other apps and other people (the segment summaries were written by the model from them).
 * [withheldApps]: how many apps had notifications in this period but were not given out because the source level was not high enough (only the number is given).
 * [notesUnavailable]: the segment summary copy cannot be read right now - [notes] is empty, but that means "unknown", not "none".
 */
class NoticeView(
    val sinceMs: Long, val entries: List<NoticeEntry>, val notes: List<DigestNote>, val withheldApps: Int = 0,
    val notesUnavailable: Boolean = false,
)

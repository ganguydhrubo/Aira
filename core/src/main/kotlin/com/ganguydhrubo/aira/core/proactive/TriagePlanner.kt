package com.ganguydhrubo.aira.core.proactive

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId

/**
 * The judgement result of one notification (by key) at a certain post time. When the key's post time changes (the notification was updated) it no longer counts; after a judged key is updated it first cools down for a while
 * (see [TriagePlanner.cooldownMs]), becomes waiting to be judged again when the time comes, and during the cooldown the interface keeps showing this old result.
 */
sealed interface TriageMark {
    val postedAtMs: Long

    data class Done(override val postedAtMs: Long, val verdict: TriageVerdict) : TriageMark
    /** The request for that batch failed; no automatic retry, waits for the user to tap "Try again". */
    data class Failed(override val postedAtMs: Long) : TriageMark
}

/** Whether a batch should be sent now. */
sealed interface TriagePlan {
    data class Send(val packageName: String) : TriagePlan
    /** Some are waiting for this app to gather a batch, or some judged notifications are cooling down and have new content; look again at [atMs] (the earliest one). */
    data class WaitUntil(val atMs: Long) : TriagePlan
    data class Idle(val why: Why) : TriagePlan

    enum class Why { Locked, Nothing, BudgetUsedUp, Busy, InFlight }
}

/** The pending items of one app: the earliest time it was seen to have pending items, and the count. */
data class PendingApp(val firstAtMs: Long, val count: Int)

/** The few numbers on the interface: waiting to be judged (not including those being sent), judged, failed, being sent, cooling down (new content after being judged, not yet time to judge again). */
data class TriageCounts(val pending: Int = 0, val judged: Int = 0, val failed: Int = 0, val sending: Int = 0, val cooling: Int = 0)

/**
 * The judging state: which notifications are waiting to be judged, split into batches by app, each app's daily limit of conversations "worth a reminder", the result of each, "try again for the failed". Pure logic,
 * touches nothing except time; the caller (the serial coroutine in the app) [sync]s the inbox first on every change, then asks [plan].
 * Results are only in memory and follow the inbox: when a key is gone from the inbox, its result is dropped too. Notification text is only handed out through [begin], and is not stored separately here.
 *
 * Only one batch is sent at a time; when the screen locks or it is switched off the caller cancels the request and calls [abort], and this batch stays waiting to be judged as before, not counted as failed.
 *
 * Cooldown: chat apps re-post the same notification (the same key) for every line. After a key has been judged, its updates do not become waiting to be judged at once, but wait until the cooldown ends
 * (counted from this judgement; the length only depends on our own judgements and their number, see [cooldownMs]; one judged worth a reminder but updated during the request is counted as ignore, note,
 * see [finish]); when the time comes and there is new content it becomes waiting to be judged and is gathered into a batch as usual, and one request carries the text gathered in the meantime. The cooldown has no timer: when the time comes [plan] gives
 * [TriagePlan.WaitUntil], and the caller only runs the timer while unlocked.
 * When the user has dealt with it (the key is gone from the inbox: opened, swiped away, the app unticked, cleared) its cooldown and count are forgotten, and later the same key is counted from the start.
 *
 * A failure also pauses for a while: failed requests also count towards the daily number of requests, and a broken model plus a chat that keeps talking would send one every 20 seconds if it did not pause.
 * After a batch fails, each key in it pauses 2, 5, 15, 30 minutes by its number of consecutive failures ([BACKOFF_MS]), and updates during the pause do not become waiting to be judged (the interface still shows "judging failed",
 * counted in the failed number); when the time comes and there is new content it is gathered into a batch and judged as usual, and with no new content it stays failed and is not retried automatically. One successful judgement resets the failure count to zero.
 * "Try again" sends one at once whether or not the pause is over; if it fails again, the pause continues from the count plus one.
 * A brand new key (when this app's other keys are paused) is gathered into a batch and sent as usual: when the model is broken each new conversation still sends one request, which is acceptable, and the daily request limit is the backstop.
 */
class TriagePlanner(
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val windowMs: Long = WINDOW_MS,
    private val batchMax: Int = NoticeTriage.MAX_BATCH,
    surfaceCap: Int = SURFACE_CAP_PER_APP,
) {
    /** The most different conversations each app may remind about per day; it changes with aggressiveness ([LearnLevel.surfaceCap]) and is set by the scheduler before the results are used. */
    var surfaceCap: Int = surfaceCap

    private val marks = HashMap<String, TriageMark>()
    /** The cooldown of a key that was judged or failed (a failed one pauses for a while), kept separately from [marks]; keys gone from the inbox are dropped together. */
    private val cools = HashMap<String, Cool>()
    /** The time of the latest [sync] / [plan]: whether a cooldown has reached its time is worked out from it. */
    private var nowMs = Long.MIN_VALUE
    private val firstAt = HashMap<String, Long>()
    private var records: List<NoticeRecord> = emptyList()
    private var history: Map<String, List<NoticeLine>> = emptyMap()
    /** The batch being sent: (key, post time), and its app. */
    private var inFlight: List<Pair<String, Long>>? = null
    private var inFlightPackage: String? = null
    /**
     * The notification keys judged "worth a reminder" today by each app (only the fingerprint of the key is stored, only in memory); counted by conversation, and judging the same key as worth a reminder again does not take another slot.
     * Kept separately from [marks]: results being cleared, or a key going from the inbox and coming back, do not reset the limit.
     */
    private val surfaced = HashMap<String, HashSet<Long>>()
    private var surfacedDay = Long.MIN_VALUE
    /** The day on which a request found that today's budget for the proactive ability was used up; no more are sent that day. */
    private var budgetOutDay: Long? = null

    /** The current state of the inbox; drops results and cooldowns that are no longer in the inbox, and records the time a key in cooldown first got new content and each app's earliest time with pending items. */
    fun sync(snapshot: NoticeInbox.Snapshot, nowMs: Long) {
        records = snapshot.records
        history = snapshot.history
        val keys = records.mapTo(HashSet()) { it.key }
        marks.keys.retainAll(keys)
        cools.keys.retainAll(keys)
        // a key dealt with by the user during the request no longer records a result (later the same key coming again is a new one, and should not carry the cooldown)
        inFlight = inFlight?.filter { it.first in keys }
        for (r in records) {
            val c = cools[r.key] ?: continue
            if (c.newerAtMs == null && mark(r) == null && !sending(r)) cools[r.key] = c.copy(newerAtMs = nowMs)
        }
        refresh(nowMs)
    }

    /** The result of this record (this post time); null if there is none, or it is from an earlier one. */
    fun mark(record: NoticeRecord): TriageMark? = marks[record.key]?.takeIf { it.postedAtMs == record.postedAtMs }

    /** A copy of the current results, for the interface: a [TriageMark.postedAtMs] that matches the record is this time's result, and one older than the record is the result from before the new content. */
    fun marks(): Map<String, TriageMark> = HashMap(marks)

    /** Waiting to be judged: this post time has no result yet, is not being sent, and is not in a cooldown. */
    fun pending(): List<NoticeRecord> = records.filter { unjudged(it) && !cooling(it) }

    /** Cooling down: judged, then new content came, and it is not yet time to judge again. */
    fun cooling(): List<NoticeRecord> = records.filter { unjudged(it) && cooling(it) }

    fun pendingApps(): Map<String, PendingApp> = pending().groupBy { it.packageName }
        .mapValues { (pkg, list) -> PendingApp(firstAt[pkg] ?: Long.MAX_VALUE, list.size) }

    fun counts(): TriageCounts {
        var judged = 0
        var failed = 0
        for (r in records) when (mark(r)) {
            is TriageMark.Done -> judged++
            is TriageMark.Failed -> failed++
            null -> {}
        }
        // one that paused after a failed judgement and then got new content is still failed on the interface, and counts in the failed number
        val (heldFailed, cooling) = cooling().partition { marks[it.key] is TriageMark.Failed }
        return TriageCounts(pending().size, judged, failed + heldFailed.size, inFlight?.size ?: 0, cooling.size)
    }

    val inFlightNow: Boolean get() = inFlight != null

    /** Which app the batch being sent belongs to; null if none is being sent. */
    val inFlightApp: String? get() = inFlightPackage

    /** What to do now. [budgetLeft] is whether the ledger side still has enough; a day on which a request found it used up ([budgetExhausted]) also counts as not enough. */
    fun plan(unlocked: Boolean, busy: Boolean, budgetLeft: Boolean, nowMs: Long): TriagePlan {
        refresh(nowMs)
        if (unlocked && inFlight != null) return TriagePlan.Idle(TriagePlan.Why.InFlight)
        val left = budgetLeft && budgetOutDay != dayOf(nowMs)
        val wake = cooling().mapNotNull { cools[it.key]?.untilMs }.minOrNull()
        return decide(unlocked, busy, left, pendingApps(), nowMs, windowMs, batchMax, wake)
    }

    /** Starts sending a batch for [packageName]: its earliest at most [batchMax] pending items, together with each one's texts over time. */
    fun begin(packageName: String): List<TriageItem> {
        check(inFlight == null) { "one batch at a time" }
        val batch = pending().filter { it.packageName == packageName }.sortedBy { it.postedAtMs }.take(batchMax)
        if (batch.isEmpty()) return emptyList()
        inFlight = batch.map { it.key to it.postedAtMs }
        inFlightPackage = packageName
        // this time's new content was handed out; new content coming later is counted from a new starting point
        batch.forEach { r -> cools[r.key]?.let { cools[r.key] = it.copy(newerAtMs = null) } }
        return batch.map { TriageItem(it, history[it.key].orEmpty()) }
    }

    /**
     * This batch has been judged: only those still in the inbox are recorded; after this app's conversations judged worth a reminder that day (different keys) reach the limit, a new key judged worth a reminder
     * is recorded as ignore (built-in explanation); keys already counted today are still reminded. The result is recorded on the post time that was sent;
     * one updated during the request still starts cooling down from now (otherwise a chat that keeps talking would start over with every batch), and the new content is judged when the cooldown is over.
     * One judged worth a reminder at this point has a result that does not match the new post time, so the reminder cannot come out ([NoticeHints] only accepts matching ones), and the cooldown is worked out as ignore, note by the stepped durations,
     * not by the [SURFACE_COOLDOWN_MS] for "already marked".
     * [sync] once first, so that the changes in the inbox during the request can be counted.
     */
    fun finish(verdicts: Map<String, TriageVerdict>, nowMs: Long) {
        val batch = takeBatch() ?: return
        val pkg = inFlightPackage.also { inFlightPackage = null } ?: return
        rollDay(nowMs)
        for ((key, posted) in batch) {
            val record = records.firstOrNull { it.key == key } ?: continue
            var v = verdicts[key] ?: TriageVerdict(TriageDecision.Ignore, note = TriageNote.NoVerdict)
            if (v.decision == TriageDecision.Surface) {
                val seen = surfaced.getOrPut(pkg) { HashSet() }
                val h = fingerprint(key)
                if (h !in seen) {
                    if (seen.size >= surfaceCap) v = TriageVerdict(TriageDecision.Ignore, note = TriageNote.SurfaceCapped)
                    else seen += h
                }
            }
            marks[key] = TriageMark.Done(posted, v)
            val n = (cools[key]?.verdicts ?: 0) + 1
            val updated = record.postedAtMs != posted
            val wait = if (updated && v.decision == TriageDecision.Surface) cooldownMs(TriageDecision.Ignore, n)
                else cooldownMs(v.decision, n)
            // judged successfully: the failure count is reset to zero
            cools[key] = Cool(nowMs + wait, n, newerAtMs = nowMs.takeIf { updated })
        }
    }

    /**
     * The request for this batch failed ([nowMs] is the time of failure): those still in the inbox are recorded as failed (on the post time that was sent) and are not sent automatically again;
     * each key pauses for a while by its number of consecutive failures ([failureHoldMs]), and updates during the pause do not become waiting to be judged. The number of judgements does not change.
     */
    fun fail(nowMs: Long) {
        val batch = takeBatch() ?: return
        inFlightPackage = null
        for ((key, posted) in batch) {
            val record = records.firstOrNull { it.key == key } ?: continue
            marks[key] = TriageMark.Failed(posted)
            val c = cools[key]
            val f = (c?.failures ?: 0) + 1
            cools[key] = Cool(nowMs + failureHoldMs(f), c?.verdicts ?: 0, nowMs.takeIf { record.postedAtMs != posted }, f)
        }
    }

    /** This batch was not sent (cancelled by screen lock or switch-off, or the budget ran out): stays waiting to be judged as before, not counted as failed. */
    fun abort() {
        inFlight = null
        inFlightPackage = null
    }

    /** A request found the budget used up: this batch stays waiting to be judged as before, and no more are sent that day. */
    fun budgetExhausted(nowMs: Long) {
        abort()
        budgetOutDay = dayOf(nowMs)
    }

    /** The user changed the budget: "used up today" is no longer assumed, and it is worked out again from the ledger. */
    fun clearBudgetLatch() {
        budgetOutDay = null
    }

    fun budgetLatched(nowMs: Long): Boolean = budgetOutDay == dayOf(nowMs)

    /**
     * "Try again for the failed judgements": the failed ones (including those paused and with new content) become waiting to be judged again, with no waiting to gather a batch, whether or not the pause after failure is over;
     * one tap tries only one more time (if it fails again it is failed again, and pauses from the failure count plus one). Returns how many.
     */
    fun retryFailed(nowMs: Long): Int {
        val failed = records.filter { marks[it.key] is TriageMark.Failed }
        failed.forEach { r ->
            marks.remove(r.key)
            cools[r.key]?.let { cools[r.key] = it.copy(untilMs = minOf(it.untilMs, nowMs)) }
        }
        failed.map { it.packageName }.toSet().forEach { pkg ->
            firstAt[pkg] = minOf(firstAt[pkg] ?: Long.MAX_VALUE, nowMs - windowMs)
        }
        return failed.size
    }

    /** When the feature or the judging is switched off: all results, cooldowns and timer starting points are dropped; the daily limit counts are kept (switching off and on within the same day does not reset them). */
    fun clear() {
        marks.clear()
        cools.clear()
        firstAt.clear()
        records = emptyList()
        history = emptyMap()
        abort()
    }

    /**
     * Updates each app's batch-gathering starting point by [now] (keys whose cooldown has reached its time also become waiting to be judged here, and [plan] must work it out too). For a key in cooldown that has new content,
     * the starting point is the later of the cooldown end and the first time the new content was seen: one whose time came while locked does not need to wait again after unlocking; updates that come after the cooldown wait for batching as usual.
     */
    private fun refresh(now: Long) {
        nowMs = now
        val pending = pending()
        // the starting point of the app being sent is also kept: after this batch is cancelled (screen lock) it stays waiting to be judged as before, with no need to wait again after unlocking
        val apps = pending.mapTo(HashSet()) { it.packageName } + listOfNotNull(inFlightPackage)
        firstAt.keys.retainAll(apps)
        for (r in pending) {
            val start = cools[r.key]?.let { c -> maxOf(c.untilMs, c.newerAtMs ?: now) } ?: now
            firstAt[r.packageName] = minOf(firstAt[r.packageName] ?: Long.MAX_VALUE, start)
        }
        inFlightPackage?.let { firstAt.putIfAbsent(it, now) }
    }

    /** This post time has no result yet, and is not being sent. */
    private fun unjudged(r: NoticeRecord) = mark(r) == null && !sending(r)

    private fun cooling(r: NoticeRecord) = (cools[r.key]?.untilMs ?: Long.MIN_VALUE) > nowMs

    private fun takeBatch(): List<Pair<String, Long>>? = inFlight.also { inFlight = null }

    private fun sending(r: NoticeRecord) = inFlight?.any { it.first == r.key && it.second == r.postedAtMs } == true

    private fun dayOf(ms: Long): Long = Instant.ofEpochMilli(ms).atZone(zone()).toLocalDate().toEpochDay()

    /** The fingerprint of a notification key (the first 8 bytes of SHA-256): the key itself is not kept in the counts. */
    private fun fingerprint(key: String): Long {
        val d = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        var h = 0L
        for (i in 0 until 8) h = (h shl 8) or (d[i].toLong() and 0xFF)
        return h
    }

    private fun rollDay(nowMs: Long) {
        val d = dayOf(nowMs)
        if (d != surfacedDay) { surfacedDay = d; surfaced.clear() }
    }

    /**
     * The cooldown of one key: [untilMs] is when it ends (counted from the latest judgement or failure); [verdicts] is how many times it was judged successfully while the user had not dealt with it;
     * [newerAtMs] is the time new content was first seen during the cooldown (null if no new content); [failures] is how many consecutive failures since the last successful judgement.
     */
    private data class Cool(val untilMs: Long, val verdicts: Int, val newerAtMs: Long? = null, val failures: Int = 0)

    companion object {
        /** After an app has its first pending item, the longest it waits to gather a batch. */
        const val WINDOW_MS = 20_000L
        /** The most conversations (different notification keys) each app may have judged "worth a reminder" per day. */
        const val SURFACE_CAP_PER_APP = 10

        private const val MINUTE_MS = 60_000L
        /** The cooldown after being judged "worth a reminder": it is already marked, and the user can see the latest text themselves. */
        const val SURFACE_COOLDOWN_MS = 30 * MINUTE_MS
        /** The cooldown after being judged ignore, note: lengthened step by step by the number of times it was judged while the user had not dealt with it, and after that it is always the last step. */
        val BACKOFF_MS: List<Long> = listOf(2 * MINUTE_MS, 5 * MINUTE_MS, 15 * MINUTE_MS, 30 * MINUTE_MS)

        /** How long a key must cool down before being judged again, after its [verdicts]-th time (from 1) judged as [decision]. It only looks at our own judgements and their number, not the notification content. */
        fun cooldownMs(decision: TriageDecision, verdicts: Int): Long =
            if (decision == TriageDecision.Surface) SURFACE_COOLDOWN_MS
            else BACKOFF_MS[(verdicts - 1).coerceIn(0, BACKOFF_MS.lastIndex)]

        /** How long to pause after a key's [failures]-th consecutive failure (from 1) of judging: uses the same set of durations as ignore, note. */
        fun failureHoldMs(failures: Int): Long = BACKOFF_MS[(failures - 1).coerceIn(0, BACKOFF_MS.lastIndex)]

        /**
         * Whether a batch should be sent: a pure function. While locked it does nothing (and has no timer); it does not send when nothing is pending, the budget is used up, or a task is running;
         * otherwise it sends for the earliest app among those that have gathered [batchMax] items or waited the full [windowMs]; if none has reached it, it waits until the earliest one's time.
         * [coolingUntilMs] is the earliest time among the cooldowns with new content (null if none, and it must be later than [nowMs]): when it is the only one, wait until then and look again,
         * and together with batching, wait for whichever comes first.
         */
        fun decide(
            unlocked: Boolean, busy: Boolean, budgetLeft: Boolean, pending: Map<String, PendingApp>, nowMs: Long,
            windowMs: Long = WINDOW_MS, batchMax: Int = NoticeTriage.MAX_BATCH, coolingUntilMs: Long? = null,
        ): TriagePlan {
            if (!unlocked) return TriagePlan.Idle(TriagePlan.Why.Locked)
            if (pending.isEmpty() && coolingUntilMs == null) return TriagePlan.Idle(TriagePlan.Why.Nothing)
            if (!budgetLeft) return TriagePlan.Idle(TriagePlan.Why.BudgetUsedUp)
            if (busy) return TriagePlan.Idle(TriagePlan.Why.Busy)
            val ready = pending.filter { (_, p) -> p.count >= batchMax || nowMs - p.firstAtMs >= windowMs }
            ready.minByOrNull { it.value.firstAtMs }?.let { return TriagePlan.Send(it.key) }
            val windowEnd = pending.values.minOfOrNull { it.firstAtMs + windowMs }
            return TriagePlan.WaitUntil(listOfNotNull(windowEnd, coolingUntilMs).min())
        }
    }
}

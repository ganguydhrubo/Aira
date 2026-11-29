package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.core.proactive.ContactDrop
import com.ganguydhrubo.aira.core.proactive.ExistingTopic
import com.ganguydhrubo.aira.core.proactive.LearnDrop
import com.ganguydhrubo.aira.core.proactive.LearnResult
import com.ganguydhrubo.aira.core.proactive.LearnTuning
import com.ganguydhrubo.aira.core.proactive.ProactiveCall
import com.ganguydhrubo.aira.core.proactive.NoticeLearn
import com.ganguydhrubo.aira.core.proactive.TopicPool
import com.ganguydhrubo.aira.core.proactive.TriageGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

// Learning: the distill call for a batch of notifications and landing its result
internal fun LearnRunner.evaluate() {
    try {
        evaluateOrThrow()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Failures in outside things (model config, usage ledger) must not take down the watcher (it shares one job with screen lock and triage)
        log("learn evaluate failed: ${e.javaClass.simpleName}")
        // A batch was opened but the request never went out: the fault is in outside things, not this batch; keep it and pause before sending again
        if (inFlight == null && buffer.sending().isNotEmpty()) keepBatch(clock())
        // A request already in flight is left alone: an error reading the config does not mean it should stop (stopping it would waste what it already cost, and it would have to be sent again). Only no new request this time.
        // But keep it only when the screen is really unlocked: if the lock state is unreadable, or locked, stop as usual -- never sending while locked is a hard rule
        if (inFlight != null && unlockedForSure()) publish(LearnStatus.Sending) else stopAndPublish(LearnStatus.Idle)
    }
}

/** The lock state is readable and the screen is not locked. Unreadable does not count. */
internal fun LearnRunner.unlockedForSure(): Boolean =
    try { !readLocked() } catch (e: CancellationException) { throw e } catch (e: Exception) { false }

internal fun LearnRunner.evaluateOrThrow() {
    val scope = host ?: return
    if (!on()) return stopAndPublish(LearnStatus.Off)
    if (suspended()) return stopAndPublish(LearnStatus.Suspended)
    if (readLocked()) return stopAndPublish(LearnStatus.Locked)
    when (TriageGate.of(true, consent(), hooks.target())) {
        TriageGate.NoModel -> return stopAndPublish(LearnStatus.NoModel)
        TriageGate.NeedsConsent -> return stopAndPublish(LearnStatus.NeedsConsent)
        else -> {}
    }
    if (inFlight != null) return publish(LearnStatus.Sending)
    // The digest data that failed to save last time: re-save once whenever there is activity (do not wait for another digest to be made)
    if (digestUnsaved) digestPool?.let(::saveDigest)
    // When "Daily message digest" is on, a day in the notification journal that has no segment digest yet and is due a daily digest is also a to-do
    val notesPending = digest() && (loadedJournal()?.pendingCount ?: 0) > 0
    val now = clock()
    val dayDue = dayToDigest(now)
    // Weekly and monthly digests rank after daily digests: if some day is due, do that day first
    val spanDue = if (dayDue == null) spanToDigest(now) else null
    if (buffer.pendingCount == 0 && !notesPending && dayDue == null && spanDue == null) return publish(LearnStatus.Idle)
    if (hooks.busy.value) return publish(LearnStatus.Busy)
    if (!budgetLeft(now)) return publish(LearnStatus.BudgetUsedUp)
    if (held(now)) return publish(LearnStatus.Waiting)
    // Triage is sending right now: wait for it to finish (it will call us to look again when done). Proactive background requests go one at a time
    if (slot.heldByOther(this)) return publish(LearnStatus.Waiting)
    // Send the topic-learning batch first; if none is due, see whether any segment digest is due. Only one request at a time
    buffer.due(now, eligible)?.let { return send(scope, it) }
    // The digest data still is not saved (just re-saved once above): send no segment, daily, weekly or monthly requests (see digestUnsaved)
    if (digestUnsaved && (notesPending || dayDue != null || spanDue != null)) return publish(LearnStatus.StoreUnavailable)
    if (notesPending) {
        journal?.due(now, eligible, LearnTuning.NOTES_DUE_COUNT, LearnTuning.NOTES_DUE_AGE_MS)?.let { return sendNotes(scope, it) }
    }
    dayDue?.let { (day, partial) -> return sendDay(scope, day, partial) }
    spanDue?.let { (kind, start, partial) -> return sendSpan(scope, kind, start, partial) }
    publish(LearnStatus.Waiting)
}

internal fun LearnRunner.send(scope: CoroutineScope, packageName: String) {
    val p = loadedPool() ?: return publish(LearnStatus.StoreUnavailable)
    val consented = consent() ?: return publish(LearnStatus.NeedsConsent)
    val events = buffer.begin(packageName)
    if (events.isEmpty()) return publish(LearnStatus.Idle)
    val built = try {
        hooks.model(ProactiveCall.Learn)
    } catch (e: Exception) {
        // Error creating the model (decrypting the key): not this batch's problem, keep it; pause and retry later, so that every new item does not raise the error again
        log("learn model unavailable: ${e.javaClass.simpleName}")
        keepBatch(clock())
        return publish(LearnStatus.Waiting)
    }
    if (built == null) {
        buffer.abort()
        return publish(LearnStatus.NoModel)
    }
    // The config may have changed since the gate check: if the model to be built is not the one consented to, do not send (events stay)
    if (!consented.covers(built.target)) {
        buffer.abort()
        log("learn not sent: target is not the consented one")
        return publish(LearnStatus.NeedsConsent)
    }
    val model = built.model
    val now = clock()
    // Topics shown to the model correspond one to one with t1... in its reply; ones deleted while the request was out are dropped on use
    val allowSensitive = sensitive()
    // Topics this app itself has confirmed go first: it most likely still pushes those subjects, and the model can only cite them if it sees them
    val shown = p.strongest(now, includeSensitive = allowSensitive, packageName = packageName).map { ExistingTopic(it.id, it.kind, it.label) }
    // When contacts cannot be read, do not ask the model for them (they could not be saved anyway)
    val contactsOn = loadedContacts() != null
    val lang = language()
    bump(packageName) { it.copy(batches = it.batches + 1) }
    publish(LearnStatus.Sending)
    // Record the job first, then start: the request body compares it with inFlight
    val job = scope.launch(start = CoroutineStart.LAZY) {
        // Throwing here would take down the whole watcher (screen lock and triage are in it): an unexpected error while reading the reply also only counts as this batch failing
        val result = try {
            NoticeLearn(model, lang, allowSensitive, contactsOn).learn(packageName, events, shown)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("learn request failed: ${e.javaClass.simpleName}")
            LearnResult.Failed()
        }
        // No longer the one in flight (it was cancelled but the model still replied; a new batch may already be in flight): touch nothing
        if (inFlight !== coroutineContext.job) return@launch
        inFlight = null
        slot.release(this@send)
        // The same when applying the result: an unexpected error is treated as this batch failing
        try {
            val stillOk = runCatching { on() && eligible(packageName) && consent() == consented && consented.covers(hooks.target()) }
                .getOrDefault(false)
            if (!stillOk) {
                buffer.abort()
                log("learn result dropped: switch, app or consent changed")
            } else when (result) {
                is LearnResult.Learned -> {
                    applyResult(p, packageName, result)
                    failures = 0
                    holdUntilMs = 0L
                }
                is LearnResult.Failed -> if (result.unreachable) keepBatch(clock()) else dropBatch(clock())
                LearnResult.BudgetExhausted -> {
                    buffer.abort()
                    budgetOutDay = dayOf(clock())
                }
            }
            val drops = (result as? LearnResult.Learned)?.dropped.orEmpty().entries.joinToString(",") { "${it.key}=${it.value}" }
            val why = (result as? LearnResult.Failed)?.let { if (it.unreachable) " unreachable" else if (it.unreadable) " unreadable" else "" }.orEmpty()
            log("learn batch: ${result.javaClass.simpleName}$why, ${events.size} events" + if (drops.isEmpty()) "" else ", dropped $drops")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("learn apply failed: ${e.javaClass.simpleName}")
            if (buffer.sending().isNotEmpty()) dropBatch(clock())
        }
        // First call the waiting triage (triage goes first), then see whether we have anything left to send
        slot.wakeOthers(this@send)
        evaluate()
    }
    slot.take(this)
    inFlight = job
    job.start()
}

/** Apply the result of a batch: uses the batch as it is now (opening or swiping away may have arrived after sending). No suspension point in between. */
internal fun LearnRunner.applyResult(p: TopicPool, packageName: String, result: LearnResult.Learned) {
    val events = buffer.sending()
    val now = clock()
    // The sensitive switch is evaluated at the moment of use: if turned off while the request was out, sensitive-marked items are not taken this time either
    val applied = p.apply(packageName, events, result.signals, now, zone(), allowSensitive = sensitive())
    // Save topics first, then contacts: when the topics linked from a contact are written to disk, the topic pool must already have them (so a process death midway never leaves a link pointing at nothing)
    save(p)
    // Contacts: the identity uses the title, which must be computed before finish clears the title
    val contactDropped = HashMap(result.contactDropped)
    var contactsAccepted = 0
    val c = loadedContacts()
    if (c == null) {
        if (result.contacts.isNotEmpty()) contactDropped[ContactDrop.Off] = (contactDropped[ContactDrop.Off] ?: 0) + result.contacts.size
    } else {
        val r = c.apply(events, result.contacts, applied.byEvent, now, zone(), allowSensitive = sensitive())
        r.dropped.forEach { (k, v) -> contactDropped[k] = (contactDropped[k] ?: 0) + v }
        contactsAccepted = r.accepted
        if (c.maintain(now, p.all().map { it.id }.toSet()) || r.changed) saveContacts(c)
    }
    buffer.finish(applied.byEvent.mapKeys { (i, _) -> events[i].seq })
    lastDistilledAtMs = now
    bump(packageName) { f ->
        val dropped = HashMap(f.dropped)
        result.dropped.forEach { (k, v) -> dropped[k] = (dropped[k] ?: 0) + v }
        // Ones that passed validation but the pool did not take (topic deleted while the request was out, sensitive switch turned off midway) also count as discarded
        if (applied.missing > 0) dropped[LearnDrop.NotApplied] = (dropped[LearnDrop.NotApplied] ?: 0) + applied.missing
        if (applied.blocked > 0) dropped[LearnDrop.Blocked] = (dropped[LearnDrop.Blocked] ?: 0) + applied.blocked
        val cd = HashMap(f.contactDropped)
        contactDropped.forEach { (k, v) -> cd[k] = (cd[k] ?: 0) + v }
        f.copy(
            distilled = f.distilled + events.size, accepted = f.accepted + applied.applied, dropped = dropped,
            contactsAccepted = f.contactsAccepted + contactsAccepted, contactDropped = cd,
        )
    }
}

/** This batch did not digest; discard it, record one failure, and pause before sending the next batch. */
internal fun LearnRunner.dropBatch(now: Long) {
    val pkg = buffer.sending().firstOrNull()?.packageName
    // Pause first, then touch the buffer: any change to the buffer triggers another look, and by then it must already be paused
    failed(now)
    buffer.fail()
    if (pkg != null) bump(pkg) { it.copy(failed = it.failed + 1) }
}

/** This batch was not sent but it is not its fault (no connection to the model, model creation error): keep it pending; also record one failure and pause before sending. */
internal fun LearnRunner.keepBatch(now: Long) {
    val pkg = buffer.sending().firstOrNull()?.packageName
    failed(now)
    buffer.abort()
    if (pkg != null) bump(pkg) { it.copy(failed = it.failed + 1) }
}

internal fun LearnRunner.failed(now: Long) {
    failures++
    holdUntilMs = now + LearnTuning.failureHoldMs(failures)
}

/** The previous batch did not digest and is still paused. Not counted if the clock was turned back (what remains is longer than the longest tier). */
internal fun LearnRunner.held(now: Long): Boolean =
    failures > 0 && now < holdUntilMs && holdUntilMs - now <= LearnTuning.FAILURE_HOLD_MS.last()

package com.ganguydhrubo.aira.proactive

import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.proactive.DayResult
import com.ganguydhrubo.aira.core.proactive.DigestPool
import com.ganguydhrubo.aira.core.proactive.LearnTuning
import com.ganguydhrubo.aira.core.proactive.ProactiveCall
import com.ganguydhrubo.aira.core.proactive.NoticeNotes
import com.ganguydhrubo.aira.core.proactive.NotesResult
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

// Learning: model calls for the combined digest and the note digest
/**
 * Request sending shared by daily, weekly and monthly digests: consent, model creation and the pause after failure are the same as for other batches. [begin] notes which one is being made before the request goes out;
 * [request] calls the model; [apply] records the parsed result into [pool] and returns a line for the log; [tried] adds one to the failure count for this one
 * (counts when the model returned an error or the reply could not be parsed; not when it never connected).
 */
internal fun LearnRunner.sendRollup(
    scope: CoroutineScope, what: String, call: ProactiveCall, pool: DigestPool, begin: () -> Unit,
    request: suspend (ChatModel, String, java.time.ZoneId) -> DayResult, apply: (DayResult.Done) -> String, tried: () -> Unit,
) {
    val consented = consent() ?: return publish(LearnStatus.NeedsConsent)
    val built = try {
        hooks.model(call)
    } catch (e: Exception) {
        log("learn model unavailable: ${e.javaClass.simpleName}")
        failed(clock())
        return publish(LearnStatus.Waiting)
    }
    if (built == null) return publish(LearnStatus.NoModel)
    if (!consented.covers(built.target)) {
        log("$what not sent: target is not the consented one")
        return publish(LearnStatus.NeedsConsent)
    }
    val model = built.model
    val lang = language()
    val z = zone()
    begin()
    publish(LearnStatus.Sending)
    val job = scope.launch(start = CoroutineStart.LAZY) {
        val result = try {
            request(model, lang, z)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("$what request failed: ${e.javaClass.simpleName}")
            DayResult.Failed()
        }
        if (inFlight !== coroutineContext.job) return@launch
        inFlight = null
        slot.release(this@sendRollup)
        dayInFlight = null
        spanInFlight = null
        try {
            // Cleared midway (sentences replaced by a new set): this result is not written back
            val stillOk = digestPool === pool &&
                runCatching { on() && digest() && consent() == consented && consented.covers(hooks.target()) }.getOrDefault(false)
            if (!stillOk) {
                log("$what dropped: switch or consent changed")
            } else when (result) {
                is DayResult.Done -> {
                    val summary = apply(result)
                    saveDigest(pool)
                    failures = 0
                    holdUntilMs = 0L
                    val drops = result.dropped.entries.joinToString(",") { "${it.key}=${it.value}" }
                    log("$what: $summary" + if (drops.isEmpty()) "" else ", dropped $drops")
                }
                is DayResult.Failed -> {
                    failed(clock())
                    if (!result.unreachable) tried()
                    log("$what failed: unreachable=${result.unreachable}")
                }
                DayResult.BudgetExhausted -> budgetOutDay = dayOf(clock())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("$what apply failed: ${e.javaClass.simpleName}")
            failed(clock())
            tried()
        }
        // First call the waiting triage (triage goes first), then see whether we have anything left to send
        slot.wakeOthers(this@sendRollup)
        evaluate()
    }
    slot.take(this)
    inFlight = job
    job.start()
}

/**
 * Level 1 of the daily message digest: raw notification text of this app not yet digested (oldest first, at most [LearnTuning.NOTES_BATCH_MAX] segments per batch) goes to the model to produce a few sentences.
 * Consent, model creation and the pause after failure are the same as for the topic-learning batch. After this batch returns: parsed ones record their sentences; ones where the model returned an error or the reply could not be parsed also count as done
 * (the same batch is not sent again); ones that never connected or were cancelled (screen lock, switch changed) do not count and stay for next time.
 */
internal fun LearnRunner.sendNotes(scope: CoroutineScope, packageName: String) {
    val j = journal ?: return publish(LearnStatus.Waiting)
    val pool = loadedDigest() ?: return publish(LearnStatus.StoreUnavailable)
    val consented = consent() ?: return publish(LearnStatus.NeedsConsent)
    val batch = j.pending(packageName, LearnTuning.NOTES_BATCH_MAX)
    if (batch.isEmpty()) return publish(LearnStatus.Idle)
    val built = try {
        hooks.model(ProactiveCall.Notes)
    } catch (e: Exception) {
        log("learn model unavailable: ${e.javaClass.simpleName}")
        failed(clock())
        return publish(LearnStatus.Waiting)
    }
    if (built == null) return publish(LearnStatus.NoModel)
    if (!consented.covers(built.target)) {
        log("notes not sent: target is not the consented one")
        return publish(LearnStatus.NeedsConsent)
    }
    val model = built.model
    val lang = language()
    val z = zone()
    notesApp = packageName
    publish(LearnStatus.Sending)
    val job = scope.launch(start = CoroutineStart.LAZY) {
        val result = try {
            NoticeNotes(model, lang).note(packageName, batch, z)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("notes request failed: ${e.javaClass.simpleName}")
            NotesResult.Failed()
        }
        if (inFlight !== coroutineContext.job) return@launch
        inFlight = null
        slot.release(this@sendNotes)
        notesApp = null
        try {
            // Cleared midway (log and sentences replaced by a new set): this result must not be written back
            val stillOk = journal === j && digestPool === pool &&
                runCatching { on() && digest() && eligible(packageName) && consent() == consented && consented.covers(hooks.target()) }
                    .getOrDefault(false)
            if (!stillOk) {
                log("notes result dropped: switch, app or consent changed")
            } else when (result) {
                is NotesResult.Noted -> {
                    val before = pool.data()
                    val added = pool.add(packageName, batch, result.notes, z, clock())
                    pool.expire(dayOf(clock()))
                    // Only after the sentences are saved is the raw text marked "done" and saved: if the process dies midway, the worst case is the same batch digested once more, nothing is lost
                    if (saveDigest(pool)) {
                        j.markNoted(batch)
                        saveJournal()
                        failures = 0
                        holdUntilMs = 0L
                        val drops = result.dropped.entries.joinToString(",") { "${it.key}=${it.value}" }
                        log("notes batch: ${batch.size} entries, $added notes" + if (drops.isEmpty()) "" else ", dropped $drops")
                    } else {
                        // Sentences not saved: this batch does not count as done. If the raw text were still marked "done" and saved, after restart the sentences would be missing and the raw text would no longer queue,
                        // so this batch would be lost for good. The in-memory sentences are also rolled back -- if kept, digesting this batch again next time would duplicate them
                        restoreDigest(before)
                        failed(clock())
                        log("notes batch not kept: ${batch.size} entries, digest save failed")
                    }
                }
                is NotesResult.Failed -> {
                    failed(clock())
                    if (!result.unreachable) {
                        j.markNoted(batch)
                        saveJournal()
                    }
                    log("notes batch failed: ${batch.size} entries, unreachable=${result.unreachable}")
                }
                NotesResult.BudgetExhausted -> budgetOutDay = dayOf(clock())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("notes apply failed: ${e.javaClass.simpleName}")
            failed(clock())
        }
        // First call the waiting triage (triage goes first), then see whether we have anything left to send
        slot.wakeOthers(this@sendNotes)
        evaluate()
    }
    slot.take(this)
    inFlight = job
    job.start()
}

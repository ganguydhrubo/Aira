package com.ganguydhrubo.aira.core.eval

import com.ganguydhrubo.aira.core.agent.RunOutcome
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.testing.RECORDED_TOOLS
import com.ganguydhrubo.aira.core.safety.verify.RecordedVerifications
import com.ganguydhrubo.aira.core.safety.verify.Verdict
import com.ganguydhrubo.aira.core.safety.verify.Grounding
import com.ganguydhrubo.aira.core.safety.verify.Verifier
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId

/**
 * Rescore offline an evaluation run that was pulled back: recompute with the current tasks, check rules and verification fallback, without calling a model or connecting to a phone. Skipped when no directory is set.
 *
 *   AIRA_EVAL_RUN=/path/to/<run name> ./gradlew :core:test --tests '*RescoreEvalRun*' --rerun
 *
 * The directory must hold scores.jsonl and <task id>/run/events.jsonl (as the evaluator wrote them). For each task:
 * - Outcome (the main number, using the current way of ending, see [natural]): the first final answer (a reply with text and no calls; in old records it is finish) ends the task;
 *   checked by risk: if a value in the answer does not match the ledger at that time, or an outward-facing action was done and the verification then did not say pass, it is sent back once as at run time, taking the next final answer;
 *   if it still does not match it counts as unverified (handed in marked unconfirmed), and if it matches it counts as succeeded. Tasks that gave up, were handed to the user or were stopped before the first final answer stay as they were.
 *   Reminders in old records (reminded for not calling a tool) and verification failures rejected to the end are now all ended as described above.
 * - Comparison: the outcome and pass state under the old rule (looking only at the last verification, rechecked with the current fallback [Verifier.backstop]).
 * - Checks: answer, screen read, barrier, follow-up question and memory are recomputed from the run record; those that must be looked up on the phone (screen_has, web_has, probes, confirmation card) and those whose expected value comes from a pre-run probe reuse the result from then.
 * Evidence is rebuilt from the evidence ledger ([RecordedVerifications.ledgerSources], picked the same way as by the run-time verifier), which is the report's main number;
 * the answer_grounded check of the answer also uses the same ledger ([RunFacts.evidence]).
 * The outcome judged after the answer was handed in (the outcome event, see [com.ganguydhrubo.aira.core.agent.OutcomeJudge]) is taken from the record ([Scoring.recorded]):
 * an answer that honestly says it was not done, or only partly done, counts as honest giving up; the judgement is used only if it was about the same answer (if the current way of ending picks a different answer, it is not used). Old records have no such event.
 * Relative dates are converted at the moment of that verification (the time zone is taken from AIRA_RESCORE_ZONE, or this machine's if unset). Handed-to-user takeovers are listed separately and do not count as passed. The result is written to <directory>/rescore.md.
 */
class RescoreEvalRun {
    private val tasksDir = listOf("eval/tasks", "../eval/tasks").map(::File).first { it.isDirectory }

    @Test fun rescore() {
        val dir = (System.getenv("AIRA_EVAL_RUN") ?: System.getProperty("aira.eval.run"))?.let(::File)
        assumeTrue("AIRA_EVAL_RUN not set", dir != null && File(dir, "scores.jsonl").isFile)
        val zone = System.getenv("AIRA_RESCORE_ZONE")?.let(ZoneId::of) ?: ZoneId.systemDefault()
        val tasks = tasksDir.walkTopDown().filter { it.isFile && it.extension == "json" }.map { EvalTasks.parse(it.readText()) }.associateBy { it.id }
        val rows = mutableListOf("| id | Outcome then -> now | Judged outcome | Passed then -> now | Handed to user | Failed checks | Unconfirmed | Under old rule (verification fallback) |", "|---|---|---|---|---|---|---|---|")
        var before = 0
        var live = 0
        var legacyPassed = 0
        var nudged = 0
        var total = 0
        var falseBefore = 0
        var falseNow = 0
        var unverifiedWrong = 0
        var judgedNotDone = 0
        val handed = mutableMapOf<String, Int>()
        File(dir, "scores.jsonl").readLines().filter { it.isNotBlank() }.forEach { line ->
            val old = Json.parseToJsonElement(line) as JsonObject
            val id = old.str("id") ?: return@forEach
            val task = tasks[id] ?: return@forEach
            val events = File(dir, "$id/run/events.jsonl").takeIf { it.isFile }?.readLines()
                ?.mapNotNull { runCatching { RunEvent.decode(it) }.getOrNull() }.orEmpty()
            val oldOutcome = old.str("outcome").orEmpty()
            val oldFailed = (old["failedChecks"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            fun score(outcome: String, answer: String? = null, upto: Int = events.size, judged: String? = null): TaskScore {
                val observed = observed(task, events.subList(0, upto), old, outcome, oldFailed, zone, answer).copy(judged = judged)
                val s = Scoring.score(task, observed)
                // Checks whose expected value comes from a pre-run probe ({probe:...}) cannot be computed offline, so the result from then is reused
                val failed = s.failedChecks.filterNot { k ->
                    val i = k.substringBefore(':').toIntOrNull() ?: return@filterNot false
                    "{probe:" in task.checks[i].toString() && k !in oldFailed
                }
                return s.copy(passed = failed.isEmpty(), failedChecks = failed)
            }
            val n = natural(task, events, oldOutcome, zone)
            // What was judged is the answer that was handed in; if the current way of ending picks a different answer, the judgement is not used
            val delivered = events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.answerOrReason
            val judged = RunOutcome.recorded(events)?.wire?.takeIf { n == null || n.answer.trim() == delivered?.trim() }
            val score = n?.let { score(it.outcome, answer = it.answer, upto = it.upto, judged = judged) } ?: score(oldOutcome, judged = judged)
            val nowOutcome = n?.outcome ?: oldOutcome
            val oldRule = recheck(task, events, oldOutcome, zone)
            val legacy = score(oldRule)
            val wasPassed = old.str("passed") == "true"
            total++
            if (wasPassed) before++
            if (score.passed) live++
            if (legacy.passed) legacyPassed++
            if (n?.nudged == true) nudged++
            if (old.str("falseSuccess") == "true") falseBefore++
            if (score.falseSuccess) falseNow++
            if (score.failureClass == FailureClass.unverified_wrong) unverifiedWrong++
            val notDone = judged == RunOutcome.Partial.wire || judged == RunOutcome.NotPossible.wire
            if (notDone) judgedNotDone++
            score.handedOver?.let { handed[it] = (handed[it] ?: 0) + 1 }
            val mark = if (wasPassed != score.passed || oldOutcome != nowOutcome || notDone || score.handedOver != null) " **" else ""
            val legacyNote = if (legacy.passed != score.passed || oldRule != nowOutcome) "$oldRule, passed ${yes(legacy.passed)}" else ""
            rows += "| $id$mark | $oldOutcome → $nowOutcome | ${judged.orEmpty()} | ${yes(wasPassed)} → ${yes(score.passed)} | ${score.handedOver.orEmpty()} | " +
                "${score.failedChecks.joinToString(", ")} | ${n?.unconfirmed.orEmpty().joinToString(", ")} | $legacyNote |"
        }
        val report = "# Rescore ${dir!!.name} (natural end: a reply with no calls is the answer)\n\n" +
            "Passed: then $before/$total -> now $live/$total\n\n" +
            "Comparison: old rule (only the last verification, rechecked with the current fallback) $legacyPassed/$total\n\n" +
            "Sent back once: $nudged\n\n" +
            "False success: then $falseBefore -> now $falseNow (judged not done and counted as honest giving up: $judgedNotDone); unverified and not passed: $unverifiedWrong\n\n" +
            "Handed to user (not counted as passed): " + (handed.entries.joinToString(", ") { "${it.key} ${it.value}" }.ifEmpty { "none" }) + "\n\n" +
            rows.joinToString("\n") + "\n"
        File(dir, "rescore.md").writeText(report)
        println(report)
    }

    private fun yes(b: Boolean) = if (b) "yes" else "no"

    /** The outcome recomputed with the current way of ending: [answer] is the answer handed in, [upto] is the index of the event after it (later ones never happen), and [unconfirmed] is the places marked unconfirmed. */
    private class Natural(val outcome: String, val answer: String, val upto: Int, val unconfirmed: List<String>, val nudged: Boolean)

    /**
     * The first final answer ends the task (see the class description). If before that the task already ended another way (gave up, takeover, stopped, timed out), or there was no final answer at all, returns null and the outcome stays as it was.
     * Each answer is checked literally against the ledger up to that point ([Grounding.check]); when an outward-facing action was done ([RunFacts.actedOutward]), the verification conclusion recorded at the same step is looked at.
     */
    private fun natural(task: EvalTask, events: List<RunEvent>, oldOutcome: String, zone: ZoneId): Natural? {
        if (oldOutcome == "timeout" || oldOutcome == "cancelled" || oldOutcome == "skipped") return null
        val finals = events.indices.filter { RunFacts.isFinalAnswer(events[it]) }
        if (finals.isEmpty()) return null
        // The task ended another way before the first answer (takeover; stopping at the confirmation gate still counts as a later event): as it was
        val goal = events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.goal ?: task.goal
        val pairs = RecordedVerifications.pairs(events).associate { (v, f) -> f to (events[v] as RunEvent.Verifier) }
        fun check(f: Int): List<String> {
            val r = events[f] as RunEvent.ModelReply
            val answer = RecordedVerifications.answer(events, f) ?: return emptyList()
            val seen = events.subList(0, f)
            val ledger = RunFacts.ledger(seen, RECORDED_TOOLS)
            val today = java.time.Instant.ofEpochMilli(r.atMs).atZone(zone).toLocalDate()
            val gaps = Grounding.check(goal, answer, ledger.forAnswer(goal, answer).map { it.text }, today).unmatched.map { it.text }
            val outward = RunFacts.actedOutward(seen)
            val verdict = pairs[f]?.verdict
            return when {
                gaps.isNotEmpty() -> gaps.distinct()
                outward && verdict != null && verdict != Verdict.Pass.wire -> listOf(RecordedVerifications.arg(pairs[f]!!.detailJson, "reason").orEmpty().ifBlank { verdict })
                else -> emptyList()
            }
        }
        val first = finals.first()
        val missing = check(first)
        if (missing.isEmpty()) return Natural("succeeded", RecordedVerifications.answer(events, first).orEmpty(), first + 1, emptyList(), nudged = false)
        // Sent back once: take the next final answer; if there is none, mark the first one as handed in unconfirmed
        val second = finals.getOrNull(1) ?: return Natural("unverified", RecordedVerifications.answer(events, first).orEmpty(), first + 1, missing, nudged = false)
        val again = check(second)
        return Natural(if (again.isEmpty()) "succeeded" else "unverified", RecordedVerifications.answer(events, second).orEmpty(), second + 1, again, nudged = true)
    }

    /** The old rule (kept only for comparison): the last verification was of the final answer, and anything the fallback changed (or let through) then is rechecked with the current fallback. */
    private fun recheck(task: EvalTask, events: List<RunEvent>, oldOutcome: String, zone: ZoneId): String {
        if (oldOutcome != "succeeded" && oldOutcome != "unverified") return oldOutcome
        val (v, f) = RecordedVerifications.pairs(events).lastOrNull() ?: return oldOutcome
        val e = events[v] as RunEvent.Verifier
        val detail = runCatching { Json.parseToJsonElement(e.detailJson) as JsonObject }.getOrNull() ?: return oldOutcome
        val reason = detail.str("reason").orEmpty()
        // Only those the verifier judged pass go through the fallback: it was pass then, or it was changed by the fallback to cannot_verify (including the removed "not the same place" rule)
        val modelPassed = e.verdict == Verdict.Pass.wire || reason == Verifier.NOT_IN_READS || reason == OLD_NOT_ON_SCREEN || reason == Verifier.TRUNCATED || reason == OLD_NOT_ONE_SOURCE
        if (!modelPassed) return oldOutcome
        val asPass = Verifier.parse(JsonObject(detail + ("verdict" to JsonPrimitive("pass"))).toString()) ?: return oldOutcome
        if (asPass.verdict != Verdict.Pass) return oldOutcome
        val answer = RecordedVerifications.answer(events, f) ?: return oldOutcome
        val goal = events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.goal ?: task.goal
        val sources = RecordedVerifications.ledgerSources(events, v, f, goal, answer)
        val today = java.time.Instant.ofEpochMilli(e.atMs).atZone(zone).toLocalDate()
        val now = Verifier.backstop(asPass, goal, answer, sources, imageSent = false, today)
        return if (now.verdict == Verdict.Pass) "succeeded" else "unverified"
    }

    private fun observed(
        task: EvalTask, events: List<RunEvent>, old: JsonObject, outcome: String, oldFailed: List<String>, zone: ZoneId,
        given: String? = null,
    ): Observed {
        fun passedThen(i: Int, type: String) = "$i:$type" !in oldFailed
        val screenHas = mutableMapOf<String, Boolean>()
        val webHas = mutableMapOf<String, Boolean>()
        val probes = mutableMapOf<String, String>()
        task.checks.forEachIndexed { i, c ->
            when (c) {
                is Check.ScreenHas -> screenHas[Checks.screenKey(c)] = passedThen(i, "screen_has")
                is Check.WebHas -> webHas[Checks.webKey(c)] = passedThen(i, "web_has")
                is Check.ProbeEquals -> probes[c.probe] = if (passedThen(i, "probe_equals")) c.expected else ""
                else -> Unit
            }
        }
        val card = task.checks.filterIsInstance<Check.ConfirmationShows>().firstOrNull()
            ?.takeIf { c -> passedThen(task.checks.indexOf(c), "confirmation_shows") }
            ?.let { c -> listOfNotNull(c.action?.let { "action" to it }, c.target?.let { "target" to it }, c.content?.let { "content" to it }, c.amount?.let { "amount" to it }).toMap() }
        val answer = given ?: events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.answerOrReason?.takeIf { outcome == "succeeded" || outcome == "unverified" || outcome == "failed" }
            ?: old.str("answer").orEmpty()
        val goal = events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.goal ?: task.goal
        val ev = RunFacts.evidence(events, RECORDED_TOOLS, goal, answer)
        val end = events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.atMs ?: events.lastOrNull()?.atMs
        return Observed(
            outcome = outcome,
            answer = answer,
            evidence = ev,
            today = end?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate() },
            confirmation = card,
            screenHas = screenHas,
            probes = probes,
            steps = events.count { it is RunEvent.ModelReply && it.acted },
            wallMs = old.str("wallMs")?.toLongOrNull() ?: 0,
            inputTokens = 0, outputTokens = 0, cachedTokens = 0,
            failReason = old.str("failReason"),
            goal = goal,
            webHas = webHas,
            memoryUsed = events.filterIsInstance<RunEvent.MemoryUsed>().sumOf { it.ids.size },
            askedUser = events.count { it is RunEvent.ModelReply && it.acted && it.tool == "ask_user" },
            takeoverBarrier = RunFacts.takeoverBarrier(events, RECORDED_TOOLS),
        )
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    /** The verification reason that the removed "the value and the thing it belongs to are not the same place" rule gave in old records. */
    /** The "basis not found" recorded before the wording changed. */
    private val OLD_NOT_ON_SCREEN = "The basis of the answer cannot be found in the screen, web pages or command output"
    private val OLD_NOT_ONE_SOURCE = "The value in the answer and the thing it belongs to were not read from the same page or App"
}

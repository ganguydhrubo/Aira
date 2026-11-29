package com.ganguydhrubo.aira.core.safety.verify

import com.ganguydhrubo.aira.core.run.record.RunEvent
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId

/**
 * Offline rescoring: re-checks recorded runs with the current [Grounding] (no model calls). Skipped when no directory is set.
 *
 *   AIRA_RESCORE_DIR=/path/to/runs ./gradlew :core:test --tests '*RescoreRecordedRuns*' --rerun
 *
 * Finds every events.jsonl under the directory recursively; each check (verifier event) is paired with the finish it checked by [RecordedVerifications] (in either order) to get the answer,
 * the evidence is all screen-read text and all strings in tool results before the check (not including that finish itself), and relative dates are resolved at the time of that check (the zone is taken from
 * AIRA_RESCORE_ZONE, or the machine's if not set). The result is written to <directory>/rescore.tsv: run, the verdict and reason then, the backstop verdict now, the facts not found.
 */
class RescoreRecordedRuns {
    @Test fun rescore() {
        val dir = (System.getenv("AIRA_RESCORE_DIR") ?: System.getProperty("aira.rescore.dir"))?.let(::File)
        assumeTrue("AIRA_RESCORE_DIR not set", dir != null && dir.isDirectory)
        val zone = System.getenv("AIRA_RESCORE_ZONE")?.let(ZoneId::of) ?: ZoneId.systemDefault()
        val rows = mutableListOf("run\tthen\tthen_reason\tnow\tnot_found")
        dir!!.walk().filter { it.name == "events.jsonl" }.sorted().forEach { f ->
            val events = f.readLines().mapNotNull { runCatching { RunEvent.decode(it) }.getOrNull() }
            val goal = events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.goal.orEmpty()
            for ((i, fi) in RecordedVerifications.pairs(events)) {
                val e = events[i] as RunEvent.Verifier
                val answer = RecordedVerifications.answer(events, fi) ?: continue
                val g = Grounding.check(goal, answer, RecordedVerifications.sources(events, i, fi),
                    java.time.Instant.ofEpochMilli(e.atMs).atZone(zone).toLocalDate())
                val now = when (g.found) { true -> "found"; false -> "not_found"; null -> "nothing_checkable" }
                val thenReason = RecordedVerifications.arg(e.detailJson, "reason").orEmpty()
                rows += listOf(f.parentFile.name, e.verdict, thenReason, now, g.unmatched.joinToString(" | ") { "${it.kind}:${it.text}" })
                    .joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }
            }
        }
        File(dir, "rescore.tsv").writeText(rows.joinToString("\n") + "\n")
        println(rows.joinToString("\n"))
    }
}

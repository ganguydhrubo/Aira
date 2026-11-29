package com.ganguydhrubo.aira.core.learn.memory

import com.ganguydhrubo.aira.core.agent.isSitePlace
import com.ganguydhrubo.aira.core.agent.siteHost

import com.ganguydhrubo.aira.core.screen.observation.ObsKind
import com.ganguydhrubo.aira.core.screen.observation.PlaceKind
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.tool.PACKAGE_NAME_RE

/**
 * Compresses one run's events into a cross-session summary. A pure function that does not call a model: [label] turns tool names into UI wording, [appLabel] turns package names into app names.
 * Fragment tasks that only read the screen a few times and did nothing are not recorded ([record] returns null). Apps are stored by package name and sites by host name; these are stable facts, used to filter and trace.
 */
object TaskMemoryRecorder {

    fun record(
        goal: String,
        events: List<RunEvent>,
        now: Long,
        id: String,
        label: (String) -> String = { it },
        appLabel: (String) -> String = { it },
    ): TaskMemory? {
        val acts = events.filterIsInstance<RunEvent.Activity>()
        // No action was done (control-type actions were already excluded when recording), or only a quick glance: do not record
        if (acts.none { it.kind != "observe" } && acts.size < 2) return null

        val reads = events.filterIsInstance<RunEvent.Observed>().filter { it.kind == ObsKind.Read.wire && it.text.isNotBlank() }
        val readByStep: Map<Int, String> = reads.groupBy { it.step }.mapValues { (_, xs) -> xs.joinToString("\n") { it.text } }

        val steps = mutableListOf<TaskMemoryStep>()
        var lastObserve: String? = null
        for (a in acts.sortedBy { it.step }) {
            val what = listOfNotNull(label(a.label), where(a.target, appLabel), a.title?.takeIf(String::isNotBlank)).joinToString(" · ")
            val tags = listOfNotNull("sent outward".takeIf { a.outward && !a.failed }, "failed".takeIf { a.failed })
            val line = "Step ${a.step} $what" + if (tags.isEmpty()) "" else " (${tags.joinToString(", ")})"
            // Reading the same place repeatedly is recorded as one line
            if (a.kind == "observe" && line == lastObserve) continue
            lastObserve = if (a.kind == "observe") line else null
            steps += TaskMemoryStep(a.atMs, line.clip(LABEL_MAX), readByStep[a.step].orEmpty().clip(DETAIL_MAX))
        }
        if (steps.isEmpty()) return null

        return TaskMemory(
            id = id,
            goal = goal.clip(GOAL_MAX),
            conclusion = conclusion(events).clip(CONCLUSION_MAX),
            apps = apps(events, acts),
            sites = sites(events, acts),
            createdAt = now,
            steps = steps.take(STEP_MAX),
        )
    }

    /**
     * Only the outcome word ("done", "completed", "failed", ...), without the text of the answer or reason. Used for tasks whose answers mostly paraphrase what others wrote
     * (ones that read notifications, see [com.ganguydhrubo.aira.core.proactive.NoticeRuns]): the summary can be found by later tasks, so that text is not kept.
     */
    fun outcome(events: List<RunEvent>): String = conclusion(events, text = false)

    /** One-sentence conclusion: first the outcome judged after the answer was handed in, otherwise the task's own outcome. When [text] is false only the outcome word is kept. */
    private fun conclusion(events: List<RunEvent>, text: Boolean = true): String {
        events.filterIsInstance<RunEvent.OutcomeJudged>().lastOrNull()?.let { j ->
            val word = when (j.outcome) {
                "done" -> "Done"
                "partial" -> "Only partly done"
                "not_possible" -> "Not done"
                else -> ""
            }
            return listOf(word, j.reason.takeIf { text }.orEmpty()).filter { it.isNotBlank() }.joinToString(": ")
        }
        events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.let { e ->
            val word = when (e.outcome) {
                "succeeded" -> "Completed"
                "unverified" -> "Completed (unverified)"
                "failed" -> "Failed"
                "cancelled" -> "Cancelled"
                "error" -> "Error"
                else -> ""
            }
            return listOf(word, e.answerOrReason.takeIf { text }.orEmpty()).filter { it.isNotBlank() }.joinToString(": ")
        }
        return ""
    }

    private fun apps(events: List<RunEvent>, acts: List<RunEvent.Activity>): List<String> =
        (acts.mapNotNull { it.target }.filter { PACKAGE_NAME_RE.matches(it) } +
            events.filterIsInstance<RunEvent.Observed>().mapNotNull { it.place?.takeIf { p -> p.kind == PlaceKind.App }?.name })
            .distinct().take(APP_MAX)

    private fun sites(events: List<RunEvent>, acts: List<RunEvent.Activity>): List<String> =
        (acts.mapNotNull { it.target }.filter { it.isSitePlace() }.map { it.siteHost().trim() } +
            events.filterIsInstance<RunEvent.Observed>().mapNotNull { it.place?.takeIf { p -> p.kind == PlaceKind.Site }?.name })
            .distinct().take(SITE_MAX)

    /** A human-readable description of an activity target: "Site <domain>" keeps only the domain, a package name becomes an app name, anything else (URL, query) stays as is; blank gives null. */
    private fun where(target: String?, appLabel: (String) -> String): String? = target?.let {
        when {
            it.isBlank() -> null
            it.isSitePlace() -> it.siteHost().trim()
            PACKAGE_NAME_RE.matches(it) -> appLabel(it)
            else -> it
        }
    }

    /** The target of a web page screen in the run record is written as "Site <domain>". */

    private const val GOAL_MAX = 120
    private const val CONCLUSION_MAX = 200
    private const val LABEL_MAX = 200
    private const val DETAIL_MAX = 800
    private const val STEP_MAX = 60
    private const val APP_MAX = 8
    private const val SITE_MAX = 8

    private fun String.clip(max: Int): String = if (length <= max) this else take(max) + "…"
}

package com.ganguydhrubo.aira.task.ui

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.core.run.record.PlaybackMark
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.record.RunStore
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class PlaybackStep(
    val step: Int, val tool: String?, val beforeId: Int?, val afterId: Int?,
    val mark: PlaybackMark? = null, val succeeded: Boolean = true, val legacy: Boolean = false,
    val callId: String? = null, val failure: String? = null, val elementClick: Boolean = false,
) {
    /** A frame that was not captured is not a lost file, and no blank playback item is generated. */
    val frames: List<PlaybackFrame> get() = if (legacy) listOfNotNull(beforeId?.let { PlaybackFrame(it, null) })
        else listOfNotNull(beforeId?.let { PlaybackFrame(it, false) }, afterId?.let { PlaybackFrame(it, true) })
}

data class PlaybackFrame(val screenshotId: Int, val after: Boolean?)
data class ReplayFrame(val stepIndex: Int, val frame: PlaybackFrame, val mark: PlaybackMark?) {
    val resultOnly: Boolean get() = frame.after == true
}
data class ReportPage(val title: String, val stepIndex: Int, val screenshotId: Int)
data class PlaybackStage(val stepIndex: Int, val title: String, val screenshotId: Int? = null)
data class TaskReport(
    val header: TimelineHeader, val answer: String, val playback: List<PlaybackStep>,
    val frames: List<ReplayFrame> = emptyList(), val pages: List<ReportPage> = emptyList(),
    val stages: List<PlaybackStage> = emptyList(), val missingFrames: Int = 0,
)

/** Reads only the run record, and holds no tool dispatcher, device port or task execution entry. */
class TaskReportViewModel(private val store: RunStore, val runId: String) {
    fun load(): TaskReport? {
        val timeline = RunTimelineViewModel(store, runId).load() as? TimelineUi.Ready ?: return null
        val events = store.events(runId)
        val answer = store.summary(runId)?.answerOrReason
            ?: events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()?.answerOrReason.orEmpty()
        val steps = playbackSteps(events)
        val all = steps.flatMapIndexed { index, step -> step.frames.map {
            ReplayFrame(index, it, step.mark.takeIf { _ -> it.after == false })
        } }
        val available = all.filter { screen(it.frame.screenshotId)?.length()?.let { n -> n > 0 } == true }
        val pages = keyPages(events, answer, steps, available)
        val frames = available
        return TaskReport(timeline.header, answer, steps, frames, pages, stages(steps, frames, pages), all.size - available.size)
    }

    fun screen(id: Int): File? = store.screen(runId, id)

    companion object {
        const val FRAME_DURATION_MS = 2_400L
        const val TRANSITION_MS = 360

        internal fun playbackSteps(events: List<RunEvent>): List<PlaybackStep> {
            val recorded = events.filterIsInstance<RunEvent.TaskPlayback>()
            val results = events.filterIsInstance<RunEvent.ToolResult>()
            val targets = events.filterIsInstance<RunEvent.ActionTarget>()
            if (recorded.isNotEmpty()) return recorded.map { e ->
                val result = results.lastOrNull { it.step == e.step && it.tool == e.tool && it.callId == e.callId }
                val target = targets.lastOrNull { it.step == e.step && it.tool == e.tool && it.callId == e.callId }
                val elementClick = e.tool in setOf("phone_tap", "web_tap") && target?.let { isElementClick(it.argsJson) } == true
                val failure = if (e.succeeded) null else result?.let { RunTimelineViewModel.failureLabel(it.resultJson) }
                    ?: tr(R.string.playback_error_unknown)
                PlaybackStep(e.step, e.tool, e.beforeId, e.afterId,
                    e.mark?.takeIf { e.succeeded && it.valid() && e.beforeId != null }?.let { if (elementClick) it.copy(approximate = true) else it }, e.succeeded, callId = e.callId, failure = failure, elementClick = elementClick)
            }
            // An old record has no actual action coordinates, and they are not guessed from the model plan.
            return events.filterIsInstance<RunEvent.Media>().distinctBy { it.mediaId }
                .map { PlaybackStep(it.step, null, it.mediaId, null, legacy = true) }
        }

        private fun isElementClick(args: String): Boolean {
            val o = runCatching { Json.parseToJsonElement(args) as? JsonObject }.getOrNull() ?: return false
            val ref = (o["ref"] as? JsonPrimitive)?.contentOrNull
            return ref?.let { !Regex("^@v[1-9]\\d*$").matches(it) } ?: ("element" in o)
        }

        /** Key pages and stages are located by the evidence screenshot, and cannot be replaced by the action picture from before it was opened. */
        internal fun framePosition(frames: List<ReplayFrame>, screenshotId: Int?, stepIndex: Int = 0): Int {
            val exact = frames.indexOfFirst { it.frame.screenshotId == screenshotId }
            return if (exact >= 0) exact else frames.indexOfFirst { it.stepIndex >= stepIndex }.coerceAtLeast(0)
        }

        internal fun frameDuration(frame: ReplayFrame): Long =
            if (frame.frame.after == false) 1_200L else FRAME_DURATION_MS

        /** Select only page text quoted in the body, and link screenshots through observation ID -> actual call, and do not guess batch sub-actions by round. */
        internal fun keyPages(events: List<RunEvent>, answer: String, steps: List<PlaybackStep>, frames: List<ReplayFrame>): List<ReportPage> {
            val normalizedAnswer = normalize(answer)
            val activities = events.filterIsInstance<RunEvent.Activity>()
            val pages = events.filterIsInstance<RunEvent.Observed>().mapNotNull { obs ->
                val activity = activities.firstOrNull { obs.id > 0 && obs.id in it.obsIds && it.callId != null } ?: return@mapNotNull null
                val index = steps.indexOfFirst { it.callId == activity.callId }
                if (index < 0) return@mapNotNull null
                val frame = frames.lastOrNull { it.stepIndex == index && it.frame.after == true } ?: return@mapNotNull null
                val title = (listOfNotNull(obs.title) + obs.text.lineSequence().toList()).map(String::trim)
                    .filter { it.length in 8..90 && '\t' !in it && !it.startsWith(com.ganguydhrubo.aira.core.safety.verify.Grounding.APP_HEADER) }
                    .filter { normalize(it).length >= 8 && normalize(it) in normalizedAnswer }
                    .maxByOrNull { normalize(it).length } ?: return@mapNotNull null
                ReportPage(title, index, frame.frame.screenshotId)
            }.distinctBy { normalize(it.title) }.takeLast(4)
            if (pages.isNotEmpty()) return pages
            // With no confirmable quoted page, it only promises that this is the picture when the record ended.
            return frames.lastOrNull()?.let { listOf(ReportPage(tr(R.string.report_final_page), it.stepIndex, it.frame.screenshotId)) }.orEmpty()
        }

        internal fun stages(steps: List<PlaybackStep>, frames: List<ReplayFrame>, pages: List<ReportPage>): List<PlaybackStage> {
            val available = frames.map { it.stepIndex }.distinct()
            if (available.isEmpty()) return emptyList()
            val result = mutableListOf(PlaybackStage(available.first(), tr(R.string.playback_stage_start)))
            available.firstOrNull { steps[it].tool in setOf("phone_type_text", "phone_clear_text", "web_type") }
                ?.let { result += PlaybackStage(it, tr(R.string.playback_stage_input)) }
            result += pages.map { PlaybackStage(it.stepIndex, it.title, it.screenshotId) }
            // When the same step is both a start/input stage and has an evidence page, keep the entry that goes straight to the evidence.
            return result.asReversed().distinctBy { it.stepIndex }.sortedBy { it.stepIndex }
        }

        private fun normalize(s: String) = s.filter { it.isLetterOrDigit() }.lowercase()

        internal fun excerpt(answer: String): String {
            val text = answer.trim()
            return if (text.length <= 240) text else text.take(240).trimEnd() + "…"
        }
    }
}

package com.ganguydhrubo.aira.task.ui

import com.ganguydhrubo.aira.core.run.record.PlaybackMark
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.record.RunStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TaskReportViewModelTest {
    @get:Rule val texts = PlainTexts()
    @get:Rule val tmp = TemporaryFolder()
    private val store by lazy { RunStore(tmp.root, { null }, 30, { 1_760_000_000_000L }) { it } }

    @Test fun reportPreservesFullMarkdownAndOutcome() {
        val answer = "## Result\n" + "Full answer".repeat(200) + "\n| Train | Fare |\n| --- | --- |\n| G6042 | 302 |"
        val h = store.open("Check train tickets")
        h.event(RunEvent.TaskStarted(1, "Check train tickets", "m"))
        h.event(RunEvent.TaskEnded(2001, "succeeded", answer))
        h.event(RunEvent.OutcomeJudged(2002, "partial", "Some trains were not found"))
        h.close()
        val report = TaskReportViewModel(store, h.runId).load()!!
        assertEquals(answer, report.answer)
        assertEquals("Only partly done", report.header.outcome)
        assertTrue(report.playback.isEmpty())
        assertEquals(241, TaskReportViewModel.excerpt(answer).length)
        assertEquals("Short answer", TaskReportViewModel.excerpt("Short answer"))
    }

    @Test fun preservesBeforeAfterAndBatchActionsInTheSameStep() {
        val events = listOf(
            RunEvent.TaskPlayback(1, 4, "phone_tap", "a", 10, 11, PlaybackMark("tap", 900, 50)),
            RunEvent.TaskPlayback(2, 4, "phone_swipe", "b", 12, null, PlaybackMark("swipe", 500, 800, 500, 300), source = "batch"),
            RunEvent.Media(3, 11, 4, null),
        )
        val steps = TaskReportViewModel.playbackSteps(events)
        assertEquals(2, steps.size)
        assertEquals(listOf(PlaybackFrame(10, false), PlaybackFrame(11, true)), steps[0].frames)
        assertEquals(listOf(PlaybackFrame(12, false)), steps[1].frames)
        assertEquals("swipe", steps[1].mark!!.kind)
    }

    @Test fun legacyRecordsNeverInventMarkersOrDuplicateBeforeAfter() {
        val steps = TaskReportViewModel.playbackSteps(listOf(
            RunEvent.Media(1, 8, 2, "com.x"), RunEvent.Media(2, 8, 2, "com.x"), RunEvent.Media(3, 9, 2, "com.x"),
        ))
        assertEquals(2, steps.size)
        assertTrue(steps.all { it.legacy && it.mark == null && it.frames.size == 1 && it.frames.single().after == null })
    }

    @Test fun invalidOrFailedMarkersAreHiddenAndMissingRecordsAreExplicit() {
        val steps = TaskReportViewModel.playbackSteps(listOf(
            RunEvent.TaskPlayback(1, 1, "phone_tap", "a", 10, 11, PlaybackMark("tap", -1, 50)),
            RunEvent.TaskPlayback(2, 2, "phone_tap", "b", 12, 13, PlaybackMark("tap", 500, 50), succeeded = false),
            RunEvent.TaskPlayback(3, 3, "phone_tap", "c", null, 14, PlaybackMark("tap", 500, 50)),
        ))
        assertTrue(steps.all { it.mark == null })
        assertNull(TaskReportViewModel(store, "../../other").load())
        val h = store.open("Failure test")
        h.event(RunEvent.TaskEnded(2, "failed", "Request limited")); h.close()
        val r = TaskReportViewModel(store, h.runId).load()!!
        assertEquals("Request limited", r.answer)
        assertNotEquals("Done", r.header.outcome)
        assertNull(TaskReportViewModel(store, h.runId).screen(12))
    }
    @Test fun launchWithoutBeforeFrameAndUnavailableFilesNeverCreateBlankPlaybackItems() {
        val h = store.open("Task with a real record")
        h.media(2, byteArrayOf(1)); h.media(4, byteArrayOf(2))
        h.event(RunEvent.TaskPlayback(1, 1, "phone_launch_app", "a", null, 2))
        h.event(RunEvent.TaskPlayback(2, 2, "phone_tap", "b", 3, 4, PlaybackMark("tap", 500, 500)))
        h.event(RunEvent.TaskEnded(3, "succeeded", "Done")); h.close()
        val r = TaskReportViewModel(store, h.runId).load()!!
        assertEquals(listOf(2, 4), r.frames.map { it.frame.screenshotId })
        assertEquals(1, r.missingFrames) // null was never captured, so it is not counted as a missing file
        assertTrue(r.frames.all { it.mark == null }) // only the after frame is left; the tap circle must not move to the after frame
        assertEquals("Final recorded page", r.pages.single().title)
    }

    @Test fun keyPagesRequireAnswerEvidenceAndExactCallAssociation() {
        val steps = listOf(
            PlaybackStep(1, "phone_clear_text", 1, 2, callId = "clear"),
            PlaybackStep(2, "phone_tap", 3, 4, callId = "read"),
            PlaybackStep(2, "phone_tap", 5, 6, callId = "other"),
        )
        val frames = steps.flatMapIndexed { i, s -> s.frames.map { ReplayFrame(i, it, null) } }
        val events = listOf(
            RunEvent.Observed(1, 1, "Cleared the input box", id = 1),
            RunEvent.Activity(2, 1, "act", "phone_clear_text", obsIds = listOf(1), callId = "clear"),
            RunEvent.Observed(3, 2, "Author\nBest citywalk season at Marine Park\nUnrelated body text", id = 2),
            RunEvent.Activity(4, 2, "act", "phone_tap", obsIds = listOf(2), callId = "read"),
            RunEvent.Observed(5, 2, "Best citywalk season at Marine Park", id = 3),
            RunEvent.Activity(6, 2, "act", "phone_tap", obsIds = listOf(3), callId = "read"),
        )
        val pages = TaskReportViewModel.keyPages(events, "Recommend \"Best citywalk season at Marine Park\", this note.", steps, frames)
        assertEquals(listOf(ReportPage("Best citywalk season at Marine Park", 1, 4)), pages)
        assertEquals(listOf(0, 1), TaskReportViewModel.stages(steps, frames, pages).map { it.stepIndex })
        assertTrue(TaskReportViewModel.FRAME_DURATION_MS >= 2400)
    }

}

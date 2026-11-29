package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.screen.observation.ObsKind
import com.ganguydhrubo.aira.core.screen.observation.Observation
import com.ganguydhrubo.aira.core.screen.observation.Place
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.tool.ToolExecution
import com.ganguydhrubo.aira.core.tool.Verb
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskProgressTest {
    @Test fun progressBlockMergesQuantityAndBoundaryWithoutLeakingIntoNarration() {
        val first = CompletionPlanBlock.extract("""
            <task_progress>{"criteria":["All 36 are saved"],"metric":{"name":"Saved","done":12,"total":36,"boundary":"Item 12"},"complete":false}</task_progress>
            Keep saving
        """.trimIndent())
        assertEquals("Keep saving", first.text)
        assertTrue(first.errors.isEmpty())
        val plan = CompletionPlan().apply(first.updates.single())
        assertEquals(listOf("All 36 are saved"), plan.criteria)
        assertEquals(12, plan.metric?.done)
        assertEquals("Item 12", plan.metric?.boundary)
        assertFalse(plan.complete)

        val update = CompletionPlanBlock.extract("""<task_progress>{"metric":{"done":36,"boundary":"Item 36"}}</task_progress>""")
        val done = plan.apply(update.updates.single())
        assertEquals(36, done.metric?.done)
        assertEquals(36, done.metric?.total)
        assertEquals("Item 36", done.metric?.boundary)
        assertTrue(done.complete)
        assertEquals("Saved · 36/36 · Item 36", done.metric?.state()?.display)

        val event = RunEvent.decode(RunEvent.encode(done.event(7))) as RunEvent.Criteria
        assertEquals(RunEvent.Progress("Saved", 36, 36, "Item 36"), event.progress)
        assertTrue(event.complete)
    }

    @Test fun explicitCriteriaCompletionDoesNotRequireAMetric() {
        val parsed = CompletionPlanBlock.extract("""<task_progress>{"criteria":["The goal is answered"],"complete":true}</task_progress>Done""")
        val plan = CompletionPlan().apply(parsed.updates.single())
        assertTrue(plan.complete)
        assertNull(plan.metric)
        assertEquals("Done", parsed.text)
    }

    @Test fun invalidConfirmationsAndDuplicatesCannotAdvanceOrRefreshTheChecklist() {
        val events = mutableListOf<RunEvent>()
        val tracker = TaskProgressTracker({ 0L }, events::add)
        fun update(step: Int, json: String) = tracker.accept("<task_progress>$json</task_progress>", step)
        update(1, """{"criteria":["A","B"]}""")
        update(2, """{"confirmed":[{"id":1,"evidence":"observed A"}]}""")
        update(3, """{"confirmed":[{"id":3,"evidence":"out of range"}]}""")
        update(4, """{"confirmed":[{"id":2,"evidence":"  "}]}""")
        update(4, """{"criteria":["B","A"]}""")
        update(5, """{"confirmed":[{"id":1,"evidence":"A again"}]}""")
        assertEquals(3, events.filterIsInstance<RunEvent.State>().count { it.name == "task_progress_invalid" })
        assertEquals(2, events.filterIsInstance<RunEvent.Criteria>().size)
        assertEquals(GoalChecklist(listOf("A", "B"), setOf(1), true), tracker.state(5)?.goals)
        update(6, """{"confirmed":[{"id":2,"evidence":"observed B"}]}""")
        assertEquals(GoalChecklist(listOf("A", "B"), setOf(1, 2), false), tracker.state(10)?.goals)
        assertNull(tracker.pending(10))
        val saved = RunEvent.decode(RunEvent.encode(events.last())) as RunEvent.Criteria
        assertEquals(setOf(1, 2), saved.confirmedIds)
    }

    @Test fun subquantityForSingleGoalDoesNotFinishTheTask() {
        val tracker = TaskProgressTracker({ 0L }) {}
        tracker.accept("""<task_progress>{"criteria":["Summarise five notes"],"metric":{"name":"Read","scope":"part","done":4,"total":5}}</task_progress>""", 1)
        tracker.accept("""<task_progress>{"metric":{"done":5}}</task_progress>""", 2)
        assertFalse(tracker.plan.complete)
        tracker.accept("""Summary done<task_progress>{"confirmed":[{"id":1,"evidence":"Gave a three-point summary"}]}</task_progress>""", 3)
        assertTrue(tracker.plan.complete)
    }

    @Test fun malformedProgressIsRemovedAndReportedWithoutBreakingTheReply() {
        val parsed = CompletionPlanBlock.extract("""<task_progress>{"metric":{"done":-1}}</task_progress>Continue""")
        assertEquals("Continue", parsed.text)
        assertTrue(parsed.updates.isEmpty())
        assertTrue(parsed.errors.isNotEmpty())
        assertFalse(CompletionPlan().complete)
    }

    @Test fun incompleteProgressIsHiddenFromStreamingAndReportedAtTheEnd() {
        assertEquals("Saving", CompletionPlanBlock.visible("Saving<task_pro"))
        assertEquals("Saving", CompletionPlanBlock.visible("Saving<task_progress>{\"done\":"))
        assertEquals("BeforeAfter", CompletionPlanBlock.visible("Before<task_progress>{\"done\":1}</task_progress>After"))
        val parsed = CompletionPlanBlock.extract("Continue<task_progress>{\"done\":")
        assertEquals("Continue", parsed.text)
        assertTrue(parsed.errors.any { "unclosed" in it })
    }

    @Test fun onlyRealNewDataResetsTheStreak() {
        val tracker = NewDataTracker()
        fun seen(text: String, verb: Verb = Verb.Observe) = tracker.after(verb, exec(text))
        assertFalse(seen("Item 1"))
        assertFalse(seen("Item 1"))
        assertEquals(1, tracker.stale)
        assertFalse(seen("Item 1", Verb.Tap)) // A non-gathering call neither resets nor increments
        assertEquals(1, tracker.stale)
        assertFalse(seen("Item 2", Verb.Scroll))
        assertEquals(0, tracker.stale)
        assertFalse(seen("Item 2", Verb.Scroll))
        assertFalse(seen("Item 2", Verb.Scroll))
        assertTrue(seen("Item 2", Verb.Scroll))
        assertEquals(NewDataTracker.LIMIT, tracker.stale)
    }

    @Test fun overlappingScreensWithAnyNewContentAreProgress() {
        val tracker = NewDataTracker()
        assertFalse(tracker.after(Verb.Scroll, exec("Old item\nNew item 1")))
        assertFalse(tracker.after(Verb.Scroll, exec("New item 1\nNew item 2")))
        assertEquals(0, tracker.stale)
    }

    private fun exec(text: String) = ToolExecution(
        buildJsonObject { put("ok", true) },
        observations = listOf(Observation(ObsKind.Read, text, place = Place.app("example.app"))),
    )
}

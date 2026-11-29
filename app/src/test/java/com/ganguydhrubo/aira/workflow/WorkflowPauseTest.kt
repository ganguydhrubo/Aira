package com.ganguydhrubo.aira.workflow

import com.ganguydhrubo.aira.core.run.PauseFlag
import com.ganguydhrubo.aira.settings.AesGcmKeyCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator

/** The workflow when Aira is paused: it does not start or continue, one in progress stops at the next step, and after resuming it does not carry on by itself. */
class WorkflowPauseTest {
    @get:Rule val tmp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun store() = WorkflowStore(File(tmp.root, "workflows.bin"), AesGcmKeyCipher { key }) { 1000L }
    private val steps = listOf(WorkflowStep(title = "Find", instruction = "Find materials"), WorkflowStep(title = "Plan", instruction = "Make a plan"))
    private var paused = false
    private val launched = mutableListOf<WorkflowDispatch>()

    private fun refused(action: () -> Unit) {
        try { action(); fail("expected Paused") } catch (e: WorkflowException) { assertEquals(WorkflowProblem.Paused, e.problem) }
    }

    @Test fun startIsRefusedWhilePaused() {
        val store = store()
        val runtime = WorkflowRuntime(store, PauseFlag { paused }) { launched += it }
        paused = true
        refused { runtime.start(store.saveTemplate("t", 0, "Study", steps), "x") }
        assertTrue(launched.isEmpty())
        assertTrue(store.data.value.runs.isEmpty())
    }

    @Test fun runningStepFinishingWhilePausedDoesNotDispatchTheNextStep() {
        val store = store()
        val runtime = WorkflowRuntime(store, PauseFlag { paused }) { launched += it }
        val id = runtime.start(store.saveTemplate("t", 0, "Study", steps), "trip")
        val first = launched.single()
        store.claim(first.attemptId)

        paused = true
        runtime.haltForPause()
        runtime.complete(first.attemptId, true, "Gathered")

        assertEquals(1, launched.size)
        assertEquals(WorkflowPhase.Paused, store.data.value.runs.single { it.id == id }.phase)
        // Continue cannot be tapped during the pause; after resuming it does not run by itself either, and the user must tap continue.
        refused { runtime.resume(id) }
        paused = false
        runtime.retrySave()
        assertEquals(1, launched.size)
        runtime.resume(id)
        assertEquals(2, launched.size)
    }

    @Test fun dispatchedButUnclaimedStepIsMarkedPausedForReview() {
        val store = store()
        val runtime = WorkflowRuntime(store, PauseFlag { paused }) { launched += it }
        val id = runtime.start(store.saveTemplate("t", 0, "Study", steps), "trip")

        paused = true
        runtime.haltForPause()

        val run = store.data.value.runs.single { it.id == id }
        assertEquals(WorkflowPhase.Review, run.phase)
        assertEquals(PauseFlag.REASON, run.current?.problem)
        // A late "did not start because of the pause" from the task service side will not change it again.
        runtime.complete(launched.single().attemptId, false, "", PauseFlag.REASON)
        assertEquals(WorkflowPhase.Review, store.data.value.runs.single { it.id == id }.phase)
    }
}

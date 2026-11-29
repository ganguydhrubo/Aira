package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.safety.gate.ConfirmationRequest
import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EvalHooksTest {
    private val hooks = EvalHooks()

    @After fun reset() { hooks.reset() }

    @Test fun autoAnswerUsedWhenSet() {
        var asked: Pair<String, List<String>?>? = null
        hooks.autoAnswer = { prompt, options -> asked = prompt to options; "Pick the first" }
        assertEquals("Pick the first", hooks.answerFor(TaskState.WaitingInput("Which one?", listOf("A", "B"))))
        assertEquals("Which one?" to listOf("A", "B"), asked)
        // Only answers questions; other states are left alone
        assertNull(hooks.answerFor(TaskState.Running(3, "")))
    }

    @Test fun noHookMeansWaitForUser() {
        assertNull(hooks.answerFor(TaskState.WaitingInput("Which one?")))
        // If the hook does not answer (returns empty), it waits for the user the same way, until the evaluation times out
        hooks.autoAnswer = { _, _ -> null }
        assertNull(hooks.answerFor(TaskState.WaitingInput("Which one?")))
        hooks.autoAnswer = { _, _ -> "  " }
        assertNull(hooks.answerFor(TaskState.WaitingInput("Which one?")))
    }

    @Test fun autoDecideOnlyForConfirmation() {
        val r = ConfirmationRequest(IrrevAction.delete, "Notes", "Delete", null, "com.notes")
        assertNull(hooks.decisionFor(TaskState.WaitingConfirmation(r)))
        var seen: ConfirmationRequest? = null
        hooks.autoDecideConfirmation = { seen = it; false }
        assertEquals(false, hooks.decisionFor(TaskState.WaitingConfirmation(r)))
        assertEquals(r, seen)
        assertNull(hooks.decisionFor(TaskState.WaitingInput("?")))
        hooks.reset()
        assertNull(hooks.autoDecideConfirmation)
    }
}

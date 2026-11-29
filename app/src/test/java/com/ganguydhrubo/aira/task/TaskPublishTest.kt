package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.TaskState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A final state reported by the loop itself is not written out through publishing: the final state is written only by TaskRun.end after this run's id has been recorded,
 * otherwise the UI receives the end first with an empty run id, and the card has no "View process".
 */
class TaskPublishTest {
    @Test fun loopTerminalStatesAreNotPublished() {
        assertFalse(TaskService.loopMayPublish(TaskState.Succeeded("ok")))
        assertFalse(TaskService.loopMayPublish(TaskState.Failed("x", FailKind.GaveUp)))
        assertFalse(TaskService.loopMayPublish(TaskState.Cancelled))
        assertFalse(TaskService.loopMayPublish(TaskState.Idle))
        assertTrue(TaskService.loopMayPublish(TaskState.Running(1, "Look at the screen", "phone_observe")))
        assertTrue(TaskService.loopMayPublish(TaskState.WaitingInput("Which one?", null)))
    }
}

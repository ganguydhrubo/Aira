package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.settings.ProviderConfig
import com.ganguydhrubo.aira.settings.Provider
import org.junit.Assert.assertEquals
import org.junit.Test

class RetestHintTest {
    private val untested = Provider("p1", "Local", ProviderConfig.Kind.OpenAiCompat, "http://127.0.0.1:8000/v1", models = emptyList())
    private val hint = { name: String -> "retest $name" }

    /** The model failed and the main model did not pass its test: the reason is followed by a new line pointing to that provider's "Retest". */
    @Test fun modelFailureWithUntestedMainPointsToRetest() {
        val end = RetestHint.apply(TaskState.Failed("Model not found.", FailKind.Model), untested, hint)
        assertEquals(TaskState.Failed("Model not found.\nretest Local", FailKind.Model), end)
    }

    /** The main model passed its test, or the problem is not the model: returned as is. */
    @Test fun otherEndsStayAsTheyAre() {
        val model = TaskState.Failed("Model not found.", FailKind.Model)
        assertEquals(model, RetestHint.apply(model, null, hint))
        val guard = TaskState.Failed("Stopped safely.", FailKind.Guard)
        assertEquals(guard, RetestHint.apply(guard, untested, hint))
        assertEquals(TaskState.Cancelled, RetestHint.apply(TaskState.Cancelled, untested, hint))
    }
}

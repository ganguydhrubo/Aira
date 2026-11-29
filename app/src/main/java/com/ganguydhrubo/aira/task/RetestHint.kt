package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.settings.Provider

/**
 * The task failed because of the model, and the main model has not passed its test at that provider yet ([untested], see [com.ganguydhrubo.aira.settings.ProviderStore.untestedMainProvider]):
 * start a new line after the reason pointing to that provider's "Test again" ([hint] gives this sentence using the provider's name). Other outcomes are returned as they are.
 */
internal object RetestHint {
    fun apply(end: TaskState, untested: Provider?, hint: (String) -> String): TaskState =
        if (end is TaskState.Failed && end.kind == FailKind.Model && untested != null) {
            end.copy(reason = end.reason + "\n" + hint(untested.name))
        } else end
}

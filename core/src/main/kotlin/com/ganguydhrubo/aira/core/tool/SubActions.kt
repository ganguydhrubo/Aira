package com.ganguydhrubo.aira.core.tool

import com.ganguydhrubo.aira.core.model.Part

/**
 * An action inside a tool that does not touch the UI itself (a page script) is handed back to the loop to execute: guards, the lock-screen gate, the irreversibility judgement and the run record are all the same as when the model calls this tool alone.
 * When blocked and not executed, error in the result is confirmation_required / guard_stopped / target_unresolved, and executed is false.
 */
fun interface SubActions {
    suspend fun run(call: Part.ToolCall): ToolExecution
}

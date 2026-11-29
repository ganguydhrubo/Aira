package com.ganguydhrubo.aira.core.safety.guard

import com.ganguydhrubo.aira.core.model.Part
import kotlinx.serialization.json.JsonObject

/** Guard for tools that do not touch the screen (sandbox and the like), one per task; the screen guard does not look at these tools. */
interface OffScreenGuard {
    /** The verdict to stop; null when there is no stop. */
    val stop: GuardVerdict?

    /** The result returned instead of running when the quota of these tools is used up; null when it is not. */
    fun exhausted(tool: String): JsonObject?

    /** Adjusts the call to the remaining quota before running; returned unchanged when no adjustment is needed. */
    fun capTimeout(call: Part.ToolCall, args: JsonObject): Part.ToolCall

    /** The verdicts after running. */
    fun result(tool: String, args: JsonObject, content: JsonObject): List<GuardVerdict>
}

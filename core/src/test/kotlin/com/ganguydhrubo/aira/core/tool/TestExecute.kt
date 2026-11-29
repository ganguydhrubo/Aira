package com.ganguydhrubo.aira.core.tool

import com.ganguydhrubo.aira.core.model.Part
import kotlinx.serialization.json.JsonObject
import com.ganguydhrubo.aira.core.assembly.toolDispatcher

/** Drive the dispatcher directly in tests (testing the tool itself, not the execution order); product code can only get a credential through the execution entry. */
internal suspend fun ToolDispatcher.execute(call: Part.ToolCall, step: Int? = null, sub: SubActions? = null): ToolExecution =
    execute(call, ActionPass(), step, sub)

/** Ask for a tool's declaration by name in tests (product code asks through this task's dispatcher). */
internal fun isWritingTool(name: String, @Suppress("UNUSED_PARAMETER") args: JsonObject): Boolean = toolDispatcher(FakeScreen()).writesScreen(name)

internal fun isSandboxTool(name: String): Boolean = toolDispatcher(FakeScreen()).index[name]?.capability == "sandbox"

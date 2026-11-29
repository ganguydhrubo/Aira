package com.ganguydhrubo.aira.core.tool

import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.prompt.Prompts

/**
 * This task's tools: [all] is all the tools the capabilities and the core may offer (in the order sent to the model), and what this task can call is filtered by configuration.
 * Each call finds the tool by name and then executes it; the dispatcher knows no specific tool. [groupOf] gives the group a tool belongs to (see [ToolGroups]; null for always-present).
 */
internal class ToolRegistry(
    private val ctx: ToolContext,
    private val all: List<AgentTool>,
    private val groupOf: (AgentTool) -> String? = { null },
    private val dynamicCapabilities: Set<String> = emptySet(),
) {
    private val declared: Map<String, AgentTool> = all.associateBy { it.name }
    private fun dynamic(tool: AgentTool) = tool.capability in dynamicCapabilities
    private val tools: Map<String, AgentTool> = all.filter { !dynamic(it) && it.available(ctx) }.associateBy { it.name }

    init {
        check(declared.size == all.size) { "duplicate tool names" }
    }

    operator fun get(name: String): AgentTool? = declared[name]?.let { tool ->
        if (dynamic(tool)) tool.takeIf { it.available(ctx) } else tools[name]
    }

    /** Look up a tool declaration by name (risk, judgement target...), including ones this task does not offer; null for an unknown name. */
    fun declared(name: String): AgentTool? = declared[name]

    private data class RegisteredSlot(val tool: AgentTool, val slot: ToolGroups.Slot)

    /**
     * An ordinary tool freezes its definition the first time the catalogue is fetched; a dynamic capability also freezes the immutable definition text, but filters by the current port each time.
     * The short description of an entry is in prompts/entries/<tool name>.md, and its parameters are the same as the full text.
     */
    private val frozen: List<RegisteredSlot> by lazy {
        all.filter { dynamic(it) || tools.containsKey(it.name) }
            .filter { dynamic(it) || it.offered(ctx) }
            .map { t ->
                val d = t.def(ctx)
                RegisteredSlot(t, ToolGroups.Slot(
                    d.spec(),
                    t.entry?.let { ToolDef(d.name, Prompts.entry(d.name), d.props, d.required).spec() },
                    groupOf(t),
                ))
            }
    }

    private fun currentSlots(): List<ToolGroups.Slot> = frozen.filter { registered ->
        !dynamic(registered.tool) || registered.tool.available(ctx) && registered.tool.offered(ctx)
    }.map { it.slot }

    /** All the tools this task offers right now (every group expanded, full text). */
    fun definitions(): List<ToolSpec> = currentSlots().map { it.full }

    /** The tools sent to the model now: only the groups in [expanded] are expanded (see [ToolGroups.layout]). */
    fun layered(expanded: Set<String>, extra: Map<String, List<ToolSpec>>): List<ToolSpec> =
        ToolGroups.layout(currentSlots(), expanded, extra)

    /** An entry tool in group [group] is being sent to the model now. */
    fun hasEntry(group: String): Boolean = currentSlots().any { it.group == group && it.entry != null }

    /** The tool names in group [group] being sent to the model now (in registration order). */
    fun members(group: String): List<String> = currentSlots().filter { it.group == group }.map { it.full.name }

    /** The tool names that can go into do_steps (including ones this task does not offer), in registration order. */
    fun batchable(): List<String> = declared.values.filter { it.batchable }.map { it.name }

    /** The names listed in the "unknown tool" explanation: the ones available now (the group that does not touch the screen is judged by the runtime being ready, so it is not listed). */
    fun listedNames(): List<String> = all.filter { tool ->
        !tool.offScreen && if (dynamic(tool)) tool.available(ctx) else tools.containsKey(tool.name)
    }.map { it.name }
}

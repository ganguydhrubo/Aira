package com.ganguydhrubo.aira.core.tool

import com.ganguydhrubo.aira.core.model.ToolSpec

/**
 * Tools are sent to the model in two layers: the always-present ones (the core's general tools, capabilities that are not collapsed), and several groups by capability (when collapsed only the entry tool is given, with a short description;
 * on first use it is expanded to the whole group, switching back to full text, and stays for the rest of the task). The general tools offered only when groups with a screen are expanded (takeover, report an obstacle, look back at a screen, multi-step)
 * count as one group, [SCREENS], expanded whenever any screen is expanded.
 *
 * The order is fixed: always-present -> [SCREENS] -> each capability's group (in registration order). Expanding a group changes only the part from that group on,
 * the bytes before it do not change; the request prefix is invalidated at most once by expansion.
 */
internal object ToolGroups {
    /** The group shared by the groups that have a screen. */
    const val SCREENS = "screens"

    /** One frozen tool: full-text definition, the entry definition used while collapsed (null if it is not an entry), and the group it belongs to (null for always-present). */
    class Slot(val full: ToolSpec, val entry: ToolSpec?, val group: String?)

    /**
     * The tools sent to the model now: [expanded] are the groups already expanded (including [SCREENS]); [extra] are definitions the loop gives itself and that belong to a group
     * (multi-step belongs to [SCREENS]), placed at the end of that group and given only when that group is expanded.
     */
    fun layout(slots: List<Slot>, expanded: Set<String>, extra: Map<String, List<ToolSpec>> = emptyMap()): List<ToolSpec> =
        order(slots).flatMap { g ->
            val members = slots.filter { it.group == g }
            if (g == null || g in expanded) members.map { it.full } + extra[g].orEmpty()
            else members.mapNotNull { it.entry }
        }

    /** The order of groups: always-present, [SCREENS], then by the order in which each capability first appears. */
    fun order(slots: List<Slot>): List<String?> = listOf(null, SCREENS) + slots.mapNotNull { it.group }.filter { it != SCREENS }.distinct()
}

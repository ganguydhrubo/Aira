package com.ganguydhrubo.aira.core.screen.map

/**
 * Render the screen graph into compact map text for the model (design D8). Screens have no semantic names (D3), so the name is self-described by the skeleton anchors;
 * an over-long graph truncates only the screen list and does not crowd out the element list.
 */
object ScreenMapRender {
    /** Which screen you are on now; an empty string if it cannot be recognised. */
    fun renderPosition(graph: ScreenGraph, currentId: String?): String {
        val node = currentId?.let { graph.nodes[it] } ?: return ""
        return "You are now on the '${label(node)}' screen"
    }

    /**
     * The screen graph given to the model when entering an app: given only if there is a graph, and not given when the screen cannot be read ([skeletonTexts] is null);
     * if the current screen is recognised it carries "where you are + how to go from here", if not it gives only the screen list.
     */
    fun renderMapFor(graph: ScreenGraph?, skeletonTexts: Set<String>?): String? {
        if (graph == null || graph.nodes.isEmpty()) return null
        if (skeletonTexts == null) return null
        val currentId = ScreenRecognizer.identify(skeletonTexts, graph.nodes())?.id
        return renderMap(graph, currentId)
    }

    /**
     * Screen list + routes from the current screen. Over [maxScreens] truncates the screen list, over [maxChars] truncates the whole section.
     * Returns an empty string if the graph is empty.
     */
    fun renderMap(graph: ScreenGraph, currentId: String?, maxScreens: Int = 12, maxChars: Int = 1200): String {
        if (graph.nodes.isEmpty()) return ""
        val lines = mutableListOf<String>()
        val all = graph.nodes.values.sortedBy { label(it) }
        lines.add("Screens (${all.size}): " + all.take(maxScreens).joinToString(" / ") { label(it) })
        val cur = currentId?.let { graph.nodes[it] }
        if (cur != null) {
            lines.add("Now on the '${label(cur)}' screen")
            val outs = cur.transitions.values.filter { it.to != null && it.to != currentId }
            if (outs.isNotEmpty()) {
                lines.add("From this screen you can go:")
                outs.forEach { t ->
                    val toLabel = t.to?.let { graph.nodes[it]?.let(::label) } ?: t.to.orEmpty()
                    val what = t.target ?: t.action
                    lines.add("  tap '$what' -> $toLabel")
                }
            }
        }
        val out = lines.joinToString("\n")
        return if (out.length <= maxChars) out else out.take(maxChars)
    }

    private fun label(node: ScreenNode): String =
        node.anchors.keys.sorted().joinToString(", ").ifEmpty { node.id.take(8) }
}

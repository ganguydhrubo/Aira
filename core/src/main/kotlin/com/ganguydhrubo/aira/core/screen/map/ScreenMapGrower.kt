package com.ganguydhrubo.aira.core.screen.map

/**
 * Wrap-up that grows the graph: merge the screen/edge fragments grown in this run (the product of [ScreenMapBuilder.apply]) into the stored graph by screen id.
 * For each app read the old graph -> merge with [ScreenGraph.mergedWith] -> write back; read/write failures are thrown upward and guarded by the caller (design D4: failure does not affect the task).
 */
object ScreenMapGrower {
    fun grow(store: ScreenMapStore, fragments: Map<String, ScreenGraph>) {
        for ((app, fragment) in fragments) {
            if (fragment.nodes.isEmpty()) continue
            val existing = store.load(app) ?: ScreenGraph(app, emptyMap())
            store.save(app, existing.mergedWith(fragment))
        }
    }
}

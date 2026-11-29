package com.ganguydhrubo.aira.core.screen.map

/** Storage port of the screen graph. A failed read/write equals "no graph"; the caller only counts it and the task is not affected (design D8). */
interface ScreenMapStore {
    fun load(app: String): ScreenGraph?
    fun save(app: String, graph: ScreenGraph)
    fun apps(): List<String>
}

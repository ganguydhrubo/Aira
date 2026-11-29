package com.ganguydhrubo.aira.core.learn.memory

/** Retrieval of cross-session task summaries: filtered by keyword, app package name and time range, returning the few most relevant (newest first). */
class TaskMemoryIndex(private val items: List<TaskMemory>) {

    /** One entry in the first-layer index: title, time, apps/sites used, one-sentence conclusion and step count, without the raw step text. */
    data class Hit(
        val id: String,
        val goal: String,
        val conclusion: String,
        val apps: List<String>,
        val sites: List<String>,
        val createdAt: Long,
        val steps: Int,
    )

    /** [query] is searched in goal, conclusion and step labels (empty = no filter); [app] filters by package name; [since] keeps only entries from then on (inclusive). */
    fun search(query: String, app: String?, since: Long?, limit: Int): List<TaskMemory> {
        val q = query.trim()
        val appKey = app?.trim()?.takeIf { it.isNotEmpty() }
        return items.asSequence()
            .filter { since == null || it.createdAt >= since }
            .filter { appKey == null || it.apps.contains(appKey) }
            .filter {
                q.isEmpty() || it.goal.contains(q, ignoreCase = true) ||
                    it.conclusion.contains(q, ignoreCase = true) ||
                    it.steps.any { s -> s.label.contains(q, ignoreCase = true) }
            }
            .sortedByDescending { it.createdAt }
            .take(limit)
            .toList()
    }

    companion object {
        fun hit(m: TaskMemory): Hit =
            Hit(m.id, m.goal, m.conclusion, m.apps, m.sites, m.createdAt, m.steps.size)
    }
}

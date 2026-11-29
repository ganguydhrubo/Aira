package com.ganguydhrubo.aira.core.learn.memory

import kotlinx.serialization.Serializable

/** One step on a task timeline: when, what was done (one human-readable sentence), and the raw text read in that step (fetched separately on demand). */
@Serializable
data class TaskMemoryStep(
    val atMs: Long,
    val label: String,
    val detail: String,
)

/**
 * A cross-session summary of one task: goal, one-sentence conclusion, apps touched (package names) and sites (domains), and the steps on the timeline.
 * Written automatically when the task ends and stored encrypted; retrieval gives three layers: first the index (compact entries of goal / conclusion / apps / sites),
 * then the timeline (the labels of steps), and finally the raw text of one step (detail). Apps are stored by package name so they can be filtered and traced reliably.
 */
@Serializable
data class TaskMemory(
    val id: String,
    val goal: String,
    val conclusion: String,
    val apps: List<String>,
    val sites: List<String>,
    val createdAt: Long,
    val steps: List<TaskMemoryStep>,
)

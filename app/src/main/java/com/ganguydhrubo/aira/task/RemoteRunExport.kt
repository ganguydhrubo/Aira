package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.remote.RunExportLookup
import com.ganguydhrubo.aira.core.remote.RunExportRecord
import com.ganguydhrubo.aira.core.remote.RunExportSource
import com.ganguydhrubo.aira.core.remote.RunRecordExport
import com.ganguydhrubo.aira.core.remote.RemoteTask
import com.ganguydhrubo.aira.record.RunStore

/** How a computer task ID matches its run record. Only recognises tasks registered in [RemoteTaskHub]. */
interface RemoteRunIndex {
    fun scopeIndex(owner: String): RemoteRunIndex = this
    fun task(id: String): RemoteTask?
    /** Run record ID; null if the record has not been started. A task in progress also takes it from the run that is still alive. */
    fun rememberedRunId(taskId: String): String?
    /** Which computer task this run record belongs to; null if the inbox has no match or the conversation was deleted. */
    fun taskForRun(runId: String): RemoteTask?
}

/**
 * Run record exporter for the task API: reads the run.json and events.jsonl already on disk in [RunStore] by task ID or run record ID.
 * Runs started on the phone are not exported. Screenshot files are not read.
 */
class RemoteRunExport(
    private val index: RemoteRunIndex,
    private val store: () -> RunStore,
) : RunExportSource {
    override fun scope(owner: String): RunExportSource = RemoteRunExport(index.scopeIndex(owner), store)

    override fun load(id: String): RunExportLookup {
        val clean = id.trim()
        if (clean.isEmpty()) return RunExportLookup.Missing
        index.task(clean)?.let { return forTask(it) }
        if (!RunRecordExport.RUN_ID.matches(clean)) return RunExportLookup.Missing
        val runs = store()
        val summary = runs.summary(clean) ?: return RunExportLookup.Missing
        val known = index.taskForRun(clean) ?: return RunExportLookup.Missing
        // origin is only run metadata and is never an ownership index; when the index is missing, nothing is ever exportable.
        return RunExportLookup.Found(RunExportRecord(known.id, known.conversation, clean, summary, runs.events(clean)))
    }

    private fun forTask(task: RemoteTask): RunExportLookup {
        val runId = index.rememberedRunId(task.id)
            ?: return RunExportLookup.Found(RunExportRecord(task.id, task.conversation, null, null, emptyList()))
        val runs = store()
        val summary = runs.summary(runId) ?: return RunExportLookup.Gone(task.id, runId)
        return RunExportLookup.Found(RunExportRecord(task.id, task.conversation, runId, summary, runs.events(runId)))
    }
}

package com.ganguydhrubo.aira.core.run.record

/**
 * Read saved run records (read only): summary (run.json) and events (events.jsonl). Records were redacted and shortened when saved, and are returned as they are.
 * Returns null / an empty list when the record was cleaned up, the id is unknown or it cannot be read; throws no exception. Implemented on the app side over the saved records.
 */
interface RunRecords {
    suspend fun summary(runId: String): RunSummary?
    suspend fun events(runId: String): List<RunEvent>
}

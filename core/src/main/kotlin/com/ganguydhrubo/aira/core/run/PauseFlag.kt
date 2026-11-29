package com.ganguydhrubo.aira.core.run

/**
 * Marker for the user manually pausing Aira. The persisted copy (App layer) is the only source of truth:
 * every entry point (schedules, channels, tasks from the computer, workflows, the built-in assistant's watchdog and auto-repair) only reads it and keeps no copy,
 * re-reading it each time new work starts and at every async handoff. Pausing blocks only new work and auto-resume; it does not unpair or delete existing data.
 */
fun interface PauseFlag {
    fun paused(): Boolean

    companion object {
        /** For places not wired to pause (tests, old callers): never paused. */
        val Never = PauseFlag { false }

        /** Machine code recorded for work blocked while paused: skip reason of a trigger window, failure reason of a workflow attempt, rejection reason of a computer task. */
        const val REASON = "aira_paused"
        /** Message the computer (MCP, CLI interface) gets when paused: nothing is started or queued; send it again after resume. */
        const val REMOTE_MESSAGE = "Aira is paused on the phone, so it did not start or queue this request. Resume Aira on the phone, then send it again."
    }
}

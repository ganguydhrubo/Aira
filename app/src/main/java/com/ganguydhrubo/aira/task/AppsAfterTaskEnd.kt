package com.ganguydhrubo.aira.task

import android.util.Log
import com.ganguydhrubo.aira.cap.phone.shell.AppsAfterTask
import com.ganguydhrubo.aira.core.screen.uistate.AfterTaskMarks
import com.ganguydhrubo.aira.shell.IAiraShell

/**
 * What to do with the apps on Aira's screen when a task ends: hand what the model marked to keep or close to the built-in helper ([IAiraShell.finishDisplay]),
 * which keeps or closes them by the rules ([AppsAfterTask]) and then releases the virtual screen. Call it before the mute is restored: anything making sound is closed first, and the ones kept do not suddenly sound when restored.
 * If the helper did not manage it (error, does not recognise the screen), the screen is released as before at the end and the apps on it are closed with it.
 */
internal object AppsAfterTaskEnd {
    private const val TAG = "AppsAfterTask"

    /** The result of the most recent task end in this process (one line for diagnostics, count only); null if there has been none. */
    @Volatile var lastLine: String? = null
        private set

    data class Outcome(val kept: List<String>, val closed: List<String>, val note: String?) {
        /** One sentence in the run record: the keys kept and closed, and the reason. */
        val detail: String
            get() = listOfNotNull(
                "kept ${kept.joinToString(",").ifEmpty { "-" }}",
                "closed ${closed.joinToString(",").ifEmpty { "-" }}",
                note,
            ).joinToString("; ")

        val diagnostics: String get() = AppsAfterTask.diagnosticsLine(kept.size, closed, note)
    }

    fun finish(shell: IAiraShell, displayId: Int, marks: AfterTaskMarks?): Outcome {
        val keep = marks?.keepKeys().orEmpty().toTypedArray()
        val close = marks?.closeKeys().orEmpty().toTypedArray()
        val result = try {
            shell.finishDisplay(displayId, keep, close)
        } catch (t: Throwable) {
            Log.w(TAG, "finishDisplay failed; apps close with the display", t)
            null
        }
        val outcome = if (result == null) Outcome(emptyList(), emptyList(), "closed with the display (helper did not sort them)")
        else Outcome(
            result.getStringArray(AppsAfterTask.KEY_KEPT)?.toList().orEmpty(),
            result.getStringArray(AppsAfterTask.KEY_CLOSED)?.toList().orEmpty(),
            result.getString(AppsAfterTask.KEY_NOTE),
        )
        lastLine = outcome.diagnostics
        return outcome
    }
}

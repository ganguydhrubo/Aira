package com.ganguydhrubo.aira.core.action

import com.ganguydhrubo.aira.core.safety.gate.ConfirmationRequest
import com.ganguydhrubo.aira.core.safety.guard.GuardVerdict
import com.ganguydhrubo.aira.core.tool.ToolExecution
import kotlinx.serialization.json.JsonObject

/** A few hooks the caller inserts in the execution entry (used only by single model steps): the outcome of waiting for the user, and the last processing before handing to the model. */
interface FollowUp {
    /** After execution and before the guard check: replace an outcome that needs waiting for the user (confirm, follow-up, takeover) with the final result; returning null means the task is cancelled here. */
    suspend fun resolve(exec: ToolExecution): ToolExecution? = exec

    /** After the guard check and before recording: return the final result and the content handed to the model (also recorded in the run record). */
    suspend fun present(exec: ToolExecution, verdicts: List<GuardVerdict>): Presented = Presented(exec, exec.content)

    /** Blocked by the confirmation gate: after the explanation is handed to the model and before it is recorded in the run record. */
    fun refused(content: JsonObject) {}

    /**
     * A step that is not on the screen and that the tool declares must be asked ([request] is the declaration shown to the user): ask the user on the spot and return the user's decision (ok is true on consent,
     * the consent is already recorded in the confirmation gate); null if nobody can be asked (this step is then not done).
     */
    suspend fun approve(request: ConfirmationRequest): ToolExecution? = null

    companion object {
        val NONE = object : FollowUp {}
    }
}

data class Presented(val exec: ToolExecution, val content: JsonObject)

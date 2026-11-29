package com.ganguydhrubo.aira.core.action

import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.safety.guard.GuardVerdict
import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import com.ganguydhrubo.aira.core.safety.gate.Irreversible
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.tool.ToolExecution
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The outcome of one action going through the execution entry. */
sealed interface ActionOutcome {
    /** The guard verdict before execution. */
    val before: List<GuardVerdict>

    /**
     * Not executed. [code]: guard_stopped / guard_warning / confirmation_required / confirmation_mismatch / confirmation_declined /
     * approval_unavailable / target_unresolved / own_app.
     * [content] is the result handed to this caller (script sub-steps and single model steps reply with it; batches and replay explain it themselves by [code]).
     */
    data class Refused(
        val code: String, val content: JsonObject, override val before: List<GuardVerdict>, val hit: Irreversible? = null,
    ) : ActionOutcome

    /**
     * Executed. [exec] is the final result (a single model step may already have been replaced by the result after waiting for the user, or a check return); [after] is the guard verdict after execution
     * (page-script sub-step verdicts come first); [content] is what is handed to the model and also recorded in the run record.
     * [shotId], [picture]: the picture left for the caller to store when [Frames.Caller]; [seen] is the screen read after the action when recording route anchors (null if not read).
     */
    data class Ran(
        val exec: ToolExecution, override val before: List<GuardVerdict>, val after: List<GuardVerdict>, val content: JsonObject,
        val durationMs: Long, val shotId: Int? = null, val picture: ByteArray? = null, val seen: ScreenSnapshot? = null,
    ) : ActionOutcome {
        val verdicts: List<GuardVerdict> get() = before + after
    }

    /** The task was cancelled while waiting for the user. */
    data class Cancelled(override val before: List<GuardVerdict>) : ActionOutcome
}

/** The result of this call to the caller: if executed, the execution result; if not, the refusal explanation. */
fun ActionOutcome.execution(): ToolExecution = when (this) {
    is ActionOutcome.Ran -> exec
    is ActionOutcome.Refused -> ToolExecution(content)
    is ActionOutcome.Cancelled -> ToolExecution(buildJsonObject { put("ok", false); put("error", "cancelled"); put("executed", false) })
}

/** The explanation handed to the caller when blocked, written in the origin's own manner. */
internal object Refusals {
    const val SINGLE_USE = "One approval lets through only the next matching action, and that action uses it up whether it succeeds or not."
    const val OWN_APP = "own_app"
    const val PAYMENT_TAKEOVER = "The user completes payment with their own hands; do not use request_confirmation: after opening the payment page, call hand_to_user(reason=payment), " +
        "with item as the product (variant, quantity), amount as the amount due shown on screen, and address as the delivery address."

    fun content(code: String, style: RefusalStyle, before: List<GuardVerdict>, hit: Irreversible?, reason: String?): JsonObject = when (style) {
        // When a single model step is stopped by the guard the task ends there, so no explanation is needed
        RefusalStyle.Model -> if (code == "approval_unavailable") notRun(code,
            "This step spends money, but this run cannot collect the user's approval. The action was not run. " +
                "Do not retry this action in this run; explain the limitation to the user.") {
            hit?.let { put("action", it.action.name); put("matched", it.matched) }
            put("counts_as_failure", false)
        } else if (hit == null) notRun(code, if (code == OWN_APP) Feedback["own_app"] else code) else {
            val blocked = if (reason != null) mismatch(hit, reason) else required(hit)
            if (before.isEmpty()) blocked else JsonObject(blocked + ("guard" to JsonArray(before.map { it.toJson() })))
        }
        RefusalStyle.Script -> {
            val message = when (code) {
                "guard_stopped" -> "Aira's operation guard stopped the task."
                "guard_warning" -> "Aira's operation guard flagged this action; it was not run."
                "confirmation_required" -> "this step spends money (${hit?.matched})"
                "confirmation_mismatch" -> "this payment step (${hit?.matched}) does not match what the user approved ($reason)"
                "approval_unavailable" -> "this step spends money and this run cannot get the user's approval; the action was not run"
                "target_unresolved" -> "that ref is not on the latest snapshot; call aira.snapshot() again"
                OWN_APP -> Feedback["own_app"]
                else -> error("unknown refusal $code")
            }
            notRun(code, message) { hit?.let { put("action", it.action.name); put("matched", it.matched) } }
        }
        RefusalStyle.Code -> notRun(code, code)
    }

    /** A step that needs the user's consent (not on the screen, declared by the tool as needing a question), but this run cannot ask anyone. */
    fun unavailable(): JsonObject = buildJsonObject {
        put("ok", false); put("error", "approval_unavailable"); put("message", Feedback["approval.unavailable"])
        put("executed", false); put("recoverable", false); put("counts_as_failure", false)
    }

    private fun required(hit: Irreversible) = buildJsonObject {
        put("ok", false); put("error", "confirmation_required")
        put("action", hit.action.name); put("matched", hit.matched)
        put("message", if (hit.action == IrrevAction.pay) "This step is a payment, so it was not run. $PAYMENT_TAKEOVER"
            else "This step spends money (${hit.action.name}), so it was not run. First call request_confirmation saying where, what is bought and how much it costs, and do it after the user approves. $SINGLE_USE")
        put("recoverable", true); put("counts_as_failure", false)
    }

    private fun mismatch(hit: Irreversible, reason: String) = buildJsonObject {
        put("ok", false); put("error", "confirmation_mismatch")
        put("action", hit.action.name); put("matched", hit.matched); put("reason", reason)
        put("message", "This step does not match the action the user approved ($reason). That approval is void, and this step was not run. " +
            "If it still needs doing, call request_confirmation again describing this step truthfully, and do it right after the user approves.")
        put("recoverable", true); put("counts_as_failure", false)
    }

    private fun notRun(error: String, message: String, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("ok", false); put("error", error); put("message", message); put("executed", false)
        extra()
    }
}

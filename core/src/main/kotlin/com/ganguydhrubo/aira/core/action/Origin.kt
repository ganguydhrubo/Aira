package com.ganguydhrubo.aira.core.action

/** How sub-step screens are stored: handed to the caller (a single model step stores in its own order), stored on the spot only when the screen changed, or not stored. */
enum class Frames { Caller, WhenChanged, None }

/** Who the explanation for a blocked call is written for: the model (explanation and confirmation flow), the page script (the error the script receives), or the caller itself explains by code. */
enum class RefusalStyle { Model, Script, Code }

/**
 * Where one origin deliberately differs from the others is written only here; the execution order itself is the same for every origin.
 * [source] is the source in the run record.
 */
data class OriginPolicy(
    val source: String,
    /** Can let payments through with the user's consent; any other origin stops at a payment and hands back to the model, never assuming the user consented. */
    val usesGrant: Boolean,
    /** Also judges irreversibility when no confirmation gate is configured: a sub-step that hits stops, without relying on the gate. */
    val judgeWithoutGate: Boolean,
    /** The element tapped cannot be found: true means do not execute; false means let through but leave a trace. */
    val refuseUnresolved: Boolean,
    /** Do not execute as soon as the guard gives a hint (replay follows the route, and any oddity is handed back to the model). */
    val stopOnGuardWarning: Boolean,
    /** The caller just waited at the lock-screen gate before reading the screen (replay must check against the screen after the wait), so do not wait again before execution. */
    val gatedByCaller: Boolean,
    /** Reads are counted only within the call they belong to; at most a reminder, never stopping the task (polling reads in a page script). */
    val isolatedReads: Boolean,
    /** When not null: once the action starts it is finished and recorded (not cancellable), waiting at most this long. */
    val actionCapMs: Long?,
    val frames: Frames,
    /** Records the target element and before/after anchors the route needs (when replay is on). */
    val routeTargets: Boolean,
    /** The call blocked by the confirmation gate is itself the result handed to the model, and is recorded in the run record as usual. */
    val recordsRefusal: Boolean,
    val refusals: RefusalStyle,
)

/** Where an action comes from; [step] is the loop round it is in. */
sealed interface Origin {
    val step: Int
    val policy: OriginPolicy

    /** One tool call of the model. */
    data class Model(override val step: Int) : Origin {
        override val policy get() = MODEL
    }

    /** One step in do_steps. */
    data class Batch(override val step: Int) : Origin {
        override val policy get() = BATCH
    }

    /** One `aira.*` action in web_script. */
    data class Script(override val step: Int) : Origin {
        override val policy get() = SCRIPT
    }

    /** One step of experience replay (no model call). */
    data object Replay : Origin {
        override val step = 0
        override val policy get() = REPLAY
    }

    /** A low-level tool call from the MCP server; there is no model, but it must still go through the same execution entry. */
    data class McpTool(override val step: Int) : Origin {
        override val policy get() = MCP_TOOL
    }

    companion object {
        /** Cap for one page-script action: opening a URL waits at most 20 seconds to load, with some margin for the page to go quiet. */
        const val SCRIPT_ACTION_CAP_MS = 40_000L

        // Only a single model step can let a payment through with the user's consent; any other origin stops at a payment and hands back
        private val MODEL = OriginPolicy(
            "model", usesGrant = true, judgeWithoutGate = false, refuseUnresolved = false, stopOnGuardWarning = false,
            gatedByCaller = false, isolatedReads = false, actionCapMs = null, frames = Frames.Caller, routeTargets = true,
            recordsRefusal = true, refusals = RefusalStyle.Model,
        )
        private val BATCH = OriginPolicy(
            "batch", usesGrant = false, judgeWithoutGate = true, refuseUnresolved = true, stopOnGuardWarning = false,
            gatedByCaller = false, isolatedReads = false, actionCapMs = null, frames = Frames.WhenChanged, routeTargets = true,
            recordsRefusal = false, refusals = RefusalStyle.Code,
        )
        // A script is a program on a web page and cannot be replayed as a step of a route
        private val SCRIPT = OriginPolicy(
            "script", usesGrant = false, judgeWithoutGate = true, refuseUnresolved = true, stopOnGuardWarning = false,
            gatedByCaller = false, isolatedReads = true, actionCapMs = SCRIPT_ACTION_CAP_MS, frames = Frames.WhenChanged, routeTargets = false,
            recordsRefusal = false, refusals = RefusalStyle.Script,
        )
        // Replay is consistent with a single model step: without a confirmation gate nothing is judged
        private val REPLAY = OriginPolicy(
            "replay", usesGrant = false, judgeWithoutGate = false, refuseUnresolved = true, stopOnGuardWarning = true,
            gatedByCaller = true, isolatedReads = false, actionCapMs = null, frames = Frames.None, routeTargets = true,
            recordsRefusal = false, refusals = RefusalStyle.Code,
        )
        private val MCP_TOOL = OriginPolicy(
            "mcp_tool", usesGrant = false, judgeWithoutGate = true, refuseUnresolved = true, stopOnGuardWarning = true,
            gatedByCaller = false, isolatedReads = false, actionCapMs = null, frames = Frames.None, routeTargets = false,
            recordsRefusal = true, refusals = RefusalStyle.Code,
        )
    }
}

/** The initiator of an action. Origin is kept as the name for old callers; RunOrigin only says where this run came from. */
typealias Invoker = Origin

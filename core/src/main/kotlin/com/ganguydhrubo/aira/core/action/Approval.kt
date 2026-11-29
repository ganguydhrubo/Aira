package com.ganguydhrubo.aira.core.action

import com.ganguydhrubo.aira.core.safety.gate.ConfirmationRequest
import com.ganguydhrubo.aira.core.run.Attendance
import com.ganguydhrubo.aira.core.run.RunOrigin
import com.ganguydhrubo.aira.core.run.RunProvenance

/**
 * Risk level of an action (recorded in the approval record; the check uses it to know the task did something outward). [Read] only looks or only moves between screens; [Change] changes things on the screen (tap, type);
 * [External] hands something to someone else (send, submit); [Irreversible] does something that cannot be taken back (pay, order, delete); [Unknown] it is unclear what is being tapped.
 */
enum class ActionRisk { Read, Change, External, Irreversible, Unknown;

    /** Affects the world outside the screen (or it is uncertain whether it does). */
    val outward: Boolean get() = this == External || this == Irreversible || this == Unknown
}

/**
 * When [payment] is true this step costs money (pay, order, or an outward action while an amount due is on screen): ask the user first when asking.
 * When [ask] is not empty it is a step that is not on the screen and cannot be taken back (declared by the tool for these arguments, e.g. a root command that changes things); it is also asked of the user first when asking,
 * and what the user sees is this text; consent lets through only this exact step.
 */
data class Risk(val level: ActionRisk, val payment: Boolean = false, val ask: ConfirmationRequest? = null)

/** The user's choice on the confirmation card: consent this once, or decline. */
enum class ConfirmChoice { Once, Deny;

    val approved: Boolean get() = this != Deny
}

/** Ask / Autonomous: whether we are in autonomous mode right now (when switched to autonomous midway, a running task follows it from the next step). Supplied by settings; replaced by a fixed value in tests. */
fun interface ApprovalSettings {
    /** Autonomous mode: even payments are not asked first. */
    fun autonomous(): Boolean

    companion object {
        /** Ask (default): payments and the steps the tool declares as needing a question (see [Risk.ask]) are asked first. */
        val ASK = ApprovalSettings { false }
    }
}

sealed interface Approval {
    /** No need to ask. */
    data object Allow : Approval
    /** Needs the user's consent this once (if there is a one-time consent, check it and use it up). */
    data object Ask : Approval
    /** This run cannot ask the user for consent; the action must stop. */
    data object Deny : Approval
}

/**
 * Approval decision: a pure function. Payments and steps the tool declares as needing a question (see [Risk.ask]) are asked;
 * when nobody can be asked (unattended, child task) or it is not on the phone (started from a channel, schedule or MCP), none of these are done.
 */
object ApprovalPolicy {
    fun decide(risk: Risk, run: RunProvenance = RunProvenance()): Approval = when {
        // Unattended / not on the phone: payments, steps the tool declares as needing a question, and irreversible ones are not done; read-only, screen changes, and outward but undoable ones go ahead
        (run.attendance == Attendance.Unattended || run.origin != RunOrigin.Ui) &&
            (risk.payment || risk.ask != null || risk.level == ActionRisk.Irreversible) -> Approval.Deny
        !risk.payment && risk.ask == null -> Approval.Allow
        else -> Approval.Ask
    }
}

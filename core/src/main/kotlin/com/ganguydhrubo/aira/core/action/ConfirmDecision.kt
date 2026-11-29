package com.ganguydhrubo.aira.core.action

import com.ganguydhrubo.aira.core.safety.gate.ConfirmationGate
import com.ganguydhrubo.aira.core.safety.gate.ConfirmationRequest
import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import com.ganguydhrubo.aira.core.safety.gate.Irreversible
import com.ganguydhrubo.aira.core.safety.gate.IrreversibleDetector
import com.ganguydhrubo.aira.core.safety.gate.Permit
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.interfaces
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import com.ganguydhrubo.aira.core.tool.Verb
import com.ganguydhrubo.aira.core.run.RunProvenance

/** The approval verdict before one action is executed. */
sealed interface Decision {
    /** No judgement needed, or judged and let through (including when the user's consent for a payment matched). */
    data object Clear : Decision
    /** Let through, but the element tapped could not be found: leave a trace in the run record. */
    data class Traced(val detail: String) : Decision
    /** The element tapped could not be found, and this origin does not tap blindly. */
    data object Unresolved : Decision
    /**
     * This step needs the user's consent this once (it costs money, or when [ask] is not empty the tool declares it needs asking and it is not on the screen), and none is available.
     * When there is [ask], a caller that can ask a person asks on the spot (see [FollowUp.approve]).
     */
    data class Required(val hit: Irreversible, val ask: ConfirmationRequest? = null) : Decision
    /** There is consent, but it does not match this step; that consent is voided. */
    data class Mismatch(val hit: Irreversible, val reason: String) : Decision
    /** It costs money, but this run cannot ask the user beside the phone, so it is refused outright. */
    data class Denied(val hit: Irreversible) : Decision
    /** Acts on Aira itself, not done. */
    data object OwnApp : Decision
}

/**
 * Irreversibility judgement, approval and consent check. In the whole codebase only this calls the [IrreversibleDetector] judgement and [ConfirmationGate.permits]
 * (guarded by a test); each origin only states where it differs in [OriginPolicy]; whether to ask is decided by [ApprovalPolicy.decide] (payments and steps the tool declares as needing a question are asked).
 */
class ConfirmDecision(
    private val tools: ToolDispatcher,
    private val confirmations: ConfirmationGate?,
    private val approvals: ApprovalSettings = ApprovalSettings.ASK,
    private val risks: RiskJudge = ClassifiedRisk,
    private val recorder: ActionRecorder? = null,
    private val provenance: RunProvenance = RunProvenance(),
    /** Starts as autonomous execution (no confirmation gate): even payments are not asked, and guessing the screen target does not block the action; for switching to autonomous midway see [ApprovalSettings.autonomous]. */
    private val autonomous: Boolean = false,
    /** Aira's own package name: write actions on it are never done (it must not click consent for itself or change settings). */
    private val selfPackage: String? = null,
) {
    /**
     * When the step just judged is an outward action (send, submit: the judgement hit and it is to be done after being let through), the site or App it is in (see [OutwardPacing.siteOf]),
     * from which the execution entry separates it from the last outward action; null if not. Also recognised in autonomous execution (judged by the screen the model holds, without reading the screen again), so pacing does not lapse.
     */
    var outwardSite: String? = null
        private set

    /** The judgement is placed after the lock-screen wait: judged on the screen freshly read at this moment. */
    suspend fun judge(tool: String, args: JsonObject, origin: Origin): Decision {
        outwardSite = null
        if (autonomous || approvals.autonomous()) {
            val target = tools.gateTarget(tool)
            if (IrreversibleDetector.needsCheck(target, args)) {
                val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
                outwardSite = outward(IrreversibleDetector.classify(target, aim.args, aim.aimed), aim.aimed)
            }
            return Decision.Clear
        }
        val policy = origin.policy
        val target = tools.gateTarget(tool)
        // Where this step lands is given by the UI side; for an @vN found by looking at an image, the arguments are already replaced with the coordinates and text it registered
        val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
        val checked = aim.args
        if (ownApp(tool, args, aim.aimed)) return Decision.OwnApp
        tools.approvalRisk(tool, checked)?.let { declared ->
            return approve(tool, checked, origin, null, declared, null, null, null) ?: Decision.Clear
        }
        if (confirmations == null && !policy.judgeWithoutGate) return Decision.Clear
        val verb = tools.verb(tool)
        val typing = if (verb == Verb.TypeText) (args["text"] as? JsonPrimitive)?.contentOrNull else null
        // An action with no irreversible wording to judge (ordinary changes, moves between screens) costs no money and need not be asked
        if (!IrreversibleDetector.needsCheck(target, args)) return Decision.Clear
        val snap = aim.aimed
        val fresh = aim.now()
        if (ownApp(tool, args, fresh)) return Decision.OwnApp
        // Re-view the confirmed seen text (only for @vN): when the screen read has no text (a self-drawn UI), the payment consent is checked against it
        val seen = aim.seen
        val hit = IrreversibleDetector.classify(target, checked, snap, fresh)
        val risk = risks.assess(verb, hit) { fresh ?: snap }
        outwardSite = outward(hit, fresh ?: snap)
        approve(tool, checked, origin, hit, risk, fresh ?: snap, typing, seen)?.let { return it }
        if (hit != null || !IrreversibleDetector.unresolved(target, checked, snap, fresh)) return Decision.Clear
        return if (policy.refuseUnresolved) Decision.Unresolved else Decision.Traced(unresolvedDetail(args, aim.readAgeMs, fresh != null))
    }

    /** The site or App of this screen when the hit is send or submit. */
    private fun outward(hit: Irreversible?, screen: ScreenSnapshot?): String? =
        if (hit?.action == IrrevAction.send || hit?.action == IrrevAction.submit) OutwardPacing.siteOf(screen?.packageName, screen?.web != null) else null

    /** A write action acts on Aira itself: Aira is on the screen, or it is about to open Aira (including its app-details page). */
    private fun ownApp(tool: String, args: JsonObject, screen: ScreenSnapshot?): Boolean {
        val self = selfPackage ?: return false
        if (!tools.writesScreen(tool)) return false
        if (screen?.packageName == self) return true
        return listOf("package", "uri").any { k -> (args[k] as? JsonPrimitive)?.contentOrNull?.let { self in it } == true }
    }

    /** Judged by origin; when it costs money, check the user's one-time consent. Null if let through. */
    private fun approve(
        tool: String, checked: JsonObject, origin: Origin, hit: Irreversible?, risk: Risk, screen: ScreenSnapshot?,
        typing: String?, seen: String?,
    ): Decision? {
        val policy = origin.policy
        // Not hitting the irreversibility judgement (risk the tool declared itself): if declared, record as declared, otherwise record as "other" by the element the action landed on
        val asked = hit ?: risk.ask?.let { Irreversible(it.action, it.content) } ?: Irreversible(IrrevAction.other,
            screen?.let { ClassifiedRisk.target(tools.verb(tool), checked, it) }?.name?.trim()?.takeIf { it.isNotEmpty() } ?: tool)
        // Outward, costing money and not let through are recorded; changes on the screen are not
        fun audit(decision: String) {
            if (decision != "allowed" || risk.level.outward || risk.payment) recorder?.approval(origin, tool, asked, risk, decision)
        }
        when (ApprovalPolicy.decide(risk, provenance)) {
            Approval.Allow -> return null.also { audit("allowed") }
            Approval.Deny -> return Decision.Denied(asked).also { audit("denied") }
            Approval.Ask -> Unit
        }
        val required = Decision.Required(asked, risk.ask)
        val gate = confirmations?.takeIf { policy.usesGrant } ?: return required.also { audit("required") }
        val permit = risk.ask?.let { gate.permitsExactly(it, origin.step) } ?: gate.permits(asked, screen, origin.step, typing, listOfNotNull(seen))
        return when (val p = permit) {
            Permit.Allowed -> null.also { audit("allowed") }
            Permit.NoGrant -> required.also { audit("required") }
            is Permit.Mismatch -> Decision.Mismatch(asked, p.reason).also { audit("mismatch") }
        }
    }

    /** A write action was executed: consent is voided or kept by its rules. */
    fun noteWrite(tool: String) {
        confirmations?.noteWrite(tools.verb(tool))
    }

    /** Leave a trace: which reference was tapped, how long ago that screen read was, or the coordinates tapped. */
    private fun unresolvedDetail(args: JsonObject, readAgeMs: Long?, freshRead: Boolean): String {
        fun arg(k: String) = args[k]?.let { (it as? JsonPrimitive)?.contentOrNull ?: it.toString() }
        val ref = arg("ref")
        return if (ref != null) {
            val sid = arg("snapshotId")
            "ref=$ref snapshotId=$sid age=${readAgeMs?.let { "${it}ms" } ?: "unknown"}"
        } else "x=${arg("x")},y=${arg("y")} freshRead=$freshRead"
    }

    companion object {
        /**
         * A pre-judgement that does not read the screen (for the big/small model split): going by the last screen read, this step may be irreversible, or it is unknown what is being tapped (obtained by viewing an image, element not found);
         * such a step goes to the main model.
         */
        fun mayBeIrreversible(tools: ToolDispatcher, tool: String, args: JsonObject): Boolean {
            val target = tools.gateTarget(tool)
            if (!IrreversibleDetector.needsCheck(target, args)) return false
            val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
            val checked = aim.args
            val snap = aim.aimed
            return aim.bySight || IrreversibleDetector.classify(target, checked, snap) != null ||
                IrreversibleDetector.unresolved(target, checked, snap)
        }
    }
}

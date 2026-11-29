package com.ganguydhrubo.aira.core.action

import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import com.ganguydhrubo.aira.core.safety.gate.Irreversible
import com.ganguydhrubo.aira.core.safety.gate.IrreversibleDetector
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.UiElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import com.ganguydhrubo.aira.core.tool.Verb

/**
 * The risk of one action. [hit] is the result of the irreversibility judgement (null when no judgement is needed or nothing matched); [screen] is the screen the judgement is based on, read only when used.
 * Once tools declare their own risk, only this implementation needs replacing; judgement and approval need no change.
 */
fun interface RiskJudge {
    fun assess(verb: Verb?, hit: Irreversible?, screen: () -> ScreenSnapshot?): Risk
}

/** Graded by the existing irreversibility judgement and screen-read signals; whether money is spent is decided by action category and the amount on screen, not by App. */
object ClassifiedRisk : RiskJudge {
    /** Actions that change things on the screen; the other write actions (back, swipe, open App, open URL) only move between screens. */
    private val CHANGE_VERBS = setOf(Verb.Tap, Verb.TypeText, Verb.ClearText, Verb.PressKey, Verb.Upload, Verb.Interact)

    /** This action changes things on the screen (not only moving between screens); irreversible and outward actions are also done through these kinds of action. */
    fun changesState(verb: Verb?): Boolean = verb in CHANGE_VERBS

    override fun assess(verb: Verb?, hit: Irreversible?, screen: () -> ScreenSnapshot?): Risk {
        val level = when (hit?.action) {
            null -> if (verb in CHANGE_VERBS) ActionRisk.Change else ActionRisk.Read
            IrrevAction.send, IrrevAction.submit -> ActionRisk.External
            IrrevAction.pay, IrrevAction.order, IrrevAction.delete -> ActionRisk.Irreversible
            IrrevAction.other -> ActionRisk.Unknown
        }
        if (hit == null) return Risk(level)
        // An amount is page content and does not mean this step spends money. Explicit pay/order is always blocked; other actions need payable context such as a total or a payment panel.
        val payment = when (hit.action) {
            IrrevAction.pay, IrrevAction.order -> true
            IrrevAction.send, IrrevAction.submit -> false
            else -> screen()?.let(IrreversibleDetector::hasPayableAmount) == true
        }
        return Risk(level, payment)
    }

    /** Which element the action lands on: ones with a reference by reference, typing lands in the focused input, a coordinate tap takes the smallest element containing the point. */
    fun target(verb: Verb?, args: JsonObject, s: ScreenSnapshot): UiElement? {
        fun str(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull
        str("ref")?.let { ref -> return s.elements.firstOrNull { it.ref == ref } }
        if (verb == Verb.TypeText || verb == Verb.ClearText) return s.elements.firstOrNull { it.focused && it.editable }
        val x = str("x")?.toDoubleOrNull() ?: return null
        val y = str("y")?.toDoubleOrNull() ?: return null
        return s.elements.filter { e -> e.bounds.size == 4 && x >= e.bounds[0] && x <= e.bounds[2] && y >= e.bounds[1] && y <= e.bounds[3] }
            .minByOrNull { (it.bounds[2] - it.bounds[0]).toLong() * (it.bounds[3] - it.bounds[1]) }
    }
}

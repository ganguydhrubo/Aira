package com.ganguydhrubo.aira.core.safety.gate

import com.ganguydhrubo.aira.core.action.ConfirmChoice
import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.UiElement
import java.math.BigDecimal
import kotlin.math.abs
import com.ganguydhrubo.aira.core.tool.Verb

/** A money-spending action declared by the model; fields are trimmed and shortened, and the UI shows them as they are. [app] is the package name. */
data class ConfirmationRequest(val action: IrrevAction, val target: String, val content: String, val amount: String?, val app: String)

sealed interface DeclareResult {
    /** The declared app does not match the foreground app (or the foreground cannot be read); it is not passed to the user. */
    data object Mismatch : DeclareResult
    /** In this task the user already declined the same kind of action in the same app; it is not asked again. */
    data object Declined : DeclareResult
    /** Payment does not go through here; it goes through takeover. */
    data object Unsupported : DeclareResult
    data object Pending : DeclareResult
}

sealed interface Permit {
    data object Allowed : Permit
    /** No approval. */
    data object NoGrant : Permit
    /** There is an approval, but it does not match this step (or it has expired); this approval is now void. */
    data class Mismatch(val reason: String) : Permit
}

/**
 * The user's approval of one money-spending action (when asking, only payment needs asking): it lets through only the next matching action.
 * The approval is bound to the declared content: the same foreground app, the same kind of action, the target shown on the screen (in the title bar for a send),
 * the text to send equal to the declared one, and the declared amount on the screen in a payable context; prices, pay ranges and ranges on ordinary pages are not payable amounts and are not checked.
 * The next irreversible action that is hit uses it up whether or not it matches. A write action other than typing in between (including back and opening an app),
 * or more than [MAX_STEPS] steps, voids the approval. It approves this one time only, is valid within one task only, and is [reset] when a task starts and ends.
 * The task loop and the UI answer may be on different threads, so reads and writes are locked.
 */
class ConfirmationGate {
    private class Grant(val request: ConfirmationRequest, val step: Int)

    private var pending: ConfirmationRequest? = null
    private var grant: Grant? = null
    private val declined = mutableSetOf<Pair<IrrevAction, String>>()

    @Synchronized fun declare(req: ConfirmationRequest, foregroundApp: String?): DeclareResult {
        if (req.action == IrrevAction.pay) return DeclareResult.Unsupported
        if (req.action to req.app in declined) return DeclareResult.Declined
        if (foregroundApp == null || foregroundApp != req.app) return DeclareResult.Mismatch
        pending = req
        return DeclareResult.Pending
    }

    /** [step] is the step the answer was given at; expiry is counted from it. */
    fun decide(approved: Boolean, step: Int = 0) {
        decide(if (approved) ConfirmChoice.Once else ConfirmChoice.Deny, step)
    }

    /** Records a one-time approval according to the user's choice. */
    @Synchronized fun decide(choice: ConfirmChoice, step: Int) {
        val req = pending ?: return
        pending = null
        if (!choice.approved) {
            declined += req.action to req.app
            return
        }
        grant = Grant(req, step)
    }

    /**
     * [screen] is the screen now; [typing] is the text this step types and submits with Enter (for type_text).
     * [seen] is the text seen after re-checking a point found by looking at the image: when the screen read has no text (custom-drawn UI), the target can be checked against it,
     * and the text to send is not checked when it cannot be read (text in the picture cannot be checked). An approval is used up whatever the result. Payment is never let through.
     */
    @Synchronized fun permits(hit: Irreversible, screen: ScreenSnapshot?, step: Int, typing: String? = null, seen: List<String> = emptyList()): Permit {
        val g = grant ?: return Permit.NoGrant
        grant = null
        val r = g.request
        val reason = when {
            hit.action == IrrevAction.pay -> "payment is never approved here"
            step - g.step > MAX_STEPS -> "the approval expired ($MAX_STEPS steps)"
            hit.action != r.action -> "approved ${r.action.name} but this step is ${hit.action.name}"
            screen?.packageName == null || screen.packageName != r.app -> "approved in ${r.app} but the screen shows ${screen?.packageName ?: "unknown"}"
            !targetShown(r, screen) && !(textless(screen) && seenShows(r, seen)) -> "the target \"${r.target}\" is not shown " + (if (r.action == IrrevAction.send) "in the title area" else "on the screen")
            r.action == IrrevAction.send && !contentMatches(r.content, screen, typing) && !(textless(screen) && seenShows(r, seen)) -> "the text to send is not exactly what was approved"
            amountBinds(hit, screen) && !amountShown(r.amount, screen, hit.matched) -> "the approved amount ${r.amount ?: "(none)"} is not on the screen"
            else -> return Permit.Allowed
        }
        return Permit.Mismatch(reason)
    }

    /**
     * A step that is not on the screen (the tool declared it needs asking, such as a root command that changes things): the approval is for exactly this one, and it passes only when the declaration is identical.
     * An approval is used up whatever the result.
     */
    @Synchronized fun permitsExactly(ask: ConfirmationRequest, step: Int): Permit {
        val g = grant ?: return Permit.NoGrant
        grant = null
        return when {
            step - g.step > MAX_STEPS -> Permit.Mismatch("the approval expired ($MAX_STEPS steps)")
            g.request != ask -> Permit.Mismatch("approved a different action than this one")
            else -> Permit.Allowed
        }
    }

    /** The screen read has no element with text at all (custom-drawn UI, canvas). */
    private fun textless(s: ScreenSnapshot) = s.elements.none { it.name.isNotBlank() }

    /** The declared target appears in the re-checked seen text (at least two characters). */
    private fun seenShows(r: ConfirmationRequest, seen: List<String>): Boolean {
        val t = norm(r.target).take(MATCH_CHARS)
        return t.length >= 2 && seen.any { t in norm(it) }
    }

    /** A write action was run: typing and clearing an input field do not affect the approval, anything else (tapping elsewhere, swiping, back, opening an app) voids it. */
    /** There is an approved action that has not been used yet. */
    val hasGrant: Boolean @Synchronized get() = grant != null

    /** The action the user approved and that has not been used up; null when there is none. */
    val granted: ConfirmationRequest? @Synchronized get() = grant?.request

    /** [verb]: the action of the write that was just run; typing and clearing do not void the approval (the approval is for the step that types). */
    @Synchronized fun noteWrite(verb: Verb?) {
        if (verb !in KEEPS_GRANT) grant = null
    }

    @Synchronized fun reset() {
        pending = null
        grant = null
        declined.clear()
    }

    /**
     * The target must be in non-editable text on the screen (text typed in an input field does not count), at least two characters;
     * for a send only the title bar at the top of the screen counts (the chat partner's name is there), and for other actions anywhere on the screen is fine.
     */
    private fun targetShown(r: ConfirmationRequest, s: ScreenSnapshot): Boolean {
        val t = norm(r.target).take(MATCH_CHARS)
        if (t.length < 2) return false
        return s.elements.any { e ->
            !e.editable && t in norm(e.name) && (r.action != IrrevAction.send || (e.bounds.size == 4 && e.bounds[1] <= TITLE_BAND))
        }
    }

    /**
     * The text to send is the approved text: when tapping send, the text in some input field equals it; for type_text with Enter, the text to type equals it.
     * When the declaration was shortened (ends with ...), the prefix is compared.
     */
    private fun contentMatches(content: String, s: ScreenSnapshot, typing: String?): Boolean {
        val capped = content.endsWith("…")
        val c = norm(content.removeSuffix("…"))
        fun same(x: String) = norm(x).let { if (capped) it.startsWith(c) else it == c }
        if (typing != null) return same(typing)
        return s.elements.any { it.editable && !it.hint && same(it.name) }
    }

    /**
     * Whether the amount takes part in this check; it uses the same payable context as the risk classification. An explicit order, or an amount action declared by a tool, always needs an amount;
     * an ordinary submit or delete only needs it when the screen has a total or a payment sheet, so ranges or pay on the page are not taken as a payment and approval is not asked again and again.
     */
    private fun amountBinds(hit: Irreversible, s: ScreenSnapshot): Boolean = when (hit.action) {
        IrrevAction.order, IrrevAction.pay, IrrevAction.other -> true
        IrrevAction.send -> false
        IrrevAction.submit, IrrevAction.delete -> IrreversibleDetector.hasPayableAmount(s)
    }

    /**
     * The declared amount is only compared with numbers on the screen that carry a currency (symbol or code): "25 sold" and "spend 25 save 3" do not count; text in input fields and hints does not count;
     * an amount right next to discount, off, coupon, voucher, shipping, saved (or with a minus sign) does not count.
     * With a total/amount due/payable label: every total outside a scrollable area must equal the declared amount; when all are inside scrollable areas, the one closest to the button is used;
     * a total label with no readable amount (even after joining the following segments of the same row) is not let through.
     * With no total, it must equal the largest amount outside scrollable areas. A declaration with no number is not let through.
     */
    private fun amountShown(amount: String?, s: ScreenSnapshot, button: String): Boolean {
        val declared = amount?.let { currencyFree(it) }?.let { NUMBER.find(it)?.value }?.toBigDecimalOrNull() ?: return false
        fun same(x: BigDecimal) = x.compareTo(declared) == 0
        val shown = s.elements.filter { !it.editable && !it.hint }
        val scrollables = s.elements.filter { it.scrollable }
        fun outside(e: UiElement) = scrollables.none { inside(e, it) }
        val labels = shown.filter { e -> TOTAL_LABEL.containsMatchIn(e.name) }
        if (labels.isNotEmpty()) {
            val totals = labels.map { it to totalOf(it, shown) }
            if (totals.any { it.second == null }) return false
            val out = totals.filter { outside(it.first) }
            if (out.isNotEmpty()) return out.all { same(it.second!!) }
            val b = shown.firstOrNull { it.name.trim() == button }
            val near = totals.minByOrNull { (e, _) -> if (b == null) -top(e) else abs(centerY(e) - centerY(b)) }!!
            return same(near.second!!)
        }
        val largest = shown.filter(::outside).flatMap { amounts(it.name) }.maxOrNull() ?: return false
        return same(largest)
    }

    /** The amount after a total label: look at the element itself first, then join the segments to its right on the same row in horizontal order. */
    private fun totalOf(label: UiElement, shown: List<UiElement>): BigDecimal? {
        fun after(text: String) = TOTAL_LABEL.find(text)?.let { amounts(text.substring(it.range.last + 1)).firstOrNull() }
        return after(label.name) ?: after(IrreversibleDetector.rowText(label, shown))
    }

    private fun currencyFree(t: String) = t.replace(THOUSANDS, "")

    /** Amounts with a currency, leaving out those right next to discount-like words or with a minus sign. */
    private fun amounts(name: String): List<BigDecimal> {
        val t = currencyFree(name)
        return CURRENCY.findAll(t).filter { m ->
            val before = t.substring(maxOf(0, m.range.first - DISCOUNT_WINDOW), m.range.first)
            val after = t.substring(m.range.last + 1, minOf(t.length, m.range.last + 1 + DISCOUNT_AFTER_WINDOW))
            !DISCOUNTS.containsMatchIn(before) && !DISCOUNT_AFTER.containsMatchIn(after) && !before.trimEnd().endsWith("-")
        }.mapNotNull { m -> m.groupValues[1].ifEmpty { m.groupValues[2] }.toBigDecimalOrNull() }.toList()
    }

    private fun top(e: UiElement) = if (e.bounds.size == 4) e.bounds[1] else 0
    private fun centerY(e: UiElement) = if (e.bounds.size == 4) (e.bounds[1] + e.bounds[3]) / 2 else 0

    private fun inside(c: UiElement, p: UiElement): Boolean {
        val a = c.bounds; val b = p.bounds
        return a.size == 4 && b.size == 4 && a[0] >= b[0] && a[1] >= b[1] && a[2] <= b[2] && a[3] <= b[3]
    }


    private fun norm(s: String) = s.filterNot { it.isWhitespace() }.lowercase()

    companion object {
        /** An approval that is still unused after this many steps is void. */
        const val MAX_STEPS = 3
        const val MATCH_CHARS = 20
        /** The send target must be above this line (0-999): the title bar, about the top 15% of the screen. */
        const val TITLE_BAND = 150
        private val NUMBER = Regex("\\d+(\\.\\d+)?")
        private val CURRENCY = Regex("[¥￥$€£₹]\\s*(\\d+(?:\\.\\d+)?)|(\\d+(?:\\.\\d+)?)\\s*(?:USD|EUR|GBP|INR|CNY|dollars?|euros?|rupees?)\\b", RegexOption.IGNORE_CASE)
        private val THOUSANDS = Regex("(?<=\\d),(?=\\d{3}(?!\\d))")
        private val TOTAL_LABEL = IrreversibleDetector.TOTAL_LABEL
        private val DISCOUNTS = Regex(
            "(?<![a-z])(?:discounts?|off|coupons?|vouchers?|promo(?:tion)?s?|shipping|delivery|saved?|savings?|credits?|cashback|rebates?|deductions?|fees?)(?![a-z])",
            RegexOption.IGNORE_CASE,
        )
        private val DISCOUNT_AFTER = Regex("^\\s*(?:off|discount|saved|saving)(?![a-z])", RegexOption.IGNORE_CASE)
        private const val DISCOUNT_WINDOW = 16
        private const val DISCOUNT_AFTER_WINDOW = 12
        private val KEEPS_GRANT = setOf(Verb.TypeText, Verb.ClearText)
    }
}

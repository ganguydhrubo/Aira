package com.ganguydhrubo.aira.core.safety.gate

import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.ganguydhrubo.aira.core.testing.verb

/** When asking, only the step that spends money needs approval: every page below has a payable amount of ¥25, and the declarations carry it too. */
class ConfirmationGateTest {
    private fun req(action: IrrevAction, app: String, target: String = "Alex Morgan", content: String = "See you tomorrow") =
        ConfirmationRequest(action, target, content, "¥25", app)
    private fun hit(action: IrrevAction) = Irreversible(action, "x")
    private fun el(name: String, editable: Boolean = false, top: Int = 0) =
        UiElement("@e1", "v", name, 0, 0, listOf(0, top, 999, top + 60), null, true, editable, false)
    /** A chat page with [peer]: the title is at the top, and the input field holds [typed]. */
    private fun chat(app: String = "com.a", typed: String = "See you tomorrow", peer: String = "Alex Morgan", vararg more: UiElement) =
        ScreenSnapshot("s", app, listOf(el(peer, top = 30), el("¥25", top = 800), el(typed, editable = true, top = 900), el("Send", top = 900)) + more, 1080, 2400)

    private fun approved(r: ConfirmationRequest, step: Int = 1) = ConfirmationGate().apply {
        assertEquals(DeclareResult.Pending, declare(r, r.app)); decide(true, step)
    }

    @Test fun approvalIsSingleUseAndScoped() {
        val g = approved(req(IrrevAction.send, "com.a"))
        assertEquals(Permit.Allowed, g.permits(hit(IrrevAction.send), chat(), 2))
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 2))
        // Another action or another app: it does not match, and the approval is voided with it
        val kind = approved(req(IrrevAction.send, "com.a"))
        assertTrue(kind.permits(hit(IrrevAction.delete), chat(), 2) is Permit.Mismatch)
        assertEquals(Permit.NoGrant, kind.permits(hit(IrrevAction.send), chat(), 2))
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), chat(app = "com.b"), 2) is Permit.Mismatch)
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), null, 2) is Permit.Mismatch)
    }

    @Test fun nonPayableAmountsDoNotCauseApprovalMismatchLoops() {
        val page = ScreenSnapshot("s", "com.a", listOf(
            el("Sample Corp", top = 200), el("$150-200/day", top = 280), el("Submit", top = 900),
        ), 1080, 2400)
        fun request(amount: String?) = ConfirmationRequest(IrrevAction.submit, "Sample Corp", "Submit application", amount, "com.a")
        val hit = Irreversible(IrrevAction.submit, "Submit")
        // A range, a declaration with only one end, and no amount are not mismatches; the approval still lets through only once and leaves no grant behind to cause repeated checks
        for (amount in listOf("$150-200/day", "150", "$200", null)) {
            val gate = approved(request(amount))
            assertEquals(amount ?: "none", Permit.Allowed, gate.permits(hit, page, 2))
            assertEquals(amount ?: "none", Permit.NoGrant, gate.permits(hit, page, 2))
        }
        // A payable context does not skip the amount just because the action is called "Submit": no amount or a wrong amount is still not let through
        val due = page.copy(elements = page.elements + el("Total ¥25", top = 800))
        assertTrue(approved(request(null)).permits(hit, due, 2) is Permit.Mismatch)
        assertTrue(approved(request("$150-200/day")).permits(hit, due, 2) is Permit.Mismatch)
        assertEquals(Permit.Allowed, approved(request("¥25")).permits(hit, due, 2))
    }

    // Buttons that contact someone or submit an application are checked as a submit: the target (job, company) may be anywhere on the screen, and there is no input field text to check
    @Test fun contactButtonApprovalChecksTargetOnScreen() {
        val page = ScreenSnapshot("s", "www.jobs.example", listOf(el("Product Manager · Some Company", top = 400), el("¥25", top = 430), el("Chat now", top = 460)), 1080, 2400)
        val r = req(IrrevAction.submit, "www.jobs.example", target = "Product Manager", content = "Tap Chat now to send the preset greeting")
        assertEquals(Permit.Allowed, approved(r).permits(hit(IrrevAction.submit), page, 2))
        assertTrue(approved(r.copy(target = "Operations Specialist")).permits(hit(IrrevAction.submit), page, 2) is Permit.Mismatch)
    }

    @Test fun declineGrantsNothing() {
        val g = ConfirmationGate()
        g.declare(req(IrrevAction.send, "com.a"), "com.a")
        g.decide(false)
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 1))
        g.decide(true)
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 1))
    }

    @Test fun mismatchWhenForegroundDiffers() {
        val g = ConfirmationGate()
        assertEquals(DeclareResult.Mismatch, g.declare(req(IrrevAction.send, "com.a"), "com.b"))
        assertEquals(DeclareResult.Mismatch, g.declare(req(IrrevAction.send, "com.a"), null))
        g.decide(true)
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 1))
    }

    @Test fun resetDropsUnusedApprovals() {
        val g = approved(req(IrrevAction.send, "com.a"))
        g.reset()
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 2))
    }

    // C3: the approval is bound to the declared content
    @Test fun approvalMustMatchTargetAndContent() {
        assertTrue(approved(req(IrrevAction.send, "com.a", target = "Blake Rivera")).permits(hit(IrrevAction.send), chat(), 2) is Permit.Mismatch)
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), chat(typed = "See you the day after tomorrow"), 2) is Permit.Mismatch)
        // Scenario B: the chat has a "See you tomorrow" message, but the input field holds something else
        val bubble = chat(typed = "See you the day after tomorrow", more = arrayOf(el("See you tomorrow", top = 500)))
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), bubble, 2) is Permit.Mismatch)
        // Scenario A: "See you tomorrow" was approved, but what was typed is "See you tomorrow + a link"
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), chat(typed = "See you tomorrow http://x.example"), 2) is Permit.Mismatch)
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), chat(typed = ""), 2, typing = "See you tomorrow http://x.example") is Permit.Mismatch)
        // When the declared content was shortened (ends with ...), the prefix is compared
        val long = "A very long piece of text ".repeat(10)
        val capped = long.take(199) + "…"
        assertEquals(Permit.Allowed, approved(req(IrrevAction.send, "com.a", content = capped)).permits(hit(IrrevAction.send), chat(typed = long), 2))
        // phone_type_text with Enter: what is compared is the text this step types
        val empty = chat(typed = "")
        assertEquals(Permit.Allowed, approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), empty, 2, typing = "See you tomorrow"))
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), empty, 2, typing = "Something else") is Permit.Mismatch)
        // A delete does not compare content; the target may be in any non-editable place on the screen
        val del = ScreenSnapshot("s", "com.a", listOf(el("Alex Morgan", top = 500), el("¥25", top = 550), el("Delete", top = 600)), 1080, 2400)
        assertEquals(Permit.Allowed, approved(req(IrrevAction.delete, "com.a", content = "the whole conversation")).permits(hit(IrrevAction.delete), del, 2))
    }

    // Round 2, 2: the target must be in the title bar (for a send), not only in the input field, and at least two characters
    @Test fun targetBindingIsStrict() {
        // "Alex Morgan said see you tomorrow" was typed in Blake Rivera's chat
        val other = chat(peer = "Blake Rivera", typed = "Alex Morgan said see you tomorrow")
        assertTrue(approved(req(IrrevAction.send, "com.a", content = "Alex Morgan said see you tomorrow")).permits(hit(IrrevAction.send), other, 2) is Permit.Mismatch)
        // Alex Morgan only in the chat body (not at the top) does not count either
        val body = chat(peer = "Blake Rivera", more = arrayOf(el("Alex Morgan", top = 500)))
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), body, 2) is Permit.Mismatch)
        assertTrue(approved(req(IrrevAction.send, "com.a", target = "A")).permits(hit(IrrevAction.send), chat(peer = "A"), 2) is Permit.Mismatch)
    }

    // Round 2, 3: an order needs an amount, and the amount must be on the screen
    @Test fun orderAmountMustBeOnScreen() {
        fun order(amount: String?) = ConfirmationRequest(IrrevAction.order, "Headphones", "Buy a pair of headphones", amount, "com.a")
        val page = ScreenSnapshot("s", "com.a", listOf(el("Headphones", top = 300), el("¥25.00", top = 400), el("Buy now", top = 900)), 1080, 2400)
        assertEquals(Permit.Allowed, approved(order("25 dollars")).permits(hit(IrrevAction.order), page, 2))
        assertTrue(approved(order("¥39")).permits(hit(IrrevAction.order), page, 2) is Permit.Mismatch)
        assertTrue(approved(order(null)).permits(hit(IrrevAction.order), page, 2) is Permit.Mismatch)
    }

    @Test fun dollarTotalsBindTheAmount() {
        fun order(amount: String) = ConfirmationRequest(IrrevAction.order, "Headphones", "Buy a pair of headphones", amount, "com.a")
        val page = ScreenSnapshot("s", "com.a", listOf(el("Headphones", top = 300), el("Shipping NT$60", top = 350), el("Total NT$1,290", top = 400), el("Checkout", top = 900)), 1080, 2400)
        assertEquals(Permit.Allowed, approved(order("NT$1290")).permits(hit(IrrevAction.order), page, 2))
        assertTrue(approved(order("NT$60")).permits(hit(IrrevAction.order), page, 2) is Permit.Mismatch)
    }

    // C3: it only lets through the very next step
    @Test fun approvalExpiresOnOtherWritesAndAfterThreeSteps() {
        for (t in listOf("phone_tap", "phone_swipe", "phone_scroll", "phone_back", "phone_launch_app", "phone_press_key")) {
            val g = approved(req(IrrevAction.send, "com.a"))
            g.noteWrite(verb(t))
            assertEquals(t, Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 2))
        }
        val typing = approved(req(IrrevAction.send, "com.a"))
        typing.noteWrite(verb("phone_clear_text")); typing.noteWrite(verb("phone_type_text"))
        assertEquals(Permit.Allowed, typing.permits(hit(IrrevAction.send), chat(), 2))
        assertEquals(Permit.Allowed, approved(req(IrrevAction.send, "com.a"), step = 1).permits(hit(IrrevAction.send), chat(), 4))
        assertTrue(approved(req(IrrevAction.send, "com.a"), step = 1).permits(hit(IrrevAction.send), chat(), 5) is Permit.Mismatch)
    }

    // I1 / M2
    @Test fun paymentNeverApprovedAndDeclinedKindNotAskedAgain() {
        val g = ConfirmationGate()
        assertEquals(DeclareResult.Unsupported, g.declare(req(IrrevAction.pay, "com.a"), "com.a"))
        assertEquals(DeclareResult.Pending, g.declare(req(IrrevAction.send, "com.a"), "com.a"))
        g.decide(false)
        assertEquals(DeclareResult.Declined, g.declare(req(IrrevAction.send, "com.a", target = "Blake Rivera"), "com.a"))
        assertEquals(DeclareResult.Pending, g.declare(req(IrrevAction.delete, "com.a"), "com.a"))
        g.reset()
        assertEquals(DeclareResult.Pending, g.declare(req(IrrevAction.send, "com.a"), "com.a"))
        // Even with another approval, payment is not let through
        g.decide(true)
        assertTrue(g.permits(hit(IrrevAction.pay), chat(), 1) is Permit.Mismatch)
    }

    // 0b-2: the amount is only compared with numbers that carry a currency; with a total it uses the total, without one the largest outside the scrollable area
    @Test fun orderAmountComparedWithCurrencyAmountsAndTotal() {
        fun order(amount: String) = ConfirmationRequest(IrrevAction.order, "Headphones", "Buy a pair of headphones", amount, "com.a")
        val page = ScreenSnapshot("s", "com.a", listOf(
            el("Headphones", top = 100), el("25 sold", top = 200), el("Spend 25 save 3", top = 300), el("¥2,599", top = 400), el("Submit order", top = 900),
        ), 1080, 2400)
        assertTrue(approved(order("25")).permits(hit(IrrevAction.order), page, 2) is Permit.Mismatch)
        assertTrue(approved(order("3 dollars")).permits(hit(IrrevAction.order), page, 2) is Permit.Mismatch)
        assertEquals(Permit.Allowed, approved(order("2599 dollars")).permits(hit(IrrevAction.order), page, 2))
        // With a total only the total counts (the label and the amount in one element, or the one right after the label)
        val total = ScreenSnapshot("s", "com.a", listOf(
            el("Headphones", top = 100), el("¥2599", top = 200), el("Shipping ¥10", top = 300), el("Total:", top = 900), el("¥2609", top = 900), el("Submit order", top = 900),
        ), 1080, 2400)
        assertTrue(approved(order("2599")).permits(hit(IrrevAction.order), total, 2) is Permit.Mismatch)
        assertEquals(Permit.Allowed, approved(order("¥2609.00")).permits(hit(IrrevAction.order), total, 2))
        val inline = ScreenSnapshot("s", "com.a", listOf(el("Headphones", top = 100), el("Amount due ¥88", top = 900)), 1080, 2400)
        assertEquals(Permit.Allowed, approved(order("88 dollars")).permits(hit(IrrevAction.order), inline, 2))
        // Prices inside a scrollable area do not count
        val scrolled = ScreenSnapshot("s", "com.a", listOf(
            UiElement("@e9", "v", "", 0, 0, listOf(0, 0, 999, 800), null, false, false, true),
            el("Headphones", top = 100), el("¥2599", top = 200), el("¥19", top = 850),
        ), 1080, 2400)
        assertTrue(approved(order("2599")).permits(hit(IrrevAction.order), scrolled, 2) is Permit.Mismatch)
        assertEquals(Permit.Allowed, approved(order("19")).permits(hit(IrrevAction.order), scrolled, 2))
    }

    private fun at(name: String, l: Int, t: Int, r: Int, b: Int, editable: Boolean = false, scrollable: Boolean = false, hint: Boolean = false) =
        UiElement("@e", "v", name, 0, 0, listOf(l, t, r, b), null, true, editable, scrollable, hint = hint)
    private fun order(amount: String) = ConfirmationRequest(IrrevAction.order, "Headphones", "Buy a pair of headphones", amount, "com.a")
    private fun page(vararg e: UiElement) = ScreenSnapshot("s", "com.a", listOf(at("Headphones", 0, 100, 999, 160)) + e, 1080, 2400)

    // Fix 1 I1(a): the total is split into several segments
    @Test fun splitTotalIsJoined() {
        val p = page(at("Total:", 0, 900, 150, 960), at("¥", 160, 900, 190, 960), at("1299", 200, 900, 300, 960), at(".00", 300, 900, 350, 960),
            at("Submit order", 700, 900, 999, 960))
        assertEquals(Permit.Allowed, approved(order("1299 dollars")).permits(Irreversible(IrrevAction.order, "Submit order"), p, 2))
        assertTrue(approved(order("1299.5")).permits(Irreversible(IrrevAction.order, "Submit order"), p, 2) is Permit.Mismatch)
        // A total label whose amount cannot be read: not let through
        val unreadable = page(at("Total:", 0, 900, 150, 960), at("¥2599", 0, 300, 999, 360), at("Submit order", 700, 900, 999, 960))
        assertTrue(approved(order("2599")).permits(Irreversible(IrrevAction.order, "Submit order"), unreadable, 2) is Permit.Mismatch)
    }

    // Fix 1 I1(b): "Total ¥1" typed in a notes box and each shop's total in a list do not count; discount-like amounts do not count
    @Test fun typedAndPerShopTotalsIgnored() {
        val p = page(
            at("", 0, 0, 999, 800, scrollable = true),
            at("Shop subtotal Total ¥30", 0, 200, 999, 260),
            at("Total¥1", 0, 400, 999, 460, editable = true),
            at("Discount ¥5", 0, 850, 400, 900),
            at("Total ¥95", 0, 900, 600, 960), at("Submit order", 700, 900, 999, 960),
        )
        assertEquals(Permit.Allowed, approved(order("95")).permits(Irreversible(IrrevAction.order, "Submit order"), p, 2))
        for (a in listOf("1", "30", "5")) assertTrue(a, approved(order(a)).permits(Irreversible(IrrevAction.order, "Submit order"), p, 2) is Permit.Mismatch)
        // Without a total: discounts and shipping are not the largest amount
        val noTotal = page(at("¥99", 0, 300, 999, 360), at("Shipping ¥120", 0, 400, 999, 460), at("Spend 200 save 150", 0, 500, 999, 560), at("Buy now", 0, 900, 999, 960))
        assertEquals(Permit.Allowed, approved(order("99")).permits(Irreversible(IrrevAction.order, "Buy now"), noTotal, 2))
    }

    // Fix 1 I1(c): the totals are only inside the scrollable area and there is a coupon outside: take the total closest to the button
    @Test fun totalInsideScrollWithCouponOutside() {
        val p = page(
            at("", 0, 0, 999, 800, scrollable = true),
            at("Total ¥10", 0, 100, 999, 160),
            at("Total ¥88", 0, 700, 999, 760),
            at("Coupon -¥10", 0, 820, 999, 880),
            at("Submit order", 700, 900, 999, 960),
        )
        assertEquals(Permit.Allowed, approved(order("88")).permits(Irreversible(IrrevAction.order, "Submit order"), p, 2))
        assertTrue(approved(order("10")).permits(Irreversible(IrrevAction.order, "Submit order"), p, 2) is Permit.Mismatch)
    }
}

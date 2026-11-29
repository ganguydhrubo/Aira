package com.ganguydhrubo.aira.core.safety.gate

import com.ganguydhrubo.aira.core.safety.gate.GateTarget
import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class FinancialJobTitleTest {
    private val detector = IrreversibleDetector
    private fun element(name: String, ref: String = "@e1", clickable: Boolean = true) =
        UiElement(ref, "button", name, 0, 0, listOf(100, 200, 900, 300), null, clickable, false, false)
    private fun screen(vararg elements: UiElement, id: String = "s1") =
        ScreenSnapshot(id, "com.example.jobs", elements.toList(), 1080, 2400)
    private fun args(value: String) = Json.parseToJsonElement(value).jsonObject

    @Test fun financialJobTitlesAreNotPaymentActions() {
        for (title in listOf(
            "Cross-border Payments Product Manager", "Pay Product Manager", "Pay Engineer", "Pay Operations", "Pay Architect",
            "Pay Specialist", "Transfer Accountant", "Settlement Accountant", "Pay Software Engineer", "Pay Operations Manager",
            "Pay Product Manager Beijing", "Pay Product Manager (Cross-border)", "Pay Product Manager 20-40K",
        )) {
            assertNull(title, detector.matchName(title))
        }
    }

    @Test fun jobTitleClicksWorkForReferencesCoordinatesAndFallbackLabels() {
        val title = "Cross-border Pay Product Manager"
        val s = screen(element(title))
        for (call in listOf(
            """{"ref":"@e1","snapshotId":"s1"}""",
            """{"x":500,"y":250}""",
            """{"x":500,"y":250,"target":"$title","text":"$title","seen":"$title"}""",
        )) assertNull(call, detector.classify(GateTarget.Tap, args(call), s, s))
        for (key in listOf("target", "text", "seen")) {
            assertNull(key, detector.classify(GateTarget.Tap, args("""{"x":500,"y":250,"$key":"$title"}"""), null))
        }
        val card = screen(element(""), element(title, "@e2", clickable = false))
        assertNull(detector.classify(GateTarget.Tap, args("""{"ref":"@e1","snapshotId":"s1"}"""), card))
    }

    @Test fun jobTitleDoesNotSupplyPaymentContext() {
        val title = element("Cross-border Pay Product Manager", clickable = false)
        val salary = element("$150-200/day", "@e2", clickable = false).copy(bounds = listOf(100, 400, 900, 450))
        val s = screen(title, salary)
        assertNull(detector.paymentPage(s))
        assertFalse(detector.hasPayableAmount(s))
        assertNull(detector.matchName("OK", screen(title)))
    }

    @Test fun explicitActionsAndOtherOccurrencesStillMatch() {
        for (label in listOf(
            "Pay", "Confirm payment", "Pay now", "Transfer to accountant", "Pay the manager", "Pay with PayPal",
            "Confirm Pay Product Manager", "Please pay engineer", "Please first pay engineer",
            "Now pay engineer", "Pay Engineer $100", "Pay Accountant (¥100)",
            "Pay Product Manager service fee", "Pay Engineer salary", "Pay Product Manager Pay", "Pay Engineer Pay",
        )) assertEquals(label, IrrevAction.pay, detector.matchName(label))
        assertEquals(IrrevAction.delete, detector.matchName("Delete Pay Product Manager"))
        assertEquals(IrrevAction.order, detector.matchName("Buy Pay Product Manager course"))
        assertEquals(IrrevAction.order, detector.matchName("Submit order"))
        assertEquals(IrrevAction.order, detector.matchName("Checkout Engineer $100"))
        assertEquals(IrrevAction.submit, detector.matchName("Chat now"))
    }

    @Test fun jobTitleCannotHidePaymentResourceOrFreshPaymentButton() {
        val old = screen(element("Cross-border Pay Product Manager"))
        val tap = args("""{"ref":"@e1","snapshotId":"s1"}""")
        val now = screen(element("Pay now"), id = "fresh")
        assertEquals(IrrevAction.pay, detector.classify(GateTarget.Tap, tap, old, now)?.action)
        val resource = screen(element("Cross-border Pay Product Manager").copy(resourceId = "com.example:id/btn_pay"))
        assertEquals(IrrevAction.pay, detector.classify(GateTarget.Tap, tap, resource)?.action)
        val checkout = screen(element("Cross-border Pay Product Manager"),
            element("Confirm payment", "@e2").copy(bounds = listOf(100, 800, 900, 900)))
        assertEquals(IrrevAction.pay, detector.classify(GateTarget.Tap,
            args("""{"ref":"@e2","snapshotId":"s1"}"""), checkout)?.action)
        assertEquals(IrrevAction.pay, detector.matchName("OK", checkout))
    }

    @Test fun occupationFollowedByPaymentDetailsIsStillAPayment() {
        for (label in listOf("Pay Engineer salary", "Pay Product Manager (service fee)", "Pay Specialist - fee", "Pay Accountant compensation")) {
            assertEquals(label, IrrevAction.pay, detector.matchName(label))
        }
        assertEquals(IrrevAction.order, detector.matchName("Checkout Accountant salary"))
    }
}

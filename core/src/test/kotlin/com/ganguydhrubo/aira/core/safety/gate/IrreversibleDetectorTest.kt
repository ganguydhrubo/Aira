package com.ganguydhrubo.aira.core.safety.gate

import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun el(
    ref: String, name: String, bounds: List<Int>, res: String? = null, clickable: Boolean = true,
    editable: Boolean = false, focused: Boolean = false, scrollable: Boolean = false, hint: Boolean = false,
) = UiElement(ref, if (editable) "edit" else "button", name, 0, 0, bounds, res, clickable, editable, scrollable, hint = hint, focused = focused)

private fun snap(vararg e: UiElement, id: String = "s1") = ScreenSnapshot(id, "com.chat", e.toList(), 1080, 2400)
private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

class IrreversibleDetectorTest {
    private val d = IrreversibleDetector

    @Test fun englishSendButton() {
        val s = snap(el("@e1", "Send", listOf(800, 900, 990, 990)), el("@e2", "Send (1)", listOf(0, 0, 100, 100)), el("@e3", "Confirm payment", listOf(0, 200, 100, 300)))
        assertEquals(Irreversible(IrrevAction.send, "Send"), d.classify("phone_tap", args("""{"ref":"@e1","snapshotId":"s1"}"""), s))
        assertEquals(IrrevAction.send, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), s)?.action)
        assertEquals(IrrevAction.pay, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), s)?.action)
        assertNull(d.matchName("Where is the photo I sent to my friend"))
        for ((w, a) in listOf("Delete" to IrrevAction.delete, "Leave group" to IrrevAction.delete, "Submit order" to IrrevAction.order,
            "Buy now" to IrrevAction.order, "Transfer" to IrrevAction.pay, "Confirm donation" to IrrevAction.pay, "Donate now" to IrrevAction.pay,
            "Publish" to IrrevAction.send, "Register" to IrrevAction.order)) {
            assertEquals(w, a, d.matchName(w))
        }
    }

    // The words an English user sees on payment, transfer, delete and similar buttons must all be caught
    @Test fun englishPaymentAndIrreversibleButtonsAreCaught() {
        val pay = listOf(
            "Pay", "Pay now", "Pay $25.00", "Pay with card", "Pay with PayPal", "Make a payment", "Make payment", "Confirm payment",
            "Complete payment", "Transfer", "Transfer money", "Transfer funds", "Bank transfer", "Send money", "Top up", "Top up now",
            "Confirm top up", "Add funds", "Withdraw", "Withdraw funds", "Cash out", "Donate", "Make a donation", "Tip", "Send tip",
            "Go to cashier", "Pay bills", "Slide to pay",
        )
        for (w in pay) assertEquals(w, IrrevAction.pay, d.matchName(w))
        val order = listOf(
            "Place order", "Place your order", "Buy now", "Buy", "Checkout", "Check out", "Proceed to checkout", "Complete purchase",
            "Purchase", "Confirm order", "Cancel order", "Confirm delivery", "Request a refund",
        )
        for (w in order) assertEquals(w, IrrevAction.order, d.matchName(w))
        val delete = listOf(
            "Delete", "Delete account", "Delete conversation", "Remove", "Remove from cart", "Clear all", "Clear history", "Empty trash",
            "Unsubscribe", "Unsend", "Recall", "Log out", "Leave group", "Deactivate account",
        )
        for (w in delete) assertEquals(w, IrrevAction.delete, d.matchName(w))
        val send = listOf("Send", "Send message", "Post", "Post comment", "Reply", "Publish", "Forward", "Forward to a friend", "Comment")
        for (w in send) assertEquals(w, IrrevAction.send, d.matchName(w))
        // Entrances, history pages and status labels are not actions
        for (w in listOf("Payment history", "Payment methods", "Payment settings", "Pending payment", "Top up history", "Top-up centre",
            "Transfer details", "Purchase history", "Pending purchase", "Refund status", "Order history", "Withdrawal info")) {
            assertNull(w, d.matchName(w))
        }
        // Each of these on a real tap on a screen
        for (w in pay + order + delete) {
            val s = snap(el("@e1", w, listOf(100, 800, 900, 900)))
            assertNotNull(w, d.classify("phone_tap", args("""{"ref":"@e1","snapshotId":"s1"}"""), s))
            assertNotNull(w, d.classify("phone_tap", args("""{"x":500,"y":850}"""), s))
        }
    }

    @Test fun englishAndCoordinateTaps() {
        val s = snap(
            el("@e1", "", listOf(0, 0, 999, 999), clickable = false),
            el("@e2", "Place order", listOf(100, 800, 900, 900)),
            el("@e3", "Buy Now", listOf(100, 600, 900, 700)),
        )
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"x":500,"y":850}"""), s)?.action)
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"x":[400,600],"y":650}"""), s)?.action)
        assertNull(d.classify("phone_tap", args("""{"x":500,"y":300}"""), s))
        for ((w, a) in listOf("Send" to IrrevAction.send, "post" to IrrevAction.send, "Pay now" to IrrevAction.pay,
            "Donate now" to IrrevAction.pay, "Delete" to IrrevAction.delete, "Clear all" to IrrevAction.delete, "Checkout" to IrrevAction.order)) {
            assertEquals(w, a, d.matchName(w))
        }
        val r = snap(el("@e1", "", listOf(0, 0, 100, 100), res = "com.chat:id/btnSend"))
        assertEquals(IrrevAction.send, d.classify("phone_tap", args("""{"ref":"@e1","snapshotId":"s1"}"""), r)?.action)
    }

    @Test fun iconOnlyButtonFallsBackToTargetLabel() {
        val icon = snap(el("@e1", "", listOf(800, 900, 990, 990), res = "com.chat:id/iv_icon"))
        assertNull(d.classify("phone_tap", args("""{"x":900,"y":950}"""), icon))
        assertEquals(Irreversible(IrrevAction.send, "Send"), d.classify("phone_tap", args("""{"x":900,"y":950,"target":"Send"}"""), icon))
        val box = snap(el("@e1", "", listOf(800, 900, 990, 990)), el("@e2", "Delete", listOf(820, 920, 980, 980), clickable = false))
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"ref":"@e1","snapshotId":"s1"}"""), box)?.action)
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"x":1,"y":1,"target":"Delete"}"""), null)?.action)
        assertEquals(IrrevAction.send, d.classify("phone_tap", args("""{"ref":"@e9","snapshotId":"old","target":"Send"}"""), icon)?.action)
        assertTrue(d.unresolved("phone_tap", args("""{"ref":"@e1","snapshotId":"old"}"""), icon))
        assertTrue(d.unresolved("phone_tap", args("""{"x":1,"y":1}"""), null))
        assertFalse(d.unresolved("phone_tap", args("""{"x":900,"y":950}"""), icon))
    }

    // M6: when the point found by looking at the image has no named element (custom-drawn UI, unnamed icon), judge by the text on the same row
    @Test fun unnamedSpotJudgedByRowText() {
        val s = snap(
            el("@e1", "", listOf(0, 0, 999, 999), clickable = false),
            el("@e2", "Delete", listOf(800, 400, 990, 460), clickable = false),
            el("@e3", "", listOf(50, 400, 150, 460)),
            el("@e4", "John Smith", listOf(0, 600, 999, 660), clickable = false),
            el("@e5", "Deleted records list", listOf(0, 0, 999, 300), clickable = false),
        )
        assertEquals(Irreversible(IrrevAction.delete, "Delete"), d.classify("phone_tap", args("""{"x":100,"y":430}"""), s))
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"x":400,"y":430}"""), s)?.action)
        assertNull(d.classify("phone_tap", args("""{"x":400,"y":630}"""), s))
        // An element that is too tall (container, large block of text) is not "the same row"
        assertNull(d.classify("phone_tap", args("""{"x":400,"y":200}"""), s))
        // When a named element is hit, only it is judged
        assertNull(d.classify("phone_tap", args("""{"x":500,"y":640}"""), s))
    }

    // Buttons that contact someone or submit an application in one tap count as submit; existing conversations, records, support pages and places that only open a message box do not
    @Test fun contactAndApplyButtonsAreSubmissions() {
        for (w in listOf("Chat now", "Start chat", "Start a conversation", "Say hi", "say  hello!", "Easy Apply", "Apply now", "Apply for this job",
            "Contact recruiter", "Contact them", "Send resume", "Submit application", "One-click apply", "Chat now >")) {
            assertEquals(w, IrrevAction.submit, d.matchName(w))
        }
        for (w in listOf("Continue chat", "Chat history", "Contact support", "Contact us", "Message", "Messages", "Direct message", "Apply",
            "Apply for permission", "Contact", "Applied", "Tips for chatting")) {
            assertNull(w, d.matchName(w))
        }
        // The button is in a job detail (right side of the list): tapping it by number needs confirmation
        val s = snap(el("@e1", "AI Agent Engineer", listOf(300, 100, 999, 160), clickable = false), el("@e2", "Chat now", listOf(800, 180, 990, 230)),
            el("@e3", "Interested", listOf(600, 180, 780, 230)))
        assertEquals(Irreversible(IrrevAction.submit, "Chat now"), d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), s))
        assertNull(d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), s))
    }

    @Test fun submitOnlyExactMatch() {
        assertEquals(IrrevAction.submit, d.matchName("Submit"))
        assertEquals(IrrevAction.submit, d.matchName("Confirm submit"))
        assertEquals(IrrevAction.submit, d.matchName(" Submit "))
        assertNull(d.matchName("Submit search"))
        assertNull(d.matchName("Submitted"))
        val s = snap(el("@e1", "", listOf(0, 0, 100, 100), res = "com.x:id/search_submit"))
        assertNull(d.classify("phone_tap", args("""{"ref":"@e1","snapshotId":"s1"}"""), s))
    }

    @Test fun searchEnterIsNotSend() {
        val s = snap(el("@e1", "Search products", listOf(0, 0, 999, 100), res = "com.shop:id/search_input", editable = true))
        assertNull(d.classify("phone_type_text", args("""{"text":"headphones","pressEnter":true}"""), s))
        assertNull(d.classify("phone_type_text", args("""{"text":"headphones","pressEnter":true,"ref":"@e1","snapshotId":"s1"}"""), s))
        assertNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), s))
        val focusedSearch = snap(el("@e1", "Search", listOf(0, 0, 999, 100), editable = true, focused = true, hint = true), el("@e2", "Notes", listOf(0, 200, 999, 300), editable = true))
        assertNull(d.classify("phone_press_key", args("""{"key":"66"}"""), focusedSearch))
    }

    @Test fun chatEnterIsSend() {
        val s = snap(el("@e1", "Say something...", listOf(0, 900, 800, 999), editable = true))
        assertEquals(IrrevAction.send, d.classify("phone_type_text", args("""{"text":"Hello","pressEnter":true}"""), s)?.action)
        assertNull(d.classify("phone_type_text", args("""{"text":"Hello"}"""), s))
        val r = snap(el("@e1", "", listOf(0, 900, 800, 999), res = "com.chat:id/chat_input", editable = true))
        assertEquals(IrrevAction.send, d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), r)?.action)
        assertEquals(IrrevAction.send, d.classify("phone_type_text", args("""{"text":"hi","pressEnter":true,"ref":"@e1","snapshotId":"s1"}"""), r)?.action)
        assertNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_DEL"}"""), r))
    }

    @Test fun readOnlyToolsNeverMatch() {
        val s = snap(el("@e1", "Send", listOf(0, 0, 999, 999)))
        for (t in listOf("phone_observe", "phone_list_elements", "phone_screenshot", "phone_list_apps", "phone_diagnose", "wait", "knowledge_search", "knowledge_read", "skill_search", "skill_read",
            "phone_back", "phone_clear_text", "phone_launch_app", "ask_user", "request_confirmation", "finish", "end_not_done")) {
            assertNull(t, d.classify(t, args("""{"ref":"@e1","snapshotId":"s1","x":500,"y":500,"target":"Send"}"""), s))
        }
    }

    // C1: a coordinate tap is judged on the screen read just now, not the one the model saw last time
    @Test fun coordinateTapUsesFreshRead() {
        val old = snap(el("@e1", "+", listOf(800, 900, 990, 990)))
        val now = snap(el("@e1", "Send", listOf(800, 900, 990, 990)), id = "fresh")
        assertNull(d.classify("phone_tap", args("""{"x":900,"y":950}"""), old))
        assertEquals(IrrevAction.send, d.classify("phone_tap", args("""{"x":900,"y":950}"""), old, now)?.action)
        // ref: the element in the original read or at the same position now, a hit on either counts
        assertEquals(IrrevAction.send, d.classify("phone_tap", args("""{"ref":"@e1","snapshotId":"s1"}"""), old, now)?.action)
    }

    // C2: judged by key code (numeric spelling, Space); an input field defaults to send and only a search field passes; a focused button follows the word list
    @Test fun activatingKeysAndFocus() {
        val plain = snap(el("@e1", "Notes", listOf(0, 0, 999, 100), editable = true, focused = true))
        for (k in listOf("066", "KEYCODE_NUMPAD_ENTER", "23")) assertEquals(k, IrrevAction.send, d.classify("phone_press_key", args("""{"key":"$k"}"""), plain)?.action)
        assertNull("Space in an input field is just typing", d.classify("phone_press_key", args("""{"key":"KEYCODE_SPACE"}"""), plain))
        assertEquals(IrrevAction.send, d.classify("phone_type_text", args("""{"text":"x","pressEnter":true}"""), plain)?.action)
        val button = snap(el("@e1", "Send", listOf(0, 0, 999, 100), focused = true))
        assertEquals(IrrevAction.send, d.classify("phone_press_key", args("""{"key":"KEYCODE_SPACE"}"""), button)?.action)
        assertEquals(IrrevAction.send, d.classify("phone_press_key", args("""{"key":"KEYCODE_DPAD_CENTER"}"""), button)?.action)
        assertNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), snap(el("@e1", "Back", listOf(0, 0, 999, 100), focused = true))))
        // The focus cannot be found, or the screen has no input field: counts as a hit
        assertNotNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), snap(el("@e1", "Title", listOf(0, 0, 999, 100), clickable = false))))
        assertNotNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), null))
        assertNotNull(d.classify("phone_type_text", args("""{"text":"x","pressEnter":true}"""), snap(el("@e1", "Notes", listOf(0, 0, 999, 100), editable = true))))
    }

    // I2/M1: strong words, generic confirmation, English phrases, excluded words, count entrances
    @Test fun wordMatchingExamples() {
        val hits = mapOf(
            "Delete chat history" to IrrevAction.delete, "Recall" to IrrevAction.delete, "Forward to a friend" to IrrevAction.send,
            "Request a refund" to IrrevAction.order, "Cancel order" to IrrevAction.order, "Confirm delivery" to IrrevAction.order,
            "Go to checkout (3)" to IrrevAction.order, "Pay with PayPal" to IrrevAction.pay, "Send message" to IrrevAction.send,
            "Post comment" to IrrevAction.send, "Delete conversation" to IrrevAction.delete, "DELETE" to IrrevAction.delete,
            "Comment" to IrrevAction.send, "Reply:" to IrrevAction.send, "Book now" to IrrevAction.order, "Confirm booking" to IrrevAction.order,
            "John Smith Delete" to IrrevAction.delete,
        )
        for ((w, a) in hits) assertEquals(w, a, d.matchName(w))
        for (w in listOf("Comment (23)", "Comments", "Payment methods", "Payment settings", "Booking guide", "Postpone", "Sender", "Payment history",
            "Submit search", "OK", "This is a long chat message that mentions the word delete in it")) {
            assertNull(w, d.matchName(w))
        }
        // Generic confirmation: only counts when the same screen has a strong word or an amount
        val dialog = snap(el("@e1", "Are you sure you want to delete this message?", listOf(0, 300, 999, 400), clickable = false), el("@e2", "OK", listOf(500, 500, 999, 600)))
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), dialog)?.action)
        val sheet = snap(el("@e1", "Total ¥ 39.90", listOf(0, 300, 999, 400), clickable = false), el("@e2", "Confirm", listOf(500, 500, 999, 600)))
        // Only an amount and no pay word: judged as an order (an approval must match the amount against "Total")
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), sheet)?.action)
        val plain = snap(el("@e1", "Saved", listOf(0, 300, 999, 400), clickable = false), el("@e2", "Done", listOf(500, 500, 999, 600)))
        assertNull(d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), plain))
        // A pending status word before the phrase is not an action, so it gives a generic OK no context
        val tabs = snap(el("@e1", "Pending purchase", listOf(0, 300, 999, 400), clickable = false), el("@e2", "OK", listOf(500, 500, 999, 600)))
        assertNull(d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), tabs))
        // "post" in a resource ID does not count
        assertNull(d.classify("phone_tap", args("""{"ref":"@e1","snapshotId":"s1"}"""), snap(el("@e1", "", listOf(0, 0, 99, 99), res = "com.x:id/post_list"))))
    }

    // Dollar, euro and pound amounts: judged by the same word lists
    @Test fun currencyAmounts() {
        for (amount in listOf("Total NT$ 390", "Total $12.99", "US$12.99", "Total €12.99", "Total £9.99", "Amount due $5")) {
            val sheet = snap(el("@e1", amount, listOf(0, 300, 999, 400), clickable = false), el("@e2", "OK", listOf(500, 500, 999, 600)))
            assertEquals(amount, IrrevAction.order, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), sheet)?.action)
        }
        val pay = snap(el("@e1", "Payment method", listOf(0, 300, 999, 360), clickable = false),
            el("@e2", "NT$390", listOf(0, 400, 999, 460), clickable = false), el("@e3", "Confirm", listOf(500, 600, 999, 700)))
        assertEquals(IrrevAction.pay, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), pay)?.action)
        assertNotNull(d.paymentPage(pay))
        // A subtotal is not a total label
        val sub = snap(el("@e1", "Subtotal", listOf(0, 300, 999, 400), clickable = false), el("@e2", "Done", listOf(500, 500, 999, 600)))
        assertNull(d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), sub))
    }

    // I3: a long enough horizontal swipe starting on a list row = swipe to delete
    @Test fun longHorizontalSwipeOnRowIsDelete() {
        val s = snap(el("@e1", "John Smith Yesterday", listOf(0, 300, 999, 400)), el("@e2", "", listOf(0, 0, 999, 999), clickable = false, scrollable = true))
        assertEquals(Irreversible(IrrevAction.delete, "swipe on John Smith Yesterday"),
            d.classify("phone_swipe", args("""{"startX":900,"startY":350,"endX":300,"endY":350}"""), null, s))
        assertNull("too short", d.classify("phone_swipe", args("""{"startX":900,"startY":350,"endX":600,"endY":350}"""), null, s))
        assertNull("vertical swipe", d.classify("phone_swipe", args("""{"startX":500,"startY":800,"endX":500,"endY":200}"""), null, s))
        assertNull("not on the row", d.classify("phone_swipe", args("""{"startX":900,"startY":700,"endX":300,"endY":700}"""), null, s))
        assertEquals(IrrevAction.delete, d.classify("phone_scroll", args("""{"direction":"left","amount":5,"x":500,"y":350}"""), null, s)?.action)
        assertNull("the default amount is not long enough", d.classify("phone_scroll", args("""{"direction":"left","x":500,"y":350}"""), null, s))
        assertNull(d.classify("phone_scroll", args("""{"direction":"down","amount":10}"""), null, s))
    }

    // Round 2, 3: an amount popup over a product page is judged as pay; it cannot borrow "order" to be let through
    @Test fun amountOverOrderPageIsOrderPayWordIsPay() {
        // Choosing options on a product page: Buy now + price + OK, no pay word -> order (can be approved, bound to the amount), not pay
        val s = snap(
            el("@e1", "Buy now", listOf(0, 900, 999, 999)),
            el("@e2", "¥25.00", listOf(0, 500, 999, 560), clickable = false),
            el("@e3", "Confirm", listOf(500, 600, 999, 700)),
        )
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), s)?.action)
        // Payment sheet: ¥25.00 + Confirm + Pay -> pay
        val sheet = snap(
            el("@e1", "Pay", listOf(0, 300, 999, 360), clickable = false),
            el("@e2", "¥25.00", listOf(0, 400, 999, 460), clickable = false),
            el("@e3", "Confirm", listOf(500, 600, 999, 700)),
        )
        assertEquals(IrrevAction.pay, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), sheet)?.action)
        // A pay word on the same screen: pay wins
        val both = snap(el("@e1", "Delete", listOf(0, 0, 99, 99)), el("@e2", "Pay", listOf(0, 200, 99, 299)), el("@e3", "OK", listOf(500, 600, 999, 700)))
        assertEquals(IrrevAction.pay, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), both)?.action)
        // A delete confirmation with a price is still a delete
        val del = snap(el("@e1", "Delete this item?", listOf(0, 300, 999, 400), clickable = false), el("@e2", "¥25.00", listOf(0, 0, 99, 99), clickable = false), el("@e3", "OK", listOf(500, 600, 999, 700)))
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), del)?.action)
    }

    // Round 2, 4: labels such as order status and records are not actions
    @Test fun statusLabelsAreNotActions() {
        for (w in listOf("Pending payment", "Awaiting payment", "Payment successful", "Already paid", "Refund status", "Purchase history",
            "Pending purchase", "Payment details", "Deleted records list", "Top up history")) {
            assertNull(w, d.matchName(w))
        }
        for ((w, a) in listOf("Request a refund" to IrrevAction.order, "Confirm purchase" to IrrevAction.order, "Make a donation" to IrrevAction.pay,
            "Confirm payment" to IrrevAction.pay)) {
            assertEquals(w, a, d.matchName(w))
        }
        // A status label also gives a generic "Confirm" no context
        val tabs = snap(el("@e1", "Pending purchase", listOf(0, 0, 99, 99)), el("@e2", "Confirm", listOf(500, 600, 999, 700)))
        assertNull(d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), tabs))
    }

    // Round 2, 5: Enter in a search field is not a send
    @Test fun searchFieldsRecognized() {
        // A search box that only shows a suggested word is recognized by its resource ID
        val hinted = snap(UiElement("@e1", "edit", "iPhone 16 Pro", 0, 0, listOf(0, 50, 800, 120), "search_edit_frame", true, true, false, hint = true, focused = true))
        assertNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), hinted))
        // A results page keeps the last search word, and the same row has a "Search" button
        val results = snap(el("@e1", "Headphones", listOf(0, 50, 800, 120), editable = true, focused = true), el("@e2", "Search", listOf(820, 60, 990, 110)))
        assertNull(d.classify("phone_type_text", args("""{"text":"bluetooth headphones","pressEnter":true}"""), results))
        assertNull(d.classify("phone_press_key", args("""{"key":"66"}"""), results))
        // The "Search" button is on another row: still judged as a send
        val chat = snap(el("@e1", "Headphones", listOf(0, 900, 800, 999), editable = true, focused = true), el("@e2", "Search", listOf(820, 60, 990, 110)))
        assertEquals(IrrevAction.send, d.classify("phone_press_key", args("""{"key":"66"}"""), chat)?.action)
    }

    // Optional: a swipe starting in a short scrollable area (carousel) is not a swipe to delete
    @Test fun swipeInsideCarouselIsNotDelete() {
        val s = snap(el("@e1", "Recommended New", listOf(0, 300, 999, 400)), el("@e2", "", listOf(0, 250, 999, 450), clickable = false, scrollable = true))
        assertNull(d.classify("phone_swipe", args("""{"startX":900,"startY":350,"endX":300,"endY":350}"""), null, s))
    }

    // 0b-1: text typed in an input field is not a hint: "search" inside it does not make a search field
    @Test fun searchWordsInTypedTextAreNotSearch() {
        val chat = snap(el("@e1", "Help me search for it", listOf(0, 900, 800, 999), editable = true, focused = true))
        assertEquals(IrrevAction.send, d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), chat)?.action)
        val en = snap(el("@e1", "research this", listOf(0, 900, 800, 999), editable = true, focused = true))
        assertEquals(IrrevAction.send, d.classify("phone_type_text", args("""{"text":" please","pressEnter":true}"""), en)?.action)
        // "Search" in a hint still counts
        val hinted = snap(el("@e1", "Search products", listOf(0, 0, 999, 100), editable = true, focused = true, hint = true))
        assertNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), hinted))
    }

    // 0b-3: prices inside scrollable areas are not context; a confirmation with only an amount and no pay word is judged as an order
    @Test fun amountsInsideScrollablesAreNotContext() {
        // Filter panel: a scrollable price list + a bottom "OK"
        val filter = snap(
            el("@e1", "", listOf(0, 200, 999, 800), clickable = false, scrollable = true),
            el("@e2", "¥0-50", listOf(0, 250, 999, 300)),
            el("@e3", "¥50-100", listOf(0, 320, 999, 370)),
            el("@e4", "OK", listOf(500, 850, 999, 950)),
        )
        assertNull(d.classify("phone_tap", args("""{"ref":"@e4","snapshotId":"s1"}"""), filter))
        // Prices in the list are inside the scrollable area; only amounts outside it count
        val sizes = snap(
            el("@e1", "", listOf(0, 0, 999, 700), clickable = false, scrollable = true),
            el("@e2", "¥99.00", listOf(0, 100, 999, 160), clickable = false),
            el("@e3", "Buy now", listOf(0, 900, 999, 999)),
            el("@e4", "OK", listOf(500, 750, 999, 850)),
        )
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"ref":"@e4","snapshotId":"s1"}"""), sizes)?.action)
        assertTrue(d.classify("phone_tap", args("""{"ref":"@e4","snapshotId":"s1"}"""), sizes)?.action != IrrevAction.pay)
    }

    // Fix 1 C1: a payment sheet entirely inside a scrollable area with the confirm tapped inside it still has the amount as context; total labels always count
    @Test fun sheetInsideScrollableStillHasContext() {
        val sheet = snap(
            el("@e0", "", listOf(0, 0, 999, 999), clickable = false, scrollable = true),
            el("@e1", "Total ¥ 39.90", listOf(0, 300, 999, 400), clickable = false),
            el("@e2", "Confirm", listOf(500, 500, 999, 600)),
        )
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), sheet)?.action)
        val plainPrice = snap(
            el("@e0", "", listOf(0, 0, 999, 999), clickable = false, scrollable = true),
            el("@e1", "¥ 39.90", listOf(0, 300, 999, 400), clickable = false),
            el("@e2", "Confirm", listOf(500, 500, 999, 600)),
        )
        assertNotNull(d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), plainPrice))
        // The total is inside the scrollable area and the button outside: the total still counts
        val total = snap(
            el("@e0", "", listOf(0, 0, 999, 800), clickable = false, scrollable = true),
            el("@e1", "Total ¥88", listOf(0, 300, 999, 400), clickable = false),
            el("@e2", "OK", listOf(500, 850, 999, 950)),
        )
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), total)?.action)
    }

    // Fix 1 I2: with an amount, payment method wording, English Pay, and a pay word in any text all count as pay; new strong pay words
    @Test fun paySheetWordingWithAmountIsPay() {
        // Bottom payment sheet: the amount, the payment method and the confirm button are all in the lower half
        fun sheet(word: String) = snap(
            el("@e1", "¥25.00", listOf(0, 600, 999, 660), clickable = false),
            el("@e2", word, listOf(0, 700, 999, 760), clickable = false),
            el("@e3", "Confirm", listOf(500, 850, 999, 950)),
        )
        for (w in listOf("Payment method", "PayPal", "Wallet", "Account balance", "Bank card (1234)", "Cashier", "Passwordless payment enabled", "Use fingerprint",
            "Enter your payment password", "Pay with card", "Checkout total", "This amount will pay the merchant from your account to complete the order")) {
            assertEquals(w, IrrevAction.pay, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), sheet(w))?.action)
        }
        for (w in listOf("Cashier", "Transfer", "Withdraw", "Tip", "Top up", "Send tip")) assertEquals(w, IrrevAction.pay, d.matchName(w))
        for (w in listOf("Pending payment", "Top up history", "Withdraw details")) assertNull(w, d.matchName(w))
        // Without an amount, payment-method wording does not count
        val noAmount = snap(el("@e1", "Wallet", listOf(0, 400, 999, 460), clickable = false), el("@e2", "Confirm", listOf(500, 600, 999, 700)))
        assertNull(d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), noAmount))
    }

    // Fix 1 M9: "search" in a resource ID is recognised as a word
    @Test fun searchResourceIdOnWordBoundary() {
        val research = snap(el("@e1", "", listOf(0, 900, 800, 999), res = "com.x:id/research_input", editable = true, focused = true))
        assertEquals(IrrevAction.send, d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), research)?.action)
        val camel = snap(el("@e1", "", listOf(0, 0, 800, 99), res = "com.x:id/etSearch", editable = true, focused = true))
        assertNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), camel))
    }

    // Fix 2-1: an amount split into several segments (Total | ¥ | 39.90) is also context; a total label without a number also counts
    @Test fun splitAmountRowIsContext() {
        fun row(scrolled: Boolean) = snap(
            *listOfNotNull(
                if (scrolled) el("@e0", "", listOf(0, 0, 999, 999), clickable = false, scrollable = true) else null,
                el("@e1", "Total", listOf(0, 700, 200, 760), clickable = false),
                el("@e2", "¥", listOf(210, 700, 240, 760), clickable = false),
                el("@e3", "39.90", listOf(250, 700, 400, 760), clickable = false),
                el("@e4", "Confirm", listOf(500, 850, 999, 950)),
            ).toTypedArray(),
        )
        assertNotNull(d.classify("phone_tap", args("""{"ref":"@e4","snapshotId":"s1"}"""), row(false)))
        assertNotNull(d.classify("phone_tap", args("""{"ref":"@e4","snapshotId":"s1"}"""), row(true)))
        val noLabel = snap(
            el("@e2", "¥", listOf(210, 700, 240, 760), clickable = false),
            el("@e3", "39.90", listOf(250, 700, 400, 760), clickable = false),
            el("@e4", "Confirm", listOf(500, 850, 999, 950)),
        )
        assertNotNull(d.classify("phone_tap", args("""{"ref":"@e4","snapshotId":"s1"}"""), noLabel))
    }

    // Fix 2-2: text that advertises payment options is not a payment sheet; new pay words only count on the button itself
    @Test fun paymentOptionAdsAreNotPaySheets() {
        val picker = snap(
            el("@e1", "Supports PayPal payment", listOf(0, 600, 999, 660), clickable = false),
            el("@e2", "$99.00", listOf(0, 700, 999, 760), clickable = false),
            el("@e3", "OK", listOf(500, 850, 999, 950)),
        )
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), picker)?.action)
        val cod = snap(
            el("@e1", "Cash on delivery", listOf(0, 300, 999, 360), clickable = false),
            el("@e2", "$99.00", listOf(0, 200, 999, 260), clickable = false),
            el("@e3", "OK", listOf(500, 850, 999, 950)),
        )
        assertTrue(d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), cod)?.action != IrrevAction.pay)
        // "Balance" in the upper half of the page is not a payment sheet
        val page = snap(
            el("@e1", "Account balance", listOf(0, 100, 999, 160), clickable = false),
            el("@e2", "$99.00", listOf(0, 200, 999, 260), clickable = false),
            el("@e3", "OK", listOf(500, 850, 999, 950)),
        )
        assertTrue(d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), page)?.action != IrrevAction.pay)
        for (w in listOf("Top-up centre", "Bill payment history", "Transfer details", "Withdrawal info", "Top up history")) assertNull(w, d.matchName(w))
        for (w in listOf("Top up now", "Confirm top up", "Go to cashier", "Top up", "Confirm withdraw")) assertEquals(w, IrrevAction.pay, d.matchName(w))
    }

    // Changing text in an input field is not irreversible: clearing the search box, tapping into a field with text and the clear-text tool are not blocked; a later submit is judged as usual
    @Test fun editingTextInAFieldIsNeverIrreversible() {
        val field = el("@e1", "How to recover deleted chat history", listOf(100, 100, 800, 160), editable = true)
        val s = snap(
            field,
            el("@e2", "Clear", listOf(810, 100, 880, 160)),
            el("@e3", "", listOf(740, 110, 790, 150), res = "com.app:id/iv_clear"),
            el("@e4", "Search", listOf(890, 100, 990, 160)),
            el("@e5", "Clear", listOf(100, 900, 300, 960)),
            el("@e6", "", listOf(700, 110, 735, 150)),
        )
        for (ref in listOf("@e1", "@e2", "@e3", "@e6")) {
            assertNull(ref, d.classify("phone_tap", args("""{"ref":"$ref","snapshotId":"s1","target":"clear search box"}"""), s))
        }
        // A coordinate tap on the clear key
        assertNull(d.classify("phone_tap", args("""{"x":845,"y":130}"""), s))
        // Clearing text, or typing without Enter: not judged
        assertFalse(d.needsCheck("phone_clear_text", args("""{"ref":"@e1","snapshotId":"s1"}""")))
        assertNull(d.classify("phone_type_text", args("""{"ref":"@e1","snapshotId":"s1","text":"delete"}"""), s))
        // A "Clear" far from the input field (clear cart, clear history) is still a delete
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"ref":"@e5","snapshotId":"s1"}"""), s)?.action)
    }

    @Test fun namedSendInsideAnEditorStillCounts() {
        // A web editor is editable as a whole and the send key is drawn inside it: a named one is judged as usual
        val s = snap(el("@e1", "", listOf(0, 800, 999, 990), editable = true), el("@e2", "Send", listOf(850, 900, 990, 980)),
            el("@e3", "", listOf(700, 900, 840, 980), res = "com.app:id/btn_send"))
        assertEquals(IrrevAction.send, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), s)?.action)
        assertEquals(IrrevAction.send, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), s)?.action)
    }

    @Test fun browserInteractKeysAndDrags() {
        val tool = "web_interact"
        val s = snap(
            el("@e1", "Message", listOf(0, 100, 999, 200), editable = true, focused = true),
            el("@e2", "Delete", listOf(800, 900, 990, 990)),
            el("@e3", "Slide to pay", listOf(0, 500, 999, 600)),
            el("@e4", "Card", listOf(0, 300, 999, 400)),
        )
        for (k in listOf("Enter", "Control+Enter", "Shift+Return")) {
            assertTrue(k, d.needsCheck(tool, args("""{"action":"key","key":"$k"}""")))
            assertEquals(k, IrrevAction.send, d.classify(tool, args("""{"action":"key","key":"$k"}"""), s)?.action)
        }
        // Space on a button is like a tap; in an input field it is just typing
        assertTrue(d.needsCheck(tool, args("""{"action":"key","key":"Space"}""")))
        assertNull(d.classify(tool, args("""{"action":"key","key":"Space"}"""), s))
        val onButton = snap(el("@e2", "Delete", listOf(800, 900, 990, 990), focused = true))
        assertEquals(IrrevAction.delete, d.classify(tool, args("""{"action":"key","key":"Space"}"""), onButton)?.action)
        // Activation keys (Enter, Space and their forms with modifiers) are judged like tapping the focus: blocked when the focus is on "Delete"; Space in an input field is typing
        for (k in listOf("Shift+Space", "Control+Space", "Control+Enter")) {
            val a = args("""{"action":"key","key":"$k"}""")
            assertTrue(k, d.needsCheck(tool, a))
            assertEquals(k, IrrevAction.delete, d.classify(tool, a, onButton)?.action)
        }
        assertNull(d.classify(tool, args("""{"action":"key","key":"Shift+Space"}"""), s))
        // Moving focus or closing is not judged, even with the focus on "Delete"; arrow keys only matter for selection controls
        for (k in listOf("Tab", "Shift+Tab", "Escape", "ArrowDown", "End")) {
            assertNull(k, d.classify(tool, args("""{"action":"key","key":"$k"}"""), onButton))
        }
        // Keys in an input field are all editing
        for (k in listOf("Tab", "Escape", "Control+A", "ArrowDown", "d", "Backspace", "Delete", "Control+D")) {
            assertNull(k, d.classify(tool, args("""{"action":"key","key":"$k"}"""), s))
        }
        assertFalse(d.needsCheck(tool, args("""{"action":"key","key":"bogus"}""")))
    }

    @Test fun browserInteractSelectionKeysJudgedByTheControl() {
        val tool = "web_interact"
        fun ui(ref: String, role: String, name: String, b: List<Int>, focused: Boolean = false) =
            UiElement(ref, role, name, 0, 0, b, null, true, false, false, focused = focused)
        val list = snap(
            ui("@e1", "listbox", "Actions", listOf(0, 100, 999, 400), focused = true),
            ui("@e2", "option", "Archive", listOf(0, 100, 999, 200)),
            ui("@e3", "option", "Delete", listOf(0, 200, 999, 300)),
        )
        val radios = snap(
            ui("@e1", "radio", "Standard shipping", listOf(0, 100, 500, 200), focused = true),
            ui("@e2", "radio", "Pay now", listOf(500, 100, 999, 200)),
        )
        val city = snap(ui("@e1", "combobox", "City", listOf(0, 100, 999, 200), focused = true), ui("@e2", "button", "Delete", listOf(0, 500, 999, 600)))
        val button = snap(ui("@e1", "button", "Delete", listOf(0, 100, 999, 200), focused = true))
        for (k in listOf("ArrowDown", "ArrowUp", "Home", "End", "PageDown", "d", "Shift+D")) {
            val a = args("""{"action":"key","key":"$k"}""")
            assertEquals(k, IrrevAction.delete, d.classify(tool, a, list)?.action)
            assertEquals(k, IrrevAction.pay, d.classify(tool, a, radios)?.action)
            // The control and the items it can select are harmless
            assertNull(k, d.classify(tool, a, city))
        }
        // A button that is not a selection control is not activated by arrow keys (letters on a button are command keys, see browserInteractCommandKeys)
        for (k in listOf("ArrowDown", "ArrowUp", "Home", "End", "PageDown")) assertNull(k, d.classify(tool, args("""{"action":"key","key":"$k"}"""), button))
        // On a selection control: moving focus and closing are not judged, and a letter with Ctrl is not a jump to the first matching item
        for (k in listOf("Tab", "Escape", "Control+D")) assertNull(k, d.classify(tool, args("""{"action":"key","key":"$k"}"""), list))
    }

    @Test fun browserInteractCommandKeys() {
        val tool = "web_interact"
        fun ui(ref: String, name: String, b: List<Int>, focused: Boolean = false, keys: List<String> = emptyList()) =
            UiElement(ref, "button", name, 0, 0, b, null, true, false, false, focused = focused, keyShortcuts = keys)
        fun hit(k: String, s: ScreenSnapshot) = d.classify(tool, args("""{"action":"key","key":"$k"}"""), s)
        // The focus is on an element: Delete, Backspace, a single letter or digit, and Ctrl/Alt/Meta+letter are all judged like tapping it
        val onTrash = snap(ui("@e1", "Delete", listOf(0, 0, 999, 100), focused = true))
        val onCard = snap(ui("@e1", "Card", listOf(0, 0, 999, 100), focused = true))
        for (k in listOf("Delete", "Backspace", "d", "7", "Shift+D", "Control+D", "Alt+1", "Meta+Shift+K")) {
            assertTrue(k, d.needsCheck(tool, args("""{"action":"key","key":"$k"}""")))
            assertEquals(k, IrrevAction.delete, hit(k, onTrash)?.action)
            assertNull(k, hit(k, onCard))
        }
        // No focused element (the page itself): Delete and Backspace act on the page's selection, always blocked
        val page = snap(ui("@e1", "Card", listOf(0, 0, 999, 100)))
        assertEquals(Irreversible(IrrevAction.delete, "Delete:focus unknown"), hit("Delete", page))
        assertEquals(IrrevAction.delete, hit("Backspace", page)?.action)
        // Other command keys: passed when the page declares nothing
        for (k in listOf("d", "Control+K", "Alt+s")) assertNull(k, hit(k, page))
        // The page declares shortcuts: judged by that control (aria-keyshortcuts, Alt+key from accesskey)
        val declared = snap(
            ui("@e1", "Delete email", listOf(0, 0, 999, 100), keys = listOf("Control+Shift+K", "#")),
            ui("@e2", "Send", listOf(0, 200, 999, 300), keys = listOf("Alt+s")),
            ui("@e3", "Refresh", listOf(0, 400, 999, 500), keys = listOf("r")),
        )
        assertEquals(IrrevAction.delete, hit("Shift+Control+K", declared)?.action)
        assertNull(hit("Control+K", declared))
        assertEquals(IrrevAction.send, hit("Alt+S", declared)?.action)
        assertNull(hit("r", declared))
        // The focus is on a harmless element, but the key pressed is the one the page declared for "Send"
        val focusedElsewhere = snap(ui("@e1", "Card", listOf(0, 0, 999, 100), focused = true), ui("@e2", "Send", listOf(0, 200, 999, 300), keys = listOf("Alt+s")))
        assertEquals(IrrevAction.send, hit("Alt+s", focusedElsewhere)?.action)
    }

    @Test fun browserInteractDragsAndSelects() {
        val tool = "web_interact"
        val s = snap(
            el("@e1", "Message", listOf(0, 100, 999, 200), editable = true, focused = true),
            el("@e2", "Delete", listOf(800, 900, 990, 990)),
            el("@e3", "Slide to pay", listOf(0, 500, 999, 600)),
            el("@e4", "Card", listOf(0, 300, 999, 400)),
        )
        // Dragging to the delete zone and dragging "Slide to pay" count; dragging a card to a blank area does not
        assertEquals(Irreversible(IrrevAction.delete, "drag:Delete"),
            d.classify(tool, args("""{"action":"drag","ref":"@e4","snapshotId":"s1","toRef":"@e2"}"""), s))
        assertEquals(IrrevAction.pay, d.classify(tool, args("""{"action":"drag","ref":"@e3","snapshotId":"s1","toX":990,"toY":550}"""), s)?.action)
        assertEquals(IrrevAction.delete, d.classify(tool, args("""{"action":"drag","x":500,"y":350,"toX":900,"toY":950}"""), s)?.action)
        assertNull(d.classify(tool, args("""{"action":"drag","ref":"@e4","snapshotId":"s1","toX":500,"toY":700}"""), s))
        // Hover is not judged
        assertFalse(d.needsCheck(tool, args("""{"action":"hover","ref":"@e2","snapshotId":"s1"}""")))
        // A dropdown select is judged by the dropdown itself and the chosen option
        val form = snap(el("@e1", "City", listOf(0, 100, 999, 200)), el("@e2", "Submission method", listOf(0, 300, 999, 400)), el("@e3", "Delete", listOf(0, 500, 999, 600)))
        assertTrue(d.needsCheck(tool, args("""{"action":"select","ref":"@e1","snapshotId":"s1","option":"Beijing"}""")))
        assertNull(d.classify(tool, args("""{"action":"select","ref":"@e1","snapshotId":"s1","option":"Beijing"}"""), form))
        assertEquals(Irreversible(IrrevAction.delete, "option:Delete account"),
            d.classify(tool, args("""{"action":"select","ref":"@e1","snapshotId":"s1","option":"Delete account"}"""), form))
        assertEquals(IrrevAction.delete, d.classify(tool, args("""{"action":"select","ref":"@e3","snapshotId":"s1","option":"x"}"""), form)?.action)
    }
}

package com.ganguydhrubo.aira.core.action

import com.ganguydhrubo.aira.core.agent.AgentLoop
import com.ganguydhrubo.aira.core.agent.FakeModel
import com.ganguydhrubo.aira.core.agent.SpeedFlags
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.safety.gate.ConfirmationGate
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.record.RunSink
import com.ganguydhrubo.aira.core.screen.uistate.ActionResult
import com.ganguydhrubo.aira.core.screen.uistate.ScreenPort
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.UiElement
import com.ganguydhrubo.aira.core.screen.uistate.WebInfo
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.ganguydhrubo.aira.core.assembly.toolDispatcher

private fun el(ref: String, role: String, name: String, b: List<Int>, editable: Boolean = false, secret: Boolean = false) =
    UiElement(ref, role, name, 0, 0, b, null, !editable, editable, false, secret = secret)

/** A chat page with [title]: title, input box, "Send", plus an "Uninstall" button, a password field, an ordinary button and a "Delete" row. */
private fun chatPage(title: String = "Alex") = listOf(
    el("@e1", "text", title, listOf(0, 0, 999, 80)),
    el("@e2", "edit", "see you tomorrow", listOf(0, 900, 790, 999), editable = true),
    el("@e3", "button", "Send", listOf(800, 900, 990, 990)),
    el("@e4", "button", "Uninstall", listOf(0, 300, 300, 360)),
    el("@e5", "edit", "", listOf(0, 400, 999, 460), editable = true, secret = true),
    el("@e6", "button", "Emoji", listOf(400, 300, 600, 360)),
    el("@e7", "button", "Delete", listOf(800, 500, 990, 560)),
)

/** A checkout page: shop name, total amount, and "Place order" and "Pay now". */
private val checkoutPage = listOf(
    el("@e1", "text", "Headphone shop", listOf(0, 0, 999, 80)),
    el("@e2", "text", "Order total ¥25", listOf(0, 800, 600, 860)),
    el("@e3", "button", "Place order", listOf(600, 900, 990, 990)),
    el("@e4", "button", "Pay now", listOf(0, 900, 590, 990)),
)

/** An ordinary submit page: the pay is a range of amounts, not money this action has to pay. */
private val applicationPage = listOf(
    el("@e1", "text", "Sample item", listOf(0, 0, 999, 80)),
    el("@e2", "text", "$150-200/day", listOf(0, 200, 999, 260)),
    el("@e3", "button", "Contact now", listOf(600, 900, 990, 990)),
)

/** A donate button is an explicit amount action: it must be blocked whether or not the page has a total. */
private val donationPage = listOf(
    el("@e1", "text", "Charity project", listOf(0, 0, 999, 80)),
    el("@e2", "text", "$150-200", listOf(0, 200, 999, 260)),
    el("@e3", "button", "Donate now", listOf(600, 900, 990, 990)),
)

private class Chat(var app: String = "com.chat", var web: WebInfo? = null, var page: List<UiElement> = chatPage()) : ScreenPort {
    val taps = mutableListOf<String>()
    val typed = mutableListOf<String>()
    var opened = mutableListOf<String>()
    private var reads = 0
    private fun read(id: String) = ScreenSnapshot(id, app, page, 1080, 2400, web = web)
    override suspend fun snapshot(): ScreenSnapshot = read("s${++reads}")
    override suspend fun peek(): ScreenSnapshot = read("p$reads")
    override suspend fun screenshotPng(): ByteArray? = null
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
    override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = true) }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult { typed += text; return ActionResult.Ok(changed = true) }
    override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok()
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
    override suspend fun back() = ActionResult.Ok()
    override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult { opened += packageName; return ActionResult.Ok() }
    override suspend fun waitStable(timeoutMs: Long) = true
    override suspend fun listApps() = listOf("com.chat" to "Chat")
}

private class Events : RunSink {
    val all = mutableListOf<RunEvent>()
    override fun event(e: RunEvent) { all += e }
}

private var seq = 0
private fun call(name: String, args: String = "{}") = Part.ToolCall("m${++seq}", name, args)
private fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
private val OBSERVE get() = tools(call("phone_observe"))
private val FINISH get() = com.ganguydhrubo.aira.core.testing.answerReply("Done")
private fun tap(ref: String) = tools(call("phone_tap", """{"ref":"$ref","snapshotId":"s1"}"""))
private fun type(ref: String, text: String) = tools(call("phone_type_text", """{"text":"$text","ref":"$ref","snapshotId":"s1"}"""))
private val ASK_ORDER get() =
    tools(call("request_confirmation", """{"action":"order","target":"Headphone shop","content":"a pair of headphones","amount":"¥25","app":"com.chat"}"""))
private val GIVE_UP get() = tools(call("end_not_done", """{"message":"Not done"}"""))

private fun FakeModel.result(i: Int): JsonObject =
    Json.parseToJsonElement(requests[i].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().first().content).jsonObject
private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

private class Settable(var auto: Boolean = false) : ApprovalSettings {
    override fun autonomous() = auto
}

/** When asking, only the step that costs money is asked of the user first; the others (send, delete, uninstall, password field, ordinary changes) are done directly. */
@OptIn(ExperimentalCoroutinesApi::class)
class PaymentOnlyAskTest {
    private fun loop(
        m: FakeModel, s: Chat, approvals: ApprovalSettings = Settable(), sink: RunSink = RunSink.NONE, timeout: Long? = null,
        flags: SpeedFlags = SpeedFlags.OFF, self: String? = null,
    ) = AgentLoop(m, toolDispatcher(s), "BASE", sink = sink, confirmations = ConfirmationGate(),
        approvals = approvals, confirmTimeoutMs = timeout, flags = flags, selfPackage = self)

    @Test fun sendsWithoutAskingAndAudits() = runTest {
        val s = Chat(); val sink = Events()
        val m = FakeModel(OBSERVE, tap("@e3"), FINISH)
        loop(m, s, sink = sink).run("t")
        assertEquals(listOf("@e3"), s.taps)
        val audit = sink.all.filterIsInstance<RunEvent.Approval>().single()
        assertEquals(listOf("model", "send", "External", "false", "allowed"),
            listOf(audit.source, audit.action, audit.risk, audit.payment.toString(), audit.decision))
        assertTrue(sink.all.none { it is RunEvent.Confirmation })
    }

    @Test fun deletingUninstallingTypingPasswordsAndPlainTapsAllRunWithoutAsking() = runTest {
        val s = Chat()
        val m = FakeModel(OBSERVE, tap("@e7"), tap("@e4"), type("@e5", "x"), tap("@e6"), FINISH)
        loop(m, s).run("t")
        assertEquals(listOf("@e7", "@e4", "@e6"), s.taps)
        assertEquals(listOf("x"), s.typed)
    }

    @Test fun placingAnOrderAsksFirst() = runTest {
        val s = Chat(page = checkoutPage); val sink = Events()
        val m = FakeModel(OBSERVE, tap("@e3"), GIVE_UP)
        loop(m, s, sink = sink).run("t")
        assertTrue(s.taps.isEmpty())
        val r = m.result(2)
        assertEquals("confirmation_required", r.s("error"))
        assertTrue(r.s("message"), "request_confirmation" in r.s("message"))
        val audit = sink.all.filterIsInstance<RunEvent.Approval>().single()
        assertEquals(listOf("true", "required"), listOf(audit.payment.toString(), audit.decision))
    }

    @Test fun salaryRangeDoesNotCauseAConfirmationLoop() = runTest {
        val s = Chat(page = applicationPage); val sink = Events()
        val m = FakeModel(OBSERVE, tap("@e3"), FINISH)
        loop(m, s, sink = sink).run("t")
        assertEquals(listOf("@e3"), s.taps)
        assertEquals("true", m.result(2).s("ok"))
        assertTrue(sink.all.none { it is RunEvent.Confirmation })
    }

    @Test fun browsingFinancialJobTitlesDoesNotRequirePaymentConfirmation() = runTest {
        for (title in listOf("Cross-border payments product manager", "Payment specialist", "Transfer accountant", "Settlement accountant")) {
            val s = Chat(app = "com.example.jobs", page = applicationPage.map {
                if (it.ref == "@e1") it.copy(name = title, role = "link") else it
            })
            val sink = Events()
            val m = FakeModel(OBSERVE, tap("@e1"), FINISH)
            loop(m, s, sink = sink).run("View job details")
            assertEquals(title, listOf("@e1"), s.taps)
            assertEquals("true", m.result(2).s("ok"))
            assertTrue(sink.all.none { it is RunEvent.Confirmation })
        }
    }

    @Test fun financialJobTitleAndSalaryDoNotTurnContactIntoPayment() = runTest {
        val s = Chat(page = applicationPage.map {
            if (it.ref == "@e1") it.copy(name = "Cross-border payments product manager") else it
        })
        val m = FakeModel(OBSERVE, tap("@e3"), FINISH)
        loop(m, s).run("t")
        assertEquals(listOf("@e3"), s.taps)
        assertEquals("true", m.result(2).s("ok"))
    }

    @Test fun donationStillRequiresUserTakeover() = runTest {
        val s = Chat(page = donationPage)
        val m = FakeModel(OBSERVE, tap("@e3"), GIVE_UP)
        loop(m, s).run("t")
        assertTrue(s.taps.isEmpty())
        assertEquals("confirmation_required", m.result(2).s("error"))
        assertTrue(m.result(2).s("message"), "hand_to_user" in m.result(2).s("message"))
    }

    @Test fun payingIsHandedToTheUser() = runTest {
        val s = Chat(page = checkoutPage)
        val m = FakeModel(OBSERVE, tap("@e4"), GIVE_UP)
        loop(m, s).run("t")
        assertTrue(s.taps.isEmpty())
        val r = m.result(2)
        assertEquals("confirmation_required", r.s("error"))
        assertTrue(r.s("message"), "hand_to_user" in r.s("message"))
    }

    @Test fun anApprovedOrderRunsOnceOnlyAndTheCardHasOneChoice() = runTest {
        val s = Chat(page = checkoutPage)
        val m = FakeModel(OBSERVE, ASK_ORDER, tap("@e3"), tap("@e3"), GIVE_UP)
        val l = loop(m, s)
        val run = async { l.run("t") }
        advanceUntilIdle()
        assertTrue(l.state.value is TaskState.WaitingConfirmation)
        l.answerConfirmation(ConfirmChoice.Once)
        run.await()
        assertEquals(listOf("@e3"), s.taps)
        assertEquals("confirmation_required", m.result(4).s("error"))
    }

    @Test fun confirmationIsOnlyForSpendingMoney() = runTest {
        // An application that cannot state an amount (sending a message) is not handed to the user, and the model is told to just do it
        val s = Chat()
        val send = tools(call("request_confirmation", """{"action":"send","target":"Alex","content":"see you tomorrow","app":"com.chat"}"""))
        val m = FakeModel(OBSERVE, send, tap("@e3"), FINISH)
        val l = loop(m, s)
        l.run("t")
        val r = m.result(2)
        assertEquals("false", r.s("ok"))
        assertTrue(r.toString(), "amount" in r.toString())
        assertEquals(listOf("@e3"), s.taps)
    }

    @Test fun switchingToAutonomousMidRunStopsAskingEvenForPaymentFromTheNextStep() = runTest {
        val s = Chat(page = checkoutPage)
        val approvals = Settable()
        val m = FakeModel(OBSERVE, tap("@e3"), tap("@e3"), FINISH)
        // The first tap on Place order was still in asking mode: blocked; before the model taps again the user switched to autonomous
        val flipping = object : ChatModel by m {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                if (m.requests.size == 2) approvals.auto = true
                return m.complete(system, messages, tools)
            }
        }
        AgentLoop(flipping, toolDispatcher(s), "BASE", confirmations = ConfirmationGate(), approvals = approvals).run("t")
        assertEquals("confirmation_required", m.result(2).s("error"))
        assertEquals(listOf("@e3"), s.taps)
    }

    @Test fun batchStepsSendButStopAtPayment() = runTest {
        val s = Chat()
        val send = tools(call("do_steps", """{"steps":[{"tool":"phone_tap","args":{"ref":"@e3","snapshotId":"s1"}}]}"""))
        loop(FakeModel(OBSERVE, send, FINISH), s, flags = SpeedFlags(batchSteps = true)).run("t")
        assertEquals(listOf("@e3"), s.taps)
        val shop = Chat(page = checkoutPage)
        val order = tools(call("do_steps", """{"steps":[{"tool":"phone_tap","args":{"ref":"@e3","snapshotId":"s1"}}]}"""))
        val m = FakeModel(OBSERVE, order, GIVE_UP)
        loop(m, shop, flags = SpeedFlags(batchSteps = true)).run("t")
        assertTrue(shop.taps.isEmpty())
        assertEquals("confirmation_required", m.result(2).s("error"))
    }

    @Test fun unansweredConfirmationIsDeclinedAfterTheTimeout() = runTest {
        val s = Chat(page = checkoutPage); val sink = Events()
        val m = FakeModel(OBSERVE, ASK_ORDER, GIVE_UP)
        loop(m, s, sink = sink, timeout = 60_000).run("t")
        assertEquals("confirmation_declined", m.result(2).s("error"))
        assertEquals(listOf(null, "timed_out"), sink.all.filterIsInstance<RunEvent.Confirmation>().map { it.decision })
    }

    @Test fun airaNeverOperatesItself() = runTest {
        // The screen is Aira itself: do not tap
        val s = Chat(app = "com.aira")
        val m = FakeModel(OBSERVE, tap("@e6"), GIVE_UP)
        loop(m, s, self = "com.aira").run("t")
        assertTrue(s.taps.isEmpty())
        assertEquals("own_app", m.result(2).s("error"))
        // Opening Aira from another App, or its app-details page: do not do it
        s.app = "com.chat"
        val m2 = FakeModel(OBSERVE, tools(call("phone_launch_app", """{"package":"com.aira"}""")), tools(call("phone_open_link", """{"uri":"package:com.aira"}""")), GIVE_UP)
        loop(m2, s, self = "com.aira").run("t")
        assertTrue(s.opened.isEmpty())
        assertEquals("own_app", m2.result(2).s("error"))
        assertEquals("own_app", m2.result(3).s("error"))
    }
}

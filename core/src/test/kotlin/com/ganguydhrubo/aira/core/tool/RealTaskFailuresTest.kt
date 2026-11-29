package com.ganguydhrubo.aira.core.tool

import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import com.ganguydhrubo.aira.core.cap.web.DownloadInfo
import com.ganguydhrubo.aira.core.cap.web.FakeWebPort
import com.ganguydhrubo.aira.core.cap.web.NavResult
import com.ganguydhrubo.aira.core.cap.web.WebPort
import com.ganguydhrubo.aira.core.safety.gate.IrreversibleDetector
import com.ganguydhrubo.aira.core.safety.gate.classify
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import com.ganguydhrubo.aira.core.screen.uistate.ScreenPort
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** General fixes for several kinds of real-device failures: an unreadable window is not the same as not opened, a web page that will not open is reported as it is, and Enter in a search box does not count as sending. */
class RealTaskFailuresTest {
    private var n = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c${++n}", name, args)
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    /** The App was opened but its window cannot be read (a secure window, a splash screen): the screen read gives only the package name and no elements. */
    private class UnreadableScreen(private val inner: FakeScreen = FakeScreen(), var unreadable: String? = "com.bank") : ScreenPort by inner {
        override suspend fun snapshot() = ScreenSnapshot("p${++reads}", null, emptyList(), 1080, 2400, unreadableApp = unreadable)
        override suspend fun peek() = snapshot()
        var reads = 0
    }

    @Test fun openButUnreadableWindowIsNotNothingOpen() = runTest {
        val d = toolDispatcher(UnreadableScreen())
        val o = d.execute(call("phone_observe")).content
        assertEquals("com.bank", o.s("currentApp"))
        assertEquals("false", o.s("readable"))
        val hint = o.s("hint")
        assertTrue(hint, "do not launch it again" in hint && "hand_to_user" in hint)
        assertFalse("back once" in hint)
        // It reached the foreground after launch but cannot be read: say so as it is, and do not tell anyone to launch again
        val l = d.execute(call("phone_launch_app", """{"package":"com.bank"}""")).content
        assertEquals("true", l.s("ok")); assertEquals("false", l.s("readable"))
        assertTrue(l.s("hint"), "do not launch it again" in l.s("hint"))
        val c = d.execute(call("phone_diagnose")).content
        assertEquals("com.bank", c.s("currentApp"))
        assertTrue(c.s("hint"), "do not launch it again" in c.s("hint"))
    }

    @Test fun nothingLaunchedStillSaysStartWithLaunch() = runTest {
        val empty = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = ScreenSnapshot("p1", null, emptyList(), 1080, 2400, hasWindow = false)
            override suspend fun peek() = snapshot()
        }
        val o = toolDispatcher(empty).execute(call("phone_observe")).content
        assertTrue(o.s("hint"), "phone_launch_app" in o.s("hint"))
        assertFalse("readable" in o)
    }

    @Test fun appThatNeverReachesTheForegroundIsAFailure() = runTest {
        val screen = FakeScreen().apply { result = com.ganguydhrubo.aira.core.screen.uistate.ActionResult.Failed("app_not_in_front", hint = "In the foreground now: com.launcher.") }
        val r = toolDispatcher(screen).execute(call("phone_launch_app", """{"package":"com.x"}""")).content
        assertEquals("false", r.s("ok")); assertEquals("app_not_in_front", r.s("error"))
        assertTrue(r.s("message"), "did not come to the foreground" in r.s("message") && "com.launcher" in r.s("message"))
    }

    private class NavWeb(val inner: FakeWebPort = FakeWebPort(), var shape: (NavResult) -> NavResult) : WebPort by inner {
        override suspend fun navigate(url: String, newTab: Boolean) = shape(inner.navigate(url, newTab))
    }

    @Test fun navigationErrorsAreNotReportedAsSuccess() = runTest {
        val web = NavWeb { it.copy(loaded = false, httpStatus = null, netError = "net::ERR_NAME_NOT_RESOLVED") }
        val r = toolDispatcher(FakeScreen(), web = web).execute(call("web_navigate", """{"url":"https://nope.example.com/"}""")).content
        assertEquals("false", r.s("ok")); assertEquals("navigation_failed", r.s("error"))
        assertEquals("net::ERR_NAME_NOT_RESOLVED", r.s("netError"))
        assertTrue(r.s("message"), "net::ERR_NAME_NOT_RESOLVED" in r.s("message"))
    }

    @Test fun cleartextUpgradeAndDownloadsAreSaid() = runTest {
        val up = NavWeb { it.copy(upgradedFrom = "http://shop.example.com/") }
        val u = toolDispatcher(FakeScreen(), web = up).execute(call("web_navigate", """{"url":"http://shop.example.com/"}""")).content
        assertEquals("true", u.s("ok")); assertEquals("true", u.s("upgradedToHttps")); assertEquals("http://shop.example.com/", u.s("requestedUrl"))
        val dl = NavWeb { it.copy(loaded = false, download = DownloadInfo("/workspace/downloads/a.pdf", 0, "application/pdf", "running", null)) }
        val d = toolDispatcher(FakeScreen(), web = dl).execute(call("web_navigate", """{"url":"https://shop.example.com/a.pdf"}""")).content
        assertEquals("true", d.s("ok")); assertEquals("false", d.s("loaded"))
        val info = d["download"]!!.jsonObject
        assertEquals("/workspace/downloads/a.pdf", info.s("file")); assertEquals("running", info.s("status"))
        assertTrue(d.s("hint"), "downloaded instead of opened" in d.s("hint") && "status=done" in d.s("hint"))
    }

    private fun el(name: String, role: String = "EditText", hint: Boolean = false, placeholder: String? = null, search: Boolean = false) =
        UiElement("@e1", role, name, 540, 50, listOf(0, 0, 999, 100), null, true, true, false, hint = hint, focused = true, placeholder = placeholder, searchField = search)
    private fun snap(vararg e: UiElement) = ScreenSnapshot("p1", "com.app", e.toList(), 1080, 2400)
    private fun args(json: String) = Json.parseToJsonElement(json).jsonObject
    private val enter = args("""{"text":"headphones","pressEnter":true}""")

    @Test fun enterInASearchFieldIsReversibleByElementSemantics() {
        // After typing the name is the text typed: the search box is recognised by the control's own hint text, role or semantics
        assertNull(IrreversibleDetector.classify("phone_type_text", enter, snap(el("headphones", placeholder = "Search products"))))
        assertNull(IrreversibleDetector.classify("phone_type_text", enter, snap(el("headphones", role = "SearchView\$SearchAutoComplete"))))
        assertNull(IrreversibleDetector.classify("web_type_text", enter, snap(el("headphones", role = "searchbox"))))
        assertNull(IrreversibleDetector.classify("web_type_text", enter, snap(el("headphones", role = "textbox", search = true))))
        // Enter in other input boxes still counts as sending as before
        assertEquals(IrrevAction.send, IrreversibleDetector.classify("phone_type_text", enter, snap(el("headphones", placeholder = "Say something")))?.action)
        assertEquals(IrrevAction.send, IrreversibleDetector.classify("phone_type_text", enter, snap(el("Help me search for something")))?.action)
    }

    /** A wrong screen's id and a refused call do not change "the screen last operated": a later confirmation or takeover that names no screen still refers to the original one. */
    @Test fun misaimedCallsDoNotMoveTheRememberedScreen() = runTest {
        val d = toolDispatcher(FakeScreen(), web = FakeWebPort())
        val ex = com.ganguydhrubo.aira.core.action.ActionExecutor(d, com.ganguydhrubo.aira.core.safety.guard.OperationGuards(), null, gate = {},
            recorder = com.ganguydhrubo.aira.core.action.ActionRecorder(com.ganguydhrubo.aira.core.run.record.RunSink.NONE))
        d.execute(call("web_navigate", """{"url":"https://shop.example.com/"}"""))
        val webSid = d.execute(call("web_observe")).content.s("snapshotId")
        d.execute(call("phone_observe"))
        assertEquals("phone", d.surface)
        // Handed to the tool of another screen: refused, no change
        val wrong = ex.run(call("web_tap", """{"ref":"@e1","snapshotId":"${d.execute(call("phone_observe")).content.s("snapshotId")}"}"""), com.ganguydhrubo.aira.core.action.Origin.Model(2))
        assertTrue(wrong.toString(), "wrong_surface" in wrong.toString())
        assertEquals("phone", d.surface)
        assertTrue(webSid.startsWith("w"))
    }
}

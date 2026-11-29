package com.ganguydhrubo.aira.cap.phone.a11y

import com.ganguydhrubo.aira.runAction
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.cap.phone.a11y.DeviceSupport.TEST_PACKAGE
import com.ganguydhrubo.aira.core.cap.phone.sms.SmsLoginMatcher
import com.ganguydhrubo.aira.core.screen.uistate.ActionResult
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.UiElement
import com.ganguydhrubo.aira.core.screen.uistate.Verification
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** On-device test: unimportant nodes can be read, focus changes count as changes, hints are marked, and verification still works after an input control is replaced. */
@RunWith(AndroidJUnit4::class)
class ScreenAccuracyTest {
    private val agent = DeviceSupport.newAgent()
    private val screen get() = agent.screen

    @After
    fun tearDown() = agent.release()

    private suspend fun snapUntil(timeoutMs: Long = 5_000, test: (ScreenSnapshot) -> Boolean): ScreenSnapshot {
        val end = System.currentTimeMillis() + timeoutMs
        var s = screen.snapshot()
        while (!test(s) && System.currentTimeMillis() < end) {
            Thread.sleep(200)
            s = screen.snapshot()
        }
        assertTrue("screen never matched: ${s.packageName} ${s.elements.map { "${it.role}:${it.name}" }}", test(s))
        return s
    }

    private fun ok(r: ActionResult): ActionResult.Ok {
        assertTrue("expected Ok, got $r", r is ActionResult.Ok)
        return r as ActionResult.Ok
    }

    private suspend fun openFields(): ScreenSnapshot {
        DeviceSupport.startTestActivity(agent.display.displayId, FieldsTestActivity::class.java)
        return snapUntil { s -> s.packageName == TEST_PACKAGE && s.elements.any { it.name == "7" } }
    }

    private fun ScreenSnapshot.named(name: String): UiElement = elements.first { it.name == name }

    @Test
    fun smsLoginSnapshotKeepsFullNativeResourceIds() = runBlocking<Unit> {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 30)
        val ordinary = openFields()
        assertEquals("verification_code", ordinary.named("Empty field").resourceId)
        assertEquals(null, ordinary.named("7").resourceId)

        val sms = screen.smsSnapshot(register = true)
        val codeId = "$TEST_PACKAGE:id/verification_code"
        assertEquals(codeId, sms.named("Empty field").resourceId)
        assertEquals("$TEST_PACKAGE:id/send_code", sms.named("7").resourceId)
        assertTrue(SmsLoginMatcher.target(sms, TEST_PACKAGE, codeId))
    }

    @Test
    fun notImportantResultTextIsReadAndItsChangeCounts() = runBlocking<Unit> {
        val s = openFields()
        assertTrue("result text not read: ${s.elements.map { it.name }}", s.elements.any { it.name == "0" })
        val r = ok(screen.tapRef(s.named("7").ref, s.snapshotId))
        assertEquals(true, r.changed)
        snapUntil { snap -> snap.elements.any { it.name == "07" } }
    }

    @Test
    fun focusingAFieldCountsAsChange() = runBlocking<Unit> {
        val s = openFields()
        val r = ok(screen.tapRef(s.named("Empty field").ref, s.snapshotId))
        assertEquals(true, r.changed)
    }

    @Test
    fun hintTextIsMarked() = runBlocking<Unit> {
        val s = openFields()
        val field = s.named("Hot word example")
        assertTrue("$field", field.editable && field.hint)
        assertFalse(s.named("7").hint)
        assertEquals(Verification.MATCH, ok(screen.typeText(field.ref, s.snapshotId, "Coffee")).verification)
        val after = snapUntil { snap -> snap.elements.any { it.name == "Coffee" } }
        assertFalse(after.named("Coffee").hint)
    }

    @Test
    fun readbackFollowsAReplacedInputView() = runBlocking<Unit> {
        val s = openFields()
        val r = ok(screen.typeText(s.named("Swapping field").ref, s.snapshotId, "Weather"))
        assertEquals(Verification.MATCH, r.verification)
    }

    @Test
    fun typingIntoAFakeSearchBarTapsItAndUsesTheFocusedField() = runBlocking<Unit> {
        val s = openFields()
        val fake = s.named("Fake search box")
        assertFalse(fake.editable)
        val r = ok(screen.typeText(fake.ref, s.snapshotId, "Coffee"))
        assertEquals(Verification.MATCH, r.verification)
        assertTrue("${r.hint}", r.hint?.contains("tapped") == true)
        snapUntil { snap -> snap.elements.any { it.editable && it.name == "Coffee" } }
    }

    @Test
    fun typingIntoAButtonDoesNotTapIt() = runBlocking<Unit> {
        val s = openFields()
        assertEquals(
            ActionResult.Failed("not_editable", "If this is a visible input box, give its point instead."),
            screen.typeText(s.named("7").ref, s.snapshotId, "Coffee"),
        )
        // Not pressed down: the result is still 0
        assertTrue(screen.snapshot().elements.any { it.name == "0" })
    }

    /** scroll down must reach content further down: the item that was at the very bottom of the settings home page moves up (or an item that was not there appears). */
    @Test
    fun scrollDownShowsContentFurtherDown() = runBlocking<Unit> {
        ok(screen.openApp(DeviceSupport.SETTINGS, cold = true))
        val before = snapUntil { s -> s.elements.any { it.clickable && it.name.startsWith("WLAN") } }
        val tools = com.ganguydhrubo.aira.core.assembly.toolDispatcher(screen)
        val r = tools.runAction(com.ganguydhrubo.aira.core.model.Part.ToolCall("c1", "phone_scroll", """{"direction":"down"}""")).content
        assertEquals(r.toString(), "true", r["changed"].toString())
        assertEquals(r.toString(), "\"up\"", r["fingerMoved"].toString())
        val after = screen.snapshot()
        val newNames = after.elements.map { it.name }.toSet() - before.elements.map { it.name }.toSet()
        val wlan = after.elements.firstOrNull { it.name.startsWith("WLAN") }
        val wlanBefore = before.elements.first { it.name.startsWith("WLAN") }
        assertTrue("content did not move up: new=$newNames", newNames.isNotEmpty() && (wlan == null || wlan.centerY < wlanBefore.centerY))
    }

    /** The system calculator (found by the AOSP calculator category, skipped if none): after pressing digits the value of the display area can be read. Used only on the virtual display. */
    @Test
    fun calculatorDisplayIsRead() = runBlocking<Unit> {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val pkg = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR)
            .let { ctx.packageManager.resolveActivity(it, 0)?.activityInfo?.packageName }
        assumeTrue("no calculator app", pkg != null)
        ok(screen.openApp(pkg!!, cold = true))
        var s = snapUntil(8_000) { snap -> snap.elements.any { it.clickable && it.name == "1" } }
        // The calculator keeps the last input, so only require that after pressing a display value ending in 123 that was not there before appears
        val before = s.elements.map { it.name }.toSet()
        for (digit in listOf("1", "2", "3")) {
            val key = s.elements.first { it.clickable && it.name == digit }
            val r = ok(screen.tapRef(key.ref, s.snapshotId))
            assertEquals("tap $digit", true, r.changed)
            s = screen.snapshot()
        }
        // The display area may carry thousands separators and the like, so only the digits are compared
        snapUntil { snap -> snap.elements.any { e -> e.name !in before && e.name.filter(Char::isDigit).endsWith("123") } }
    }
}

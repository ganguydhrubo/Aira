package com.ganguydhrubo.aira.core.screen.user

import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.UiElement
import com.ganguydhrubo.aira.core.screen.uistate.VisibleTextLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class UserScreenTest {
    private val zone = ZoneOffset.UTC
    private val at = 1_761_624_120_000L

    @Test fun composeAndParse() {
        val text = UserScreenMessage.compose("s1", " Is item 3 a trap? ")
        assertEquals("[[screen:s1]]\nIs item 3 a trap?", text)
        val p = UserScreenMessage.parse(text)
        assertEquals(listOf("s1"), p.screens)
        assertEquals("Is item 3 a trap?", p.words)
        assertEquals("[[screen:s1]]", UserScreenMessage.compose("s1", ""))
        assertEquals("", UserScreenMessage.parse("[[screen:s1]]").words)
    }

    @Test fun ordinaryTextAndAttachmentsAreNotScreens() {
        val text = "Look at this picture\nAttachment: /workspace/inbox/a.jpg (12 KB)"
        assertFalse(UserScreenMessage.has(text))
        assertEquals(text, UserScreenMessage.parse(text).words)
        // The words written in the middle of a sentence do not count
        assertFalse(UserScreenMessage.has("I typed [[screen:s1]] in the middle"))
    }

    @Test fun saidSentences() {
        val s = UserScreen("s1", at, "com.example.pay", "Pay")
        assertEquals("The user just captured the screen they are looking at (Pay, Oct 28 04:02), with no words.", UserScreenPrompt.said("s1", s, "", zone))
        assertEquals("The user just captured the screen they are looking at (Pay, Oct 28 04:02), with these words: note this", UserScreenPrompt.said("s1", s, "note this", zone))
        assertTrue(UserScreenPrompt.said("s1", s.copy(blocked = true), "", zone).contains("does not allow screenshots"))
        assertTrue(UserScreenPrompt.said("s9", null, "", zone).contains("no longer available"))
    }

    @Test fun earlierLine() {
        val s = UserScreen("s1", at, "com.example.pay", "Pay", lines = listOf(ScreenLine("Payment successful", 500, 200), ScreenLine("¥38.50", 500, 260)))
        assertEquals("(Screen s1 the user sent earlier: Pay, Oct 28 04:02; the screen begins with \"Payment successful ¥38.50\")", UserScreenPrompt.earlier("s1", s, zone))
        assertTrue(UserScreenPrompt.earlier("s1", s.copy(lines = emptyList()), zone).contains("no text was read"))
        assertTrue(UserScreenPrompt.earlier("s1", s.copy(blocked = true), zone).contains("does not allow screenshots"))
        val long = s.copy(lines = listOf(ScreenLine("x".repeat(100), 0, 0)))
        assertEquals(UserScreenPrompt.GIST_CHARS + 1, UserScreenPrompt.gist(long)!!.length)
    }

    @Test fun appFallsBackToPackage() {
        assertEquals("com.example.pay", UserScreen("s", 0, "com.example.pay", null).app)
        assertEquals(UserScreen.UNKNOWN_APP, UserScreen("s", 0, null, null).app)
    }

    @Test fun jsonRoundTrip() {
        val s = UserScreen("s1", at, "com.example.pay", "Pay", blocked = false, lines = listOf(ScreenLine("Payment successful", 500, 200)), fromOcr = true)
        assertEquals(s, UserScreenJson.decode(UserScreenJson.encode(s)))
        assertNull(UserScreenJson.decode("not json"))
    }

    /** Same as the screen read port gives: the center is in pixels (for 1080x2400), bounds already normalised to 0-999; [x]/[y]/[w]/[h] are all given in 0-999. */
    private fun el(name: String, x: Int, y: Int, secret: Boolean = false, w: Int = 100, h: Int = 20) =
        UiElement("r", "TextView", name, Math.round(x * 1079 / 999.0).toInt(), Math.round(y * 2399 / 999.0).toInt(),
            listOf(x - w / 2, y - h / 2, x + w / 2, y + h / 2), null, false, false, false, secret = secret)

    @Test fun linesFromTreeAndOcrTopToBottomLeftToRight() {
        val snap = ScreenSnapshot("u", "com.example.chat", listOf(el("right text", 800, 300), el("left text", 200, 302), el("Password", 500, 500, secret = true)), 1080, 2400)
        val ocr = listOf(
            VisibleTextLine("text in image", listOf(100, 600, 400, 640)),
            VisibleTextLine("12:30", listOf(20, 2, 120, 20)),
        )
        val (lines, fromOcr) = UserScreenText.lines(snap, ocr, top = 30, bottom = 960)
        assertEquals(listOf("left text", "right text", "text in image"), lines.map { it.text })
        // The center point handed to the model is 0-999, not pixels
        assertEquals(200, lines[0].x)
        assertEquals(302, lines[0].y)
        assertTrue(fromOcr)
        val (treeOnly, noOcr) = UserScreenText.lines(snap, null)
        assertEquals(2, treeOnly.size)
        assertFalse(noOcr)
    }

    @Test fun rowThatOnlyJoinsItsChildrenIsLeftOut() {
        // A settings row: the whole row's name is the two inner pieces of text joined, so only the two inner pieces are kept (each with its own position); when the row's name has text of its own it is kept
        val snap = ScreenSnapshot("u", "com.example.settings", listOf(
            el("WLAN Home network", 500, 400, w = 900, h = 60), el("WLAN", 250, 400), el("Home network", 800, 400),
            el("Mobile network", 500, 500, w = 900, h = 60), el("Mobile network", 280, 500),
            el("Bluetooth, on", 500, 600, w = 900, h = 60), el("Bluetooth", 250, 600),
        ), 1080, 2400)
        val (lines, _) = UserScreenText.lines(snap, null)
        assertEquals(listOf("WLAN", "Home network", "Mobile network", "Bluetooth", "Bluetooth, on"), lines.map { it.text })
    }

    @Test fun poorTreeNeedsOcr() {
        assertTrue(UserScreenText.needsOcr(ScreenSnapshot("u", "com.example.chat", emptyList(), 1080, 2400)))
        val rich = (0 until 10).map { el("Row $it", 500, 50 + it * 80) }
        assertFalse(UserScreenText.needsOcr(ScreenSnapshot("u", "com.example.chat", rich, 1080, 2400)))
    }
}

package com.ganguydhrubo.aira.core.screen.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LimitNoticeTest {
    private fun el(name: String, editable: Boolean = false) =
        UiElement("@e1", "text", name, 0, 0, listOf(0, 0, 999, 60), null, false, editable, false)
    private fun screen(vararg names: String, dialog: String? = null) = ScreenSnapshot("s", "www.example.com", names.map { el(it) }, 1080, 2400,
        web = WebInfo("https://www.example.com/", "t", "1", 200, dialog = dialog?.let { PageDialog(PageDialog.ALERT, it) }))

    @Test fun newShortLimitTextsAreFound() {
        val before = screen("Job details", "Contact now")
        for (t in listOf("Daily contact limit reached", "You have reached your daily greeting limit, come back tomorrow", "Too many requests, please try again later", "You have reached the contact limit", "Exceeded the daily application limit",
            "You've reached your daily limit", "Too many requests. Try again tomorrow.")) {
            assertEquals(t, t, LimitNotice.find(before, screen("Job details", "Contact now", t)))
        }
        // The words of a page dialog count too
        assertEquals("Daily limit reached", LimitNotice.find(before, screen("Job details", dialog = "Daily limit reached")))
        // When the screen before the action cannot be read, everything on the screen counts as newly appeared
        assertEquals("Attempt limit reached", LimitNotice.find(null, screen("Attempt limit reached")))
    }

    @Test fun oldLongOrUnrelatedTextsAreNot() {
        val faq = screen("Help centre", "What happens when I have reached the contact limit?")
        assertNull(LimitNotice.find(faq, screen("Help centre", "What happens when I have reached the contact limit?", "Expand")))
        assertNull(LimitNotice.find(null, screen("Sent", "Network error, please try again later", "Continue chat")))
        assertNull(LimitNotice.find(null, screen("Why is there a daily limit on contacts?" + "Details ".repeat(80) + "limit reached")))
        // Text typed in an input field does not count
        assertNull(LimitNotice.find(null, ScreenSnapshot("s", "x", listOf(el("Come back tomorrow", editable = true)), 1080, 2400)))
        assertNull(LimitNotice.find(screen("a"), null))
    }
}

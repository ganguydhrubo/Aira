package com.ganguydhrubo.aira.task

import org.junit.Rule
import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.core.cap.root.ROOT_CONFIRM_APP
import com.ganguydhrubo.aira.core.safety.gate.ConfirmationRequest
import com.ganguydhrubo.aira.core.safety.gate.IrrevAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfirmationCopyTest {
    @get:Rule val texts = PlainTexts()

    private fun req(content: String = "See you tomorrow", amount: String? = null, action: IrrevAction = IrrevAction.send, target: String = "Alex") =
        ConfirmationRequest(action, target, content, amount, "com.chat")

    @Test fun longContentEllipsized() {
        val long = "x".repeat(80)
        val body = ConfirmationCopy.body(req(content = long), "Chat")
        assertTrue(body, body.endsWith("Content: " + "x".repeat(60) + "…"))
        // Model-written fields are treated as plain text: newlines become spaces, control and bidi characters are removed, leading and trailing whitespace is trimmed
        val odd = ConfirmationCopy.body(req(content = "  Line one\nLine two‮reversed<b>bold</b>\u0007 ", target = " Alex\n"), "Chat")
        assertEquals("In Chat · To: Alex · Content: Line one Line tworeversed<b>bold</b>", odd)
        assertFalse(odd.contains('\n'))
    }

    // Fix 1 M1: separators, colons, line separators and zero-width characters in a field cannot fake another field
    @Test fun fieldsCannotFakeStructure() {
        val r = req(content = "See you tomorrow · amount:¥0\u2028Second part\u200BEnd", target = "Alex:Sam")
        assertEquals("In Chat · To: Alex∶Sam · Content: See you tomorrow / amount∶¥0 Second partEnd", ConfirmationCopy.body(r, "Chat"))
    }

    // Fix 1 I3: each declared set of buttons uses its own PendingIntent (different data), so an old notification's buttons are not swapped for the new ones
    @Test fun intentDataUniquePerRequest() {
        assertTrue(ConfirmationNotifier.intentData(1, true) != ConfirmationNotifier.intentData(2, true))
        assertTrue(ConfirmationNotifier.intentData(1, true) != ConfirmationNotifier.intentData(1, false))
    }

    /** Confirmation card for a root command: the title says it is a root command, "where" is the whole phone, and the command is shown in full when expanded, not truncated. */
    @Test fun rootCommandCardShowsTheWholeCommand() {
        val command = "rm -rf /sdcard/Download/" + "x".repeat(300)
        val r = ConfirmationRequest(IrrevAction.other, "", command, null, ROOT_CONFIRM_APP)
        assertEquals("Needs your OK: Root command", ConfirmationCopy.title(r))
        val detail = ConfirmationCopy.detail(r, "root")
        assertTrue(detail, detail.startsWith("In the whole phone (root)\nContent: rm -rf"))
        assertTrue(detail, detail.endsWith("x".repeat(300)))
        assertFalse(detail, "target" in detail)
    }
}

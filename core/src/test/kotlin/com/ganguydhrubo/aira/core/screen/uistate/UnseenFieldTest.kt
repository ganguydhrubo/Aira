package com.ganguydhrubo.aira.core.screen.uistate

import com.ganguydhrubo.aira.core.prompt.Feedback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnseenFieldTest {
    private fun line(text: String, top: Int, left: Int = 100) = VisibleTextLine(text, listOf(left, top, left + 400, top + 40))

    private val chat = listOf(line("Alice", 50), line("See you", 200))

    @Test fun typedTextNewlyOnScreenMatches() {
        val after = chat + line("OK, I'll be there at 7", 850)
        assertEquals(Verification.MATCH, UnseenField.verify("OK,I'll be there at 7", chat, after, changed = true))
        // Different punctuation and spacing still count
        assertEquals(Verification.MATCH, UnseenField.verify("OK I'll  be there at 7.", chat, after, changed = false))
    }

    @Test fun textAlreadyOnScreenMustAppearOnceMore() {
        // "See you" was already in the chat before typing: appearing only that once does not count as typed in
        assertEquals(Verification.UNKNOWN, UnseenField.verify("See you", chat, chat + line("Other", 850), changed = true))
        assertEquals(Verification.MATCH, UnseenField.verify("See you", chat, chat + line("See you", 850), changed = true))
    }

    @Test fun longTextIsCheckedByItsEnds() {
        val typed = "Meet me at the coffee shop downstairs this afternoon"
        // OCR misread one character in the middle and also split it into two lines
        val after = chat + line("Meet me at the coffee shop", 800) + line("d0wnstairs this afternoon", 850)
        assertEquals(Verification.MATCH, UnseenField.verify(typed, chat, after, changed = true))
        assertEquals(Verification.UNKNOWN, UnseenField.verify(typed, chat, chat + line("Meet me at", 800), changed = true))
    }

    @Test fun nothingChangedIsMismatchOnlyWhenBothReadsAgree() {
        assertEquals(Verification.MISMATCH, UnseenField.verify("Hello", chat, chat, changed = false))
        // When no text can be read, do not guess
        assertEquals(Verification.UNKNOWN, UnseenField.verify("Hello", null, chat, changed = false))
        assertEquals(Verification.UNKNOWN, UnseenField.verify("Hello", chat, null, changed = false))
        assertEquals(Verification.UNKNOWN, UnseenField.verify("Hello", chat, chat, changed = true))
        // All emoji and punctuation: no text to compare
        assertEquals(Verification.UNKNOWN, UnseenField.verify("👍!!", chat, chat + line("👍", 850), changed = true))
    }

    @Test fun keyboardLinesAreIgnored() {
        val ime = listOf(0, 600, 999, 999)
        val keyboard = line("Hello", 700)
        assertEquals(chat, UnseenField.outside(chat + keyboard, ime))
        assertEquals(chat + keyboard, UnseenField.outside(chat + keyboard, null))
        // Text in the suggestion strip must not be taken as text in the field
        assertEquals(Verification.UNKNOWN, UnseenField.verify("Hello", chat, UnseenField.outside(chat + keyboard, ime), changed = true))
    }

    @Test fun pastedWithoutKeyboardIsReportedLikeWithIt() {
        val after = chat + line("OK", 850)
        for (keyboardUp in listOf(false, true)) {
            val r = UnseenField.typed("OK", chat, after, changed = true, keyboardUp = keyboardUp) as ActionResult.Ok
            assertEquals(Verification.MATCH, r.verification)
            assertEquals(Feedback["type.unseen_pasted"], r.hint)
        }
        // Changed but this text cannot be found: do not guess, hand it over as is
        val unknown = UnseenField.typed("OK", chat, chat + line("Other", 850), changed = true, keyboardUp = false) as ActionResult.Ok
        assertEquals(Verification.UNKNOWN, unknown.verification)
    }

    @Test fun nothingChangedWithoutKeyboardAsksToTapTheBoxFirst() {
        val r = UnseenField.typed("OK", chat, chat, changed = false, keyboardUp = false) as ActionResult.Failed
        assertEquals("no_focus", r.reason)
        assertEquals(Feedback["type.unseen_not_focused"], r.hint)
        // When the keyboard is up the focus really is on the field: still report it did not go in, and the input tool says so
        val up = UnseenField.typed("OK", chat, chat, changed = false, keyboardUp = true) as ActionResult.Ok
        assertEquals(Verification.MISMATCH, up.verification)
    }

    @Test fun clearingWithoutKeyboardThatChangedNothingAsksToTapFirst() {
        val failed = UnseenField.cleared(ActionResult.Ok(changed = false), keyboardUp = false) as ActionResult.Failed
        assertEquals("no_focus", failed.reason)
        assertEquals(Feedback["clear.unseen_not_focused"], failed.hint)
        for ((changed, keyboardUp) in listOf(true to false, false to true, true to true)) {
            val r = UnseenField.cleared(ActionResult.Ok(changed = changed), keyboardUp) as ActionResult.Ok
            assertEquals(Feedback["clear.unseen_cleared"], r.hint)
        }
        val error = ActionResult.Failed("action_failed")
        assertTrue(UnseenField.cleared(error, keyboardUp = false) === error)
    }

    @Test fun atAPointNothingChangedMeansThePointDidNotTakeTheText() {
        for (keyboardUp in listOf(false, true)) {
            val r = UnseenField.typed("OK", chat, chat, changed = false, keyboardUp = keyboardUp, atPoint = true) as ActionResult.Failed
            assertEquals(UnseenField.POINT_NOT_TYPED, r.reason)
            assertEquals(Feedback["type.point_not_typed"], r.hint)
        }
        val ok = UnseenField.typed("OK", chat, chat + line("OK", 850), changed = true, keyboardUp = false, atPoint = true) as ActionResult.Ok
        assertEquals(Verification.MATCH, ok.verification)
        val cleared = UnseenField.cleared(ActionResult.Ok(changed = false), keyboardUp = true, atPoint = true) as ActionResult.Failed
        assertEquals(UnseenField.POINT_NOT_TYPED, cleared.reason)
        assertEquals(UnseenField.POINT_NOT_TYPED, (UnseenField.tapSwitched("com.example.web") as ActionResult.Failed).reason)
    }
}

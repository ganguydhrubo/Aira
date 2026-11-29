package com.ganguydhrubo.aira.core.screen.uistate

import com.ganguydhrubo.aira.core.prompt.Feedback

/**
 * Typing into an input field that cannot be seen in the tree (the app draws its own UI, there is no input field in the tree, but it may hold focus):
 * the text is pasted through the clipboard, the text in the field cannot be read back, and only the on-screen text (OCR) read before and after typing can be compared.
 * The keyboard is not required to be up: select-all and paste keys are sent to the window holding focus on this screen, and a field holding focus pastes even without the keyboard.
 */
object UnseenField {
    private const val NO_FOCUS = "no_focus"
    /** Typing at a point, and nothing at all changed after pasting: that point is not a field that can be typed into. */
    const val POINT_NOT_TYPED = "point_not_typed"

    /**
     * What to report after pasting. [keyboardUp]: the keyboard was up on this screen before pasting (focus really is on some field).
     * Keyboard not up and the on-screen text not changed at all before and after (MISMATCH): most likely focus is not on a field, so report no_focus, asking the model to tap the field first and not paste blindly again;
     * when the keyboard is up the verification result is handed out as usual (if nothing went in, the input tool reports it).
     * [atPoint]: the model's point was tapped first and then pasted; nothing changing at all means that point did not take the text (whether or not the keyboard came up), so report [POINT_NOT_TYPED], asking the model to find the field again, with no automatic retry.
     */
    fun typed(
        text: String, before: List<VisibleTextLine>?, after: List<VisibleTextLine>?, changed: Boolean, keyboardUp: Boolean, atPoint: Boolean = false,
    ): ActionResult {
        val v = verify(text, before, after, changed)
        if (v == Verification.MISMATCH && atPoint) return ActionResult.Failed(POINT_NOT_TYPED, Feedback["type.point_not_typed"])
        if (v == Verification.MISMATCH && !keyboardUp) return ActionResult.Failed(NO_FOCUS, Feedback["type.unseen_not_focused"])
        return ActionResult.Ok(changed = changed, verification = v, hint = Feedback["type.unseen_pasted"])
    }

    /** What to report after select-all plus the delete key: when the keyboard is not up and the UI did not change at all, the same as [typed], asking the model to tap the field first; otherwise handed out as is, with how to clear attached. [atPoint] is the same as [typed]. */
    fun cleared(r: ActionResult, keyboardUp: Boolean, atPoint: Boolean = false): ActionResult = when {
        r !is ActionResult.Ok -> r
        r.changed == false && atPoint -> ActionResult.Failed(POINT_NOT_TYPED, Feedback["clear.point_not_cleared"])
        r.changed == false && !keyboardUp -> ActionResult.Failed(NO_FOCUS, Feedback["clear.unseen_not_focused"])
        else -> r.copy(hint = Feedback["clear.unseen_cleared"])
    }

    /** Tapping that point switched to [pkg] (hit a link or button): nothing was typed, ask the model to go back and find the field again. */
    fun tapSwitched(pkg: String): ActionResult = ActionResult.Failed(POINT_NOT_TYPED, Feedback.format("type.point_switched", "pkg" to pkg))

    /** When the text to verify (after removing whitespace and punctuation) is longer than this, look only at the first and last [PROBE] characters: OCR often misreads the middle characters of a long sentence. */
    private const val LONG = 16
    private const val PROBE = 6

    /**
     * Verification result: if after typing this text appears one more time on the screen than before typing it is [Verification.MATCH]; if text was read both times, the text is the same, and the UI and picture did not move either it is MISMATCH (did not go in);
     * the rest (text not read in one of the two, changed but this text cannot be found) is UNKNOWN, no guessing. [changed]: the UI or picture changed before and after typing.
     */
    fun verify(typed: String, before: List<VisibleTextLine>?, after: List<VisibleTextLine>?, changed: Boolean): Verification {
        val want = key(typed)
        if (after != null && before != null && want.isNotEmpty()) {
            val probes = if (want.length <= LONG) listOf(want) else listOf(want.take(PROBE), want.takeLast(PROBE))
            val a = joined(after); val b = joined(before)
            if (probes.all { count(a, it) > count(b, it) }) return Verification.MATCH
        }
        if (!changed && after != null && before != null && joined(after) == joined(before)) return Verification.MISMATCH
        return Verification.UNKNOWN
    }

    /** Remove the lines whose center falls inside [box] ([l,t,r,b] in 0-999, e.g. the keyboard window): the text on the keyboard and the suggestions do not count as text in the field. */
    fun outside(lines: List<VisibleTextLine>, box: List<Int>?): List<VisibleTextLine> {
        if (box == null || box.size != 4) return lines
        return lines.filterNot { l ->
            l.bounds.size == 4 && (l.bounds[0] + l.bounds[2]) / 2 in box[0]..box[2] && (l.bounds[1] + l.bounds[3]) / 2 in box[1]..box[3]
        }
    }

    /** Join from top to bottom and left to right; OCR splits one sentence into several lines and also misreads punctuation and spaces, so only letters and digits are compared. */
    private fun joined(lines: List<VisibleTextLine>): String =
        lines.sortedWith(compareBy({ it.bounds.getOrElse(1) { 0 } }, { it.bounds.getOrElse(0) { 0 } })).joinToString("") { key(it.text) }

    private fun key(s: String) = s.lowercase().filter(Char::isLetterOrDigit)

    private fun count(hay: String, needle: String): Int {
        var n = 0; var i = hay.indexOf(needle)
        while (i >= 0) { n++; i = hay.indexOf(needle, i + needle.length) }
        return n
    }
}

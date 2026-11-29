package com.ganguydhrubo.aira.core.cap.web

import com.ganguydhrubo.aira.core.screen.uistate.PageDialog

/** The answer to a page dialog: the browser waits for this before letting the page go on. Each implementation is called only once. */
interface DialogReply {
    /** OK; [text] is used only by an input dialog (prompt). */
    fun accept(text: String?)
    fun dismiss()
}

sealed interface DialogAnswer {
    /** There is no dialog waiting for an answer now. */
    data object NoDialog : DialogAnswer
    /** [textIgnored]: text was given, but this dialog is not an input dialog and the text was not used. */
    data class Answered(val dialog: PageDialog, val accepted: Boolean, val textIgnored: Boolean) : DialogAnswer
}

/**
 * A page dialog on a tab waiting for an answer (alert, confirm, prompt, leave-page confirmation).
 * When a dialog appears it is only recorded, and not tapped on the user's behalf: even if the tab is in the background or the model did not handle it in this step it stays, and the next screen read still sees it, until [answer] or [close].
 * Recording takes no thread: the browser side just stalls this page's script, and the UI thread goes on as usual.
 * A page has only one dialog at a time; if another comes (another frame), the old one is answered with cancel and only the new one is kept. Thread safe.
 */
class PageDialogs {
    private var pending: Pair<PageDialog, DialogReply>? = null

    /** The dialog waiting for an answer now; null if none. */
    val current: PageDialog? @Synchronized get() = pending?.first

    fun open(dialog: PageDialog, reply: DialogReply) {
        val old = synchronized(this) { pending.also { pending = dialog to reply } }
        old?.second?.dismiss()
    }

    /** Answers and clears it; does nothing when there is no dialog waiting for an answer. */
    fun answer(accept: Boolean, text: String?): DialogAnswer {
        val (dialog, reply) = synchronized(this) { pending.also { pending = null } } ?: return DialogAnswer.NoDialog
        val prompt = dialog.kind == PageDialog.PROMPT
        if (!accept) reply.dismiss()
        else reply.accept(if (prompt) text ?: dialog.defaultText.orEmpty() else null)
        return DialogAnswer.Answered(dialog, accept, textIgnored = text != null && (!prompt || !accept))
    }

    /** When the tab closes or the page moves away: answers with cancel, so the page does not stay stalled. */
    fun close() {
        val old = synchronized(this) { pending.also { pending = null } }
        old?.second?.dismiss()
    }
}

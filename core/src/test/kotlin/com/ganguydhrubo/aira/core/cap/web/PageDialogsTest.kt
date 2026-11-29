package com.ganguydhrubo.aira.core.cap.web

import com.ganguydhrubo.aira.core.screen.uistate.PageDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageDialogsTest {
    private class Reply : DialogReply {
        val said = mutableListOf<String>()
        override fun accept(text: String?) { said += "accept:${text ?: "-"}" }
        override fun dismiss() { said += "dismiss" }
    }

    @Test fun dialogStaysPendingUntilAnswered() {
        val d = PageDialogs()
        val r = Reply()
        val confirm = PageDialog(PageDialog.CONFIRM, "Delete this?")
        d.open(confirm, r)
        // With nobody answering it just hangs, and is not confirmed automatically
        assertEquals(confirm, d.current)
        assertTrue(r.said.isEmpty())
        assertEquals(DialogAnswer.Answered(confirm, accepted = true, textIgnored = false), d.answer(true, null))
        assertEquals(listOf("accept:-"), r.said)
        assertNull(d.current)
        assertEquals(DialogAnswer.NoDialog, d.answer(true, null))
        assertEquals("Answered only once", 1, r.said.size)
    }

    @Test fun promptTakesTextOrItsDefault() {
        val d = PageDialogs()
        val r = Reply()
        d.open(PageDialog(PageDialog.PROMPT, "Name", defaultText = "Guest"), r)
        d.answer(true, "Sam")
        d.open(PageDialog(PageDialog.PROMPT, "Name", defaultText = "Guest"), r)
        d.answer(true, null)
        assertEquals(listOf("accept:Sam", "accept:Guest"), r.said)
    }

    @Test fun textOnANonPromptOrADismissIsReportedUnused() {
        val d = PageDialogs()
        val r = Reply()
        d.open(PageDialog(PageDialog.ALERT, "hi"), r)
        assertEquals(true, (d.answer(true, "x") as DialogAnswer.Answered).textIgnored)
        d.open(PageDialog(PageDialog.PROMPT, "Name"), r)
        assertEquals(true, (d.answer(false, "x") as DialogAnswer.Answered).textIgnored)
        assertEquals(listOf("accept:-", "dismiss"), r.said)
    }

    @Test fun aNewerDialogDismissesTheOlderOneAndCloseDismissesWhatIsLeft() {
        val d = PageDialogs()
        val first = Reply(); val second = Reply()
        d.open(PageDialog(PageDialog.CONFIRM, "One"), first)
        d.open(PageDialog(PageDialog.BEFORE_UNLOAD, "Two"), second)
        assertEquals(listOf("dismiss"), first.said)
        assertEquals("Two", d.current?.message)
        d.close()
        assertEquals(listOf("dismiss"), second.said)
        assertNull(d.current)
    }
}

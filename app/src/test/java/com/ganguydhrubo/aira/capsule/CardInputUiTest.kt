package com.ganguydhrubo.aira.capsule

import com.ganguydhrubo.aira.core.screen.user.CapturedScreen
import com.ganguydhrubo.aira.core.screen.user.UserScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The capsule card input box: text not yet sent stays when collapsed, and spoken words are appended after it. */
class CardInputUiTest {
    private val screen = PendingScreen(CapturedScreen(null, UserScreen("", 0L, "com.android.settings", "Settings")), null)

    @Test fun collapsingKeepsTheDraftButClosesTheFieldAndDropsTheScreen() {
        val ui = CardInputUi(open = true, draft = "Help me with this", screen = screen).collapsed()
        assertEquals("Help me with this", ui.draft)
        assertFalse(ui.open)
        assertNull(ui.screen)
    }

    @Test fun spokenTextFollowsTheDraft() {
        assertEquals("Send this text to Alex", CardInputUi(draft = "Send this text").withSpoken("to Alex").draft)
        assertEquals("send it to Tom", CardInputUi(draft = "send it").withSpoken("to Tom").draft)
        assertEquals("send it to Alex", CardInputUi().withSpoken("send it to Alex").draft)
    }

    @Test fun spokenTextKeepsTheAttachedScreen() {
        assertSame(screen, CardInputUi(draft = "", screen = screen).withSpoken("How do I reply to this").screen)
    }
}

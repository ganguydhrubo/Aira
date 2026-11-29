package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.cap.web.KeptPage
import com.ganguydhrubo.aira.i18n.PlainTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** The row under a turn on the chat page for a kept page: still open, closed (with or without a reason), and the wording for the remaining time. */
class KeptPageCopyTest {
    @get:Rule val texts = PlainTexts()

    private val page = KeptPage(1, "c1", "r1", "Play the course", "course.example.com", null, null, 0, 7_200_000)
    private fun ex(runId: String?, kept: String? = null, closed: String? = null) =
        Exchange("Play the course", emptyList(), ExchangeStatus.Done("Done", null), live = false, runId = runId, keptPage = kept, keptPageClosed = closed)

    @Test fun rowFollowsTheLivePageAndTheTurnRecord() {
        assertEquals(KeptRow.Live(page), KeptRow.of(ex("r1", kept = "course.example.com"), page))
        // Just finished, and that turn has not yet read back the kept-page record: still displayed as the page currently kept
        assertEquals(KeptRow.Live(page), KeptRow.of(ex("r1"), page))
        assertEquals(KeptRow.Closed("expired"), KeptRow.of(ex("r1", kept = "course.example.com", closed = "expired"), null))
        // A page kept by another turn is not attached under this turn
        assertEquals(KeptRow.Closed(null), KeptRow.of(ex("r0", kept = "a.example.com"), page))
        assertNull(KeptRow.of(ex("r2"), page))
        assertNull(KeptRow.of(ex(null), null))
    }
}

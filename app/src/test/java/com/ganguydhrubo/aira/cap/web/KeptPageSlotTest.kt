package com.ganguydhrubo.aira.cap.web

import com.ganguydhrubo.aira.core.cap.web.KeptPageClose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure logic of keeping a page: keeping, a newly kept one pushing out the old, automatic close at 2 hours (fake clock), the reasons for the various ways of closing, and noting a line in the source conversation's turn on close. */
class KeptPageSlotTest {
    private var now = 1_000L
    private val released = mutableListOf<String>()
    private val notes = mutableListOf<Triple<String, String?, KeptPageClose>>()
    private val slot = KeptPageSlot<String>({ now }, release = { released += it }, onClosed = { p, r -> notes += Triple(p.conversationId, p.runId, r) })

    private fun keep(handle: String, conversation: String = "c1", run: String = "r1") =
        slot.keep(handle, KeptOrigin(conversation, run, "Open this course and keep it open"), "course.example.com", "https://course.example.com/3", "Lesson 3")

    @Test fun keepsOnePageForTwoHours() {
        val p = keep("tab1")
        assertEquals(p, slot.page.value)
        assertEquals(now + 2 * KeptPageSlot.HOUR_MS, p.closesAt)
        assertEquals("tab1", slot.handle())
        assertEquals(2 * KeptPageSlot.HOUR_MS, slot.remainingMs())
        // Not closed before the time
        now += 2 * KeptPageSlot.HOUR_MS - 1
        assertFalse(slot.expireIfDue())
        assertEquals(1L, slot.remainingMs())
        // Closed automatically at the time, releasing what it holds, and the reason is noted in the source turn
        now += 1
        assertTrue(slot.expireIfDue())
        assertNull(slot.page.value)
        assertNull(slot.handle())
        assertEquals(listOf("tab1"), released)
        assertEquals(listOf(Triple("c1", "r1", KeptPageClose.Expired)), notes)
        assertFalse(slot.expireIfDue())
    }

    @Test fun keepingAnotherPageClosesTheOldOne() {
        val first = keep("tab1", "c1", "r1")
        val second = keep("tab2", "c2", "r2")
        assertTrue(second.id != first.id)
        assertEquals(listOf("tab1"), released)
        assertEquals(listOf(Triple("c1", "r1", KeptPageClose.Replaced)), notes)
        assertEquals("c2", slot.page.value?.conversationId)
        assertEquals("tab2", slot.handle())
    }

    @Test fun closeReasonsAreReportedOnce() {
        for (reason in listOf(KeptPageClose.User, KeptPageClose.Memory, KeptPageClose.Crashed, KeptPageClose.AppExit)) {
            keep("tab-$reason")
            assertTrue(slot.close(reason))
            assertFalse(slot.close(reason))
        }
        assertEquals(listOf(KeptPageClose.User, KeptPageClose.Memory, KeptPageClose.Crashed, KeptPageClose.AppExit), notes.map { it.third })
        assertEquals(4, released.size)
    }

    @Test fun lateCallbackDoesNotCloseALaterPage() {
        val old = keep("tab1")
        keep("tab2")
        // The callback of the old page's crash arrives late: the page kept later is not closed
        assertFalse(slot.closeIf(old.id, KeptPageClose.Crashed))
        assertEquals("tab2", slot.handle())
    }

    @Test fun recordForTheTurnEvenAfterItClosed() {
        assertNull(slot.recordFor("r1"))
        keep("tab1", run = "r1")
        assertEquals("course.example.com" to null, slot.recordFor("r1"))
        assertNull(slot.recordFor("r2"))
        assertNull(slot.recordFor(null))
        // The page crashed before that turn was written into the conversation: it is still remembered that it was kept, and why it was closed
        slot.close(KeptPageClose.Crashed)
        assertEquals("course.example.com" to "crashed", slot.recordFor("r1"))
    }
}

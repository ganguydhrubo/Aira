package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.cap.phone.setup.PhoneSetupPrompt
import com.ganguydhrubo.aira.chat.SharedFile
import com.ganguydhrubo.aira.task.SteerNote
import com.ganguydhrubo.aira.task.SteerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatRowsTest {
    private fun count(
        exchanges: List<Exchange>,
        phoneSetupRow: Int? = null,
        hasBlocked: Boolean = false,
    ) = chatItemCount(exchanges, kept = null, phoneSetupRow, hasBlocked)

    @Test
    fun emptyAndBlockedStatesHaveTheirActualRows() {
        assertEquals(1, count(emptyList()))
        assertEquals(1, count(emptyList(), hasBlocked = true))
        assertEquals(1, count(emptyList(), phoneSetupRow = -1, hasBlocked = true))
    }

    @Test
    fun appendedTurnAdvancesTheTailBeforeLazyListMeasuresIt() {
        val previous = List(30) { Exchange("Question $it", emptyList(), ExchangeStatus.Done("Answer $it", null), live = false) }
        val oldTail = count(previous) - 1
        val sent = previous + Exchange("The turn just sent", emptyList(), ExchangeStatus.Working, live = true)
        // The new turn is three items: the user bubble, the workspace and the status row. This target depends only on the current state, and is independent of how many items the old layout had.
        assertEquals(oldTail + 3, count(sent) - 1)
    }

    @Test
    fun streamingAnswerAndOptionalRowsStayAlignedWithTheDsl() {
        val working = Exchange("Q", emptyList(), ExchangeStatus.Working, live = true, draft = "Answering")
        assertEquals(3, count(listOf(working)))
        val done = working.copy(status = ExchangeStatus.Done("Answer", null), draft = null, runId = "run")
        assertEquals(2, count(listOf(done)))
        assertEquals(3, count(listOf(done), phoneSetupRow = -1))
        assertEquals(4, count(listOf(done), phoneSetupRow = -1, hasBlocked = true))
    }

    @Test
    fun setupLineFollowsTheTurnThatNeededThePhone() {
        val first = Exchange("Open an app", emptyList(), ExchangeStatus.Failed("Phone control was not ready"), live = false, runId = "run-1")
        val second = Exchange("Have a chat", emptyList(), ExchangeStatus.Done("OK", null), live = false, runId = "run-2")
        val both = listOf(first, second)
        // Hung after the turn that triggered it: the first turn gets one more row, and the end gets none
        assertEquals(
            listOf("u0", "r0", "ps0", "u1", "r1"),
            chatItemKeys(both, kept = null, phoneSetupRow = phoneSetupRow(PhoneSetupPrompt.Need("c", "run-1"), "c", both), hasBlocked = false),
        )
        // Does not match a specific turn (the number is not yet synced in): hung at the end as before
        assertEquals(
            listOf("u0", "r0", "u1", "r1", "phone-setup"),
            chatItemKeys(both, kept = null, phoneSetupRow = phoneSetupRow(PhoneSetupPrompt.Need("c", "run-9"), "c", both), hasBlocked = false),
        )
    }

    @Test
    fun setupLineStaysOutOfOtherConversationsAndEmptyLists() {
        val ex = Exchange("Q", emptyList(), ExchangeStatus.Done("A", null), live = false, runId = "run-1")
        val list = listOf(ex)
        // Triggered by another conversation: not shown here
        assertEquals(null, phoneSetupRow(PhoneSetupPrompt.Need("other", "run-1"), "c", list))
        // This conversation, number matches: follows that turn
        assertEquals(0, phoneSetupRow(PhoneSetupPrompt.Need("c", "run-1"), "c", list))
        // This conversation, number does not match or no record was opened: hung at the end
        assertEquals(-1, phoneSetupRow(PhoneSetupPrompt.Need("c", "run-9"), "c", list))
        assertEquals(-1, phoneSetupRow(PhoneSetupPrompt.Need("c", null), "c", list))
        // Not triggered, no turns: not shown
        assertEquals(null, phoneSetupRow(null, "c", list))
        assertEquals(null, phoneSetupRow(PhoneSetupPrompt.Need("c", "run-1"), "c", emptyList()))
    }

    @Test
    fun keysListRowsInTheSameOrderTheDslEmitsThem() {
        val working = Exchange("Q", emptyList(), ExchangeStatus.Working, live = true, draft = "Answering")
        assertEquals(listOf("u0", "d0", "r0"), chatItemKeys(listOf(working), kept = null, phoneSetupRow = null, hasBlocked = false))

        val steer = SteerNote("s1", "Change to a window seat", SteerState.Joined, interrupted = "Interrupted", finished = "Changing")
        val done = Exchange(
            "Buy a ticket", emptyList(), ExchangeStatus.Done("Done", null), live = false, runId = "run",
            steers = listOf(steer),
            files = listOf(SharedFile("a.txt", 1L, "a.txt", "content://a")),
        )
        assertEquals(
            listOf("u0", "m0-s1", "r0", "f0"),
            chatItemKeys(listOf(done), kept = null, phoneSetupRow = null, hasBlocked = false),
        )
    }

    @Test
    fun targetKeysPointAtTheRenderedRow() {
        val steer = SteerNote("s1", "Change to a window seat", SteerState.Joined, interrupted = "Interrupted", finished = "Changing")
        val done = Exchange(
            "Buy a ticket", emptyList(), ExchangeStatus.Done("Done", null), live = false, runId = "run",
            steers = listOf(steer),
            files = listOf(SharedFile("a.txt", 1L, "a.txt", "content://a")),
        )
        val list = listOf(done)
        assertEquals("u0", chatTargetKey(list, ChatTarget.Message(0, null)))
        assertEquals("m0-s1", chatTargetKey(list, ChatTarget.Message(0, 0)))
        assertEquals("u0", chatTargetKey(list, ChatTarget.Reply(0, 0, interrupted = false)))
        assertEquals("u0", chatTargetKey(list, ChatTarget.Reply(0, 0, interrupted = true)))
        assertEquals("f0", chatTargetKey(list, ChatTarget.Files(0)))
        assertEquals("r0", chatTargetKey(list, ChatTarget.Status(0)))
        assertNull(chatTargetKey(list, ChatTarget.Message(1, null)))
    }

    @Test
    fun withdrawnSteerFallsBackToTheTurnStart() {
        val withdrawn = SteerNote("s1", "Withdrawn words", SteerState.Withdrawn)
        val done = Exchange("Q", emptyList(), ExchangeStatus.Done("A", null), live = false, steers = listOf(withdrawn))
        assertEquals("u0", chatTargetKey(listOf(done), ChatTarget.Message(0, 0)))
    }
}

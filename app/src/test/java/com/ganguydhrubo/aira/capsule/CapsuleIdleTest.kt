package com.ganguydhrubo.aira.capsule

import com.ganguydhrubo.aira.chat.CurrentChat
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Which conversation the card continues when the idle icon is opened: the one the user is in inside the app ([CurrentChat]); with no record, the most recent one (a fallback the caller read out);
 * a newly opened conversation with nothing said yet is a new-conversation card. Pure logic, no disk reads.
 */
class CapsuleIdleTest {
    private val recent = CardView.Chat("c-old", title = "Book tickets")

    @Test fun noRecordFallsBackToTheMostRecentConversation() {
        assertEquals(recent, CapsuleIdle.chat(null, recent))
        // No conversation at all: a new-conversation card
        assertEquals(CardView.Chat(null), CapsuleIdle.chat(null, null))
    }

    @Test fun aBrandNewConversationIsAFreshCard() {
        val card = CapsuleIdle.chat(CurrentChat.Fresh, recent)
        assertEquals(CardView.Chat(null, fresh = true), card)
        // No id: when speaking inside the card, the caller opens a new one
        assertEquals(null, card.target)
    }

    @Test fun theConversationOnScreenWins() {
        val asked = mutableListOf<String>()
        val card = CapsuleIdle.chat(CurrentChat.Open("c-new"), recent) { id -> asked += id; "Track a parcel" }
        assertEquals(CardView.Chat("c-new", title = "Track a parcel", current = true), card)
        // Only its title is looked up: the title of the fallback one is not needed
        assertEquals(listOf("c-new"), asked)
        // Remember it as "the one the user is in right now", so the card side does not let an old task take over
        assertEquals(true, card.current)
    }

    /** A conversation with no title (an id already exists, no name made yet) is still continued, only the card shows no title at the top. */
    @Test fun aConversationWithoutATitleIsStillContinued() {
        val card = CapsuleIdle.chat(CurrentChat.Open("c-new"), recent) { null }
        assertEquals(CardView.Chat("c-new", title = null, current = true), card)
        assertEquals("c-new", card.target)
    }
}

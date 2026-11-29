package com.ganguydhrubo.aira.core.frontdesk

import com.ganguydhrubo.aira.core.agent.DeskTurn
import com.ganguydhrubo.aira.core.agent.Turn
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskBackgroundTest {
    private val asked = mutableListOf<String>()
    private val background = deskBackground({ emptyList() }) { q -> asked += q; "- The user does not eat spicy food" }

    // A live call has no per-turn background note: draw once at the start; besides the task board, bring memory retrieved for the last thing the user said in this session
    @Test fun theOpeningCarriesMemoryForTheLatestUserWords() = runBlocking {
        val prior = listOf(
            Turn("Book me a sushi place", "OK", DeskTurn.STATUS),
            Turn("Book a Sichuan restaurant for tomorrow", "OK", DeskTurn.STATUS),
            Turn("", "Booked", DeskTurn.REPORT_STATUS),
        )
        val opening = background.opening(prior)!!
        assertEquals(listOf("Book a Sichuan restaurant for tomorrow"), asked)
        assertTrue(opening, opening.contains(DeskBackground.MEMORY_HEADING))
        assertTrue(opening.contains("- The user does not eat spicy food"))
    }

    @Test fun aNewConversationOpensWithoutMemory() = runBlocking {
        assertNull(background.opening(emptyList()))
        assertTrue(asked.isEmpty())
    }
}

package com.ganguydhrubo.aira.voice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTicketsTest {

    @Test
    fun `a new request voids the old one`() {
        val tickets = PlaybackTickets()
        val first = tickets.begin()
        assertTrue(tickets.owns(first))
        val second = tickets.begin()
        assertFalse(tickets.owns(first))
        assertTrue(tickets.owns(second))
    }

    @Test
    fun `the old request's callback is dropped when file writing completes`() {
        val tickets = PlaybackTickets()
        // The first request starts writing a file (suspended), and the second request comes in right behind it
        val staleWrite = tickets.begin()
        val freshWrite = tickets.begin()
        // The old file write finishes first: its generation is already void and it is not allowed to land as a player
        assertFalse(tickets.owns(staleWrite))
        // The new file write finishes: only it can go on to build a MediaPlayer
        assertTrue(tickets.owns(freshWrite))
    }

    @Test
    fun `the old player's callback is dropped after a deliberate stop`() {
        val tickets = PlaybackTickets()
        val playing = tickets.begin()
        // The user tapped stop; the MediaPlayer whose prepare was still on the way calls back onPrepared only afterwards
        tickets.invalidate()
        assertFalse(tickets.owns(playing))
        // The next playback afterwards gets a brand-new generation and is not affected by this voiding
        val next = tickets.begin()
        assertTrue(tickets.owns(next))
    }

    @Test
    fun `several callbacks within the same generation all count`() {
        val tickets = PlaybackTickets()
        val ticket = tickets.begin()
        assertTrue(tickets.owns(ticket))
        assertTrue(tickets.owns(ticket))
    }
}

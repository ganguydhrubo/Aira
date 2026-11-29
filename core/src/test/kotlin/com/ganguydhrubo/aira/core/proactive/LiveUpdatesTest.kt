package com.ganguydhrubo.aira.core.proactive

import com.ganguydhrubo.aira.core.proactive.LiveUpdates.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveUpdatesTest {
    private val t0 = 1_000_000_000L
    private fun post(key: String, at: Long, text: String, silent: Boolean = true, category: String? = null, pkg: String = "com.maps") =
        NoticeRecord(key, pkg, at, "Title", text, category = category, silent = silent)

    // many apps share one notification key for all their pushes: several unrelated ones arrive within a minute, and the user opens or swipes away each one - it is not one notification being re-sent
    @Test fun notificationsTheUserDealtWithOneByOneAreNotCountedAsOneBeingReposted() {
        val live = LiveUpdates()
        repeat(6) { i ->
            assertEquals(Verdict.Normal, live.observe(post("shared", t0 + i * 10_000L, "Item $i")))
            live.ended("shared")
        }
        // ones not dealt with are counted as before
        val other = LiveUpdates()
        assertEquals(listOf(Verdict.Normal, Verdict.Normal, Verdict.Normal, Verdict.BecameLive),
            (0 until 4).map { i -> other.observe(post("shared", t0 + i * 10_000L, "Item $i")) })
        // the one recognised as a status display is swiped away: the next one on the same key is counted from the start; one that really is being re-sent is recognised again once enough have been counted
        other.ended("shared")
        assertEquals(listOf(Verdict.Normal, Verdict.Normal, Verdict.Normal, Verdict.BecameLive, Verdict.Live),
            (5 until 10).map { i -> other.observe(post("shared", t0 + i * 2_500L + 60_000L, "Turn right in ${i} m")) })
        other.ended("nothing")
    }

    // a navigation announcement seen on a real phone: an ordinary clearable notification, no category, silent, re-sent every two or three seconds, and when the distance changes it is a different text
    @Test fun aSilentNotificationRepostedEveryFewSecondsIsAStatusDisplay() {
        val live = LiveUpdates()
        val verdicts = (0 until 40).map { i -> live.observe(post("nav", t0 + i * 2_500L, "Turn right in ${300 - i * 5} m")) }
        assertEquals(listOf(Verdict.Normal, Verdict.Normal, Verdict.Normal, Verdict.BecameLive), verdicts.take(4))
        assertTrue(verdicts.drop(4).all { it == Verdict.Live })
        // it stopped for less than the quiet period and then continued: still not collected
        assertEquals(Verdict.Live, live.observe(post("nav", t0 + 39 * 2_500L + LiveUpdates.QUIET_MS - 1, "Arriving near the destination")))
        // after a long enough quiet time, whatever comes on this key is collected as usual
        val later = t0 + 40 * 2_500L + 3 * LiveUpdates.QUIET_MS
        assertEquals(Verdict.Normal, live.observe(post("nav", later, "A new one")))
        // other keys are not affected
        assertEquals(Verdict.Normal, live.observe(post("promo", t0 + 10_000L, "Discount coupon credited", pkg = "com.shop")))
    }

    // updates spread far apart do not count: a status change every half minute or every few minutes is a series of separate events
    @Test fun spacedOutUpdatesAreOrdinaryNotifications() {
        val live = LiveUpdates()
        assertTrue((0 until 30).all { live.observe(post("order", t0 + it * 25_000L, "Order status $it")) == Verdict.Normal })
    }

    // a notification that makes a sound has to be much denser to count: the twelfth time within a minute
    @Test fun aNotificationThatAlertsNeedsFarMoreReposts() {
        val live = LiveUpdates()
        val verdicts = (0 until 14).map { live.observe(post("ticker", t0 + it * 4_000L, "Time number $it", silent = false)) }
        assertTrue(verdicts.take(LiveUpdates.LOUD_POSTS - 1).all { it == Verdict.Normal })
        assertEquals(Verdict.BecameLive, verdicts[LiveUpdates.LOUD_POSTS - 1])
        assertEquals(Verdict.Live, verdicts.last())
        // not dense enough does not count (every five seconds is exactly twelve in a minute, at most twelve in the window - slowed here to six seconds)
        val slower = LiveUpdates()
        assertTrue((0 until 60).all { slower.observe(post("x", t0 + it * 6_000L, "Time number $it", silent = false)) == Verdict.Normal })
    }

    // chats are never looked at: a conversation's notification updating with every new line is just how it works (conversation style, message category, or split out by chat-style writing)
    @Test fun conversationsAreNeverTreatedAsStatusDisplays() {
        val styled = { at: Long -> NoticeRecord("c", "com.chat", at, "Group", "A line", listOf(NoticeMessage("Sam", "A line", at)), conversation = true, silent = true) }
        val byCategory = { at: Long -> post("m", at, "Alex: a line", category = "msg") }
        val shaped = { at: Long -> NoticeRecord("q", "com.chat.other", at, "Group", "A line", sender = "Sam", group = true, silent = true) }
        for (make in listOf(styled, byCategory, shaped)) {
            val live = LiveUpdates()
            assertTrue((0 until 50).all { live.observe(make(t0 + it * 1_000L)) == Verdict.Normal })
        }
    }

    // the same posting looked at again (when catching up, what is in the shade is read once more) is not counted one more time
    @Test fun readingTheSamePostAgainDoesNotCount() {
        val live = LiveUpdates()
        repeat(20) { assertEquals(Verdict.Normal, live.observe(post("nav", t0, "Turn right in 300 m"))) }
        assertEquals(Verdict.Normal, live.observe(post("nav", t0 + 1_000L, "Turn right in 290 m")))
    }

    // only the most recently used keys are remembered
    @Test fun onlyTheMostRecentKeysAreRemembered() {
        val live = LiveUpdates(capacity = 2)
        repeat(3) { live.observe(post("a", t0 + it * 1_000L, "a$it")) }
        live.observe(post("b", t0, "b"))
        live.observe(post("c", t0, "c"))
        // a was pushed out: counting starts from the start
        assertEquals(Verdict.Normal, live.observe(post("a", t0 + 3_000L, "a3")))
    }
}

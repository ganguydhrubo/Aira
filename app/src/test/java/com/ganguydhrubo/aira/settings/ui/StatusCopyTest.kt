package com.ganguydhrubo.aira.settings.ui

import org.junit.Rule
import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.core.agent.RunProgress
import com.ganguydhrubo.aira.core.agent.TaskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.ganguydhrubo.aira.settings.AccessibilityState
import com.ganguydhrubo.aira.settings.Problem
import org.junit.Test
import com.ganguydhrubo.aira.chat.ui.ChatViewModel
import com.ganguydhrubo.aira.chat.ui.Exchange
import com.ganguydhrubo.aira.chat.ui.ExchangeStatus
import com.ganguydhrubo.aira.chat.ui.StepRow
import com.ganguydhrubo.aira.chat.ui.liveLine
import com.ganguydhrubo.aira.ui.firstThatStarts

class StatusCopyTest {
    @get:Rule val texts = PlainTexts()

    // When the channel settings page cannot be opened, fall back in turn; stop at the first one that can open
    @Test
    fun firstThatStartsFallsBack() {
        val tried = mutableListOf<String>()
        assertTrue(firstThatStarts(listOf("channel", "app")) { tried += it; it == "app" })
        assertEquals(listOf("channel", "app"), tried)
        tried.clear()
        assertTrue(firstThatStarts(listOf("channel", "app")) { tried += it; true })
        assertEquals(listOf("channel"), tried)
        assertFalse(firstThatStarts(listOf("channel", "app")) { false })
    }

    @Test
    fun unavailableAccessibilityDistinguishesEnabledFromOff() {
        assertEquals("Aira’s accessibility service is off. Turn on Aira under Accessibility in system settings.", StatusCopy.accessibilityUnavailable(enabled = false))
        val enabled = StatusCopy.accessibilityUnavailable(enabled = true)
        assertTrue(enabled.contains("is enabled"))
        assertTrue(enabled.contains("off and on again"))
        assertTrue(enabled.contains("allow restricted settings"))
        assertFalse(enabled.contains("is off"))
    }

    @Test
    fun restrictedAccessibilityPointsToAppInfoInsteadOfOnlyToggling() {
        val p = Problem.Accessibility(AccessibilityState.EnabledNotRunning, restrictedSettings = true)
        assertTrue(StatusCopy.banner(p).detail.contains("Allow restricted settings"))
        val e = StatusCopy.explain(p, "14")
        assertEquals(Fix.OpenAppInfo, e.fix)
        assertTrue(e.body.contains("app info"))
        assertTrue(e.body.contains("Allow restricted settings"))
    }

    @Test
    fun lockedAccessibilityKeepsTheUnlockGuidanceEvenWhenRestricted() {
        val p = Problem.Accessibility(
            AccessibilityState.EnabledNotRunning,
            userLocked = true,
            restrictedSettings = true,
        )
        assertTrue(StatusCopy.banner(p).detail.contains("unlock the phone"))
        val e = StatusCopy.explain(p, "14")
        assertNull(e.fix)
        assertNull(e.action)
        assertTrue(e.body.contains("unlock"))
    }

    @Test
    fun paymentLinesOnePerField() {
        assertEquals("Item: Latte large\nAmount: ¥18\nAddress: Office front desk", StatusCopy.paymentLines("Latte large", "¥18", "Office front desk"))
        assertEquals("Amount: ¥18", StatusCopy.paymentLines(null, "¥18", " "))
        assertNull(StatusCopy.paymentLines(null, null, null))
    }

    // When following a remembered route and doing several steps at once, the card says what is being done
    @Test
    fun replayAndBatchCopy() {
        assertEquals("Replaying a known route (step 2/5)", StatusCopy.progress(RunProgress.Replay(2, 5)))
        assertEquals("Running 3 steps at once", StatusCopy.progress(RunProgress.Batch(3)))
        assertEquals("Collected · 12/36 · 2026-10-31", StatusCopy.progress(RunProgress.Task("Collected", 12, 36, "2026-10-31")))

        val ex = Exchange("Check battery", emptyList(), ExchangeStatus.Working, live = true)
        val replaying = ChatViewModel.reduce(ex, TaskState.Running(0, "Working the usual way", progress = RunProgress.Replay(2, 5)))
        assertEquals("Replaying a known route (step 2/5)", liveLine(replaying))
        val batching = ChatViewModel.reduce(replaying, TaskState.Running(1, "Doing together", "do_steps", RunProgress.Batch(3)))
        assertEquals("Running 3 steps at once", liveLine(batching))
        // The step list only lists what was actually done
        assertEquals(emptyList<StepRow>(), batching.steps)
    }

    @Test
    fun headsUpCopyForEachCombination() {
        val both = Problem.AttentionLowered(attention = true, result = true)
        val b = StatusCopy.banner(both)
        assertEquals("“Needs you” notifications won’t pop up", b.title)
        assertEquals(
            "When you need to take over or approve, these notifications now land quietly in the shade and are easy to miss. The same goes for “Task results”. Tap “Turn on” and turn on “Pop on screen”.\n" +
                "Settings › Apps › Aira › Notifications › Needs you › Pop on screen (some phones call it “Banner” or “Floating notification”)",
            b.detail,
        )
        assertEquals("Turn on", b.link)
        assertEquals(Fix.OpenAttentionChannel, StatusCopy.directFix(both))
        assertEquals(Fix.OpenAttentionChannel, StatusCopy.explain(both, "14").fix)

        val attentionOnly = StatusCopy.banner(Problem.AttentionLowered(true, false))
        assertFalse(attentionOnly.detail.contains("The same goes for"))

        val resultOnly = Problem.AttentionLowered(attention = false, result = true)
        assertEquals("“Task results” notifications won’t pop up", StatusCopy.banner(resultOnly).title)
        assertTrue(StatusCopy.banner(resultOnly).detail.contains("Notifications › Task results › Pop on screen"))
        assertEquals(Fix.OpenResultChannel, StatusCopy.directFix(resultOnly))
        val e = StatusCopy.explain(resultOnly, "14")
        assertEquals("Turn on", e.action)
        assertEquals(Fix.OpenResultChannel, e.fix)
    }
}

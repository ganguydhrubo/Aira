package com.ganguydhrubo.aira.ui

import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.GateReason
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.i18n.PlainTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import com.ganguydhrubo.aira.chat.ui.ScreenRow
import com.ganguydhrubo.aira.chat.ui.ScreensCopy
import com.ganguydhrubo.aira.chat.ui.orderedScreens

/** The order and text of the "Background screens" page (touching neither the UI nor real tasks). */
class ScreensCopyTest {
    @get:Rule val texts = PlainTexts()

    private fun row(displayId: Int, key: String = "k$displayId", foreground: String? = null, web: Boolean = false) =
        ScreenRow(key, "c$displayId", "Do something", displayId, TaskState.Running(0, "Open settings"), foreground, web)

    /** Ones with a screen built come first (by build order); ones with no screen yet (-1) go after, keeping their original order among themselves. */
    @Test fun screensAreOrderedWithUnbuiltOnesLast() {
        val rows = listOf(row(-1, "a"), row(15), row(-1, "b"), row(12))
        assertEquals(listOf("k12", "k15", "a", "b"), orderedScreens(rows).map { it.key })
        assertEquals(emptyList<ScreenRow>(), orderedScreens(emptyList()))
    }

    /** The second line says which App is in use, and does not write screen numbers, pixels, density or other developer things. */
    @Test fun placeSaysWhichAppNotDisplayInternals() {
        assertEquals("Using Notes", ScreensCopy.place(row(12, foreground = "Notes")))
        assertEquals("Using the browser", ScreensCopy.place(row(-1, web = true)))
        assertEquals("Hasn’t opened an app yet", ScreensCopy.place(row(-1)))
        assertEquals("Can’t see which app is open right now", ScreensCopy.place(row(12)))
        listOf(row(12, foreground = "Notes"), row(12), row(-1)).map(ScreensCopy::place).forEach {
            assertFalse(it, it.contains("12") || it.contains("dpi") || it.contains("×"))
        }
    }

    /** Every state has a line; waiting ones, ones that need you to act and ones really working can be told apart. */
    @Test fun everyStateHasALabel() {
        assertEquals("Running", ScreensCopy.state(TaskState.Running(1, "Tapped once")))
        assertEquals("Task done", ScreensCopy.state(TaskState.Succeeded("Done")))
        assertEquals("Task not finished", ScreensCopy.state(TaskState.Failed("Something went wrong", FailKind.Model)))
        assertEquals("Task stopped", ScreensCopy.state(TaskState.Cancelled))
        val needsYou = listOf(
            TaskState.WaitingInput("What is the password"),
            TaskState.WaitingTakeover("payment", "Please pay"),
            TaskState.Held(GateReason("waiting_user", "Pick one in the system chooser", needsYou = true)),
        )
        assertEquals(listOf("Needs you", "Needs you", "Needs you"), needsYou.map(ScreensCopy::state))
        // Ones only waiting on a condition (screen locked, the helper not connected) do not count as "needs you"
        assertEquals("Waiting", ScreensCopy.state(TaskState.Held(GateReason("locked", "Screen locked"))))
        assertEquals("Waiting", ScreensCopy.state(TaskState.Idle))
    }
}

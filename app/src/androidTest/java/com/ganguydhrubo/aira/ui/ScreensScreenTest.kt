package com.ganguydhrubo.aira.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.ganguydhrubo.aira.chat.ui.ScreenRow
import com.ganguydhrubo.aira.chat.ui.ScreensContent
import com.ganguydhrubo.aira.chat.ui.ScreensCopy

/** The "Background screens" page: the empty state, one row per screen, and opening the small preview (only fake data, no real screen is built). */
@RunWith(AndroidJUnit4::class)
class ScreensScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createComposeRule()

    private val calls = mutableListOf<String>()

    private fun show(rows: List<ScreenRow>) = compose.setContent {
        AiraTheme {
            ScreensContent(rows, onBack = { calls += "back" }, onOpenConversation = { calls += "open $it" })
        }
    }

    private fun row(displayId: Int, key: String = "k$displayId") =
        ScreenRow(key, "conv-$key", "Open Settings and look at the battery", displayId, TaskState.Running(1, "Tapped once"), foreground = "Settings")

    @Test fun emptyPageSaysNoTaskIsRunning() {
        show(emptyList())
        compose.onNodeWithText(ScreensCopy.EMPTY).assertIsDisplayed()
    }

    /** One card per task: what it is doing, which app it is using, and its state are all there; tapping that row goes back to the conversation it belongs to. */
    @Test fun oneCardPerTaskOpensItsConversation() {
        show(listOf(row(12), row(-1, "queued")))
        compose.onNodeWithText("Using Settings").assertIsDisplayed()
        compose.onNodeWithText("Hasn’t opened an app yet").assertIsDisplayed()
        compose.onAllNodesWithText("Open Settings and look at the battery").assertCountEquals(2)
        compose.onAllNodesWithText("Running").assertCountEquals(2)
        compose.onNodeWithText("Using Settings").performClick()
        assertEquals(listOf("open conv-k12"), calls)
    }

    /** A screen that is not built yet has no "Show the live screen": there is nothing to see, so no entry that does nothing when tapped is offered. */
    @Test fun aScreenThatIsNotBuiltYetHasNoPreview() {
        show(listOf(row(12), row(-1, "queued")))
        compose.onNodeWithTag("screens-preview-queued").assertDoesNotExist()
        compose.onNodeWithTag("screens-preview-k12").performScrollTo().assertIsDisplayed()
    }

    /** Tap once to expand, tap again to collapse: the wording on the button changes with it. */
    @Test fun previewToggles() {
        show(listOf(row(12)))
        compose.onNodeWithTag("screens-preview-k12").performScrollTo().performClick()
        compose.onNodeWithText(ScreensCopy.HIDE_PREVIEW).assertExists()
        compose.onNodeWithTag("screens-preview-k12").performClick()
        compose.onNodeWithText(ScreensCopy.PREVIEW).assertExists()
        assertEquals(emptyList<String>(), calls)
    }
}

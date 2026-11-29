package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.EnglishUi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.task.QueuedFollowUp
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatFollowUpTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    // Once chat runs in the foreground, extra words are relayed by the foreground, and queued messages no longer carry a "guide" arrow
    @Test fun trayShowsMessagesWithoutAGuideArrow() {
        compose.setContent {
            AiraTheme {
                FollowUpTray(
                    listOf(QueuedFollowUp("a", "c", "Next task"), QueuedFollowUp("b", "c", "Another one after that")),
                    active = true, onEdit = {}, onCancel = {}, onStartNow = {},
                )
            }
        }
        compose.onNodeWithText("Next task").assertIsDisplayed()
        compose.onNodeWithText("Another one after that").assertIsDisplayed()
        compose.onNodeWithTag("follow-up-tray").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithTag("follow-up-steer").fetchSemanticsNodes().size)
    }

    @Test fun longPressingAMessageOpensItsActions() {
        val actions = mutableListOf<String>()
        compose.setContent {
            AiraTheme {
                FollowUpTray(
                    listOf(QueuedFollowUp("a", "c", "Next task")), active = true,
                    onEdit = {}, onCancel = {}, onStartNow = {}, onActions = { actions += "actions:${it.id}" },
                )
            }
        }
        compose.onNodeWithTag("follow-up-bubble").performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(listOf("actions:a"), actions) }
    }

    @Test fun idleTrayStartsTheFirstQueuedTask() {
        val actions = mutableListOf<String>()
        compose.setContent {
            AiraTheme {
                FollowUpTray(
                    listOf(QueuedFollowUp("a", "c", "Next task"), QueuedFollowUp("b", "c", "Another one after that")),
                    active = false, onEdit = {}, onCancel = {}, onStartNow = { actions += "start" },
                )
            }
        }
        compose.onNodeWithText("Queued · 2", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Start now").performClick()
        compose.runOnIdle { assertEquals(listOf("start"), actions) }
    }
}

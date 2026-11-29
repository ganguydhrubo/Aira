package com.ganguydhrubo.aira.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.core.agent.GoalChecklist
import com.ganguydhrubo.aira.core.agent.RunProgress
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.ganguydhrubo.aira.chat.ui.ChatViewModel
import com.ganguydhrubo.aira.chat.ui.Exchange
import com.ganguydhrubo.aira.chat.ui.ExchangeStatus
import com.ganguydhrubo.aira.chat.ui.WorkBlock

@RunWith(AndroidJUnit4::class)
class TaskGoalProgressTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun cardKeepsActionAndExpandsTheLastConfirmedGoals() {
        val items = listOf("Confirm the address", "Verify the shop name", "Give a recommendation")
        fun running(ids: Set<Int>, stale: Boolean, action: String): Exchange {
            val progress = RunProgress.Task("", ids.size, items.size, null, GoalChecklist(items, ids, stale))
            return ChatViewModel.reduce(Exchange("Find a coffee shop", emptyList(), ExchangeStatus.Working, true, "coffee"),
                TaskState.Running(4, action, "phone_observe", progress, narration = action))
        }
        val ex = mutableStateOf(running(setOf(1), false, "Open the shop page"))
        compose.setContent { AiraTheme { WorkBlock(ex.value, emptyList(), true, false) {} } }
        compose.onNodeWithText("Open the shop page").assertIsDisplayed()
        compose.onNodeWithText("Confirmed goals: 1/3").performClick()
        compose.onNodeWithText("✓  Confirm the address").assertIsDisplayed()
        compose.onNodeWithText("○  Verify the shop name").assertIsDisplayed()
        compose.runOnIdle { ex.value = running(setOf(1, 2), true, "Organize five notes") }
        compose.onNodeWithText("Organize five notes").assertIsDisplayed()
        compose.onNodeWithText("Last confirmed: 2/3").assertIsDisplayed()
        compose.onNodeWithText("✓  Verify the shop name").assertIsDisplayed()
        compose.onNodeWithText("○  Give a recommendation").assertIsDisplayed()
        compose.onNodeWithText("Last confirmed: 2/3").performClick()
        compose.onNodeWithText("○  Give a recommendation").assertDoesNotExist()
    }
}

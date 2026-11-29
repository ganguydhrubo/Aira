package com.ganguydhrubo.aira.chat.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.settings.ModelChoice
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The main model chip above the input box: choosing, falling back, and "applies to the next task". */
@RunWith(AndroidJUnit4::class)
class MainModelChipTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()
    @get:Rule val compose = createComposeRule()

    private val model = ModelChoice.Model("cfg-1")
    private val group = ModelChoice.Group("group-1")

    private fun chip(ui: MainModelUi, busy: Boolean = false, onClick: () -> Unit = {}) {
        compose.setContent { AiraTheme { Column { MainModelChip(ui, busy = busy, onClick = onClick) } } }
    }

    @Test fun showsTheChosenModelAndForwardsClicks() {
        var clicked = 0
        chip(MainModelUi(available = true, override = model, label = "DeepSeek V3"), onClick = { clicked++ })
        compose.onNodeWithText("Model: DeepSeek V3").assertIsDisplayed()
        compose.onNodeWithTag("main-model-chip").performClick()
        compose.runOnIdle { assertEquals(1, clicked) }
    }

    @Test fun showsGroupAndFollowingSettings() {
        chip(MainModelUi(available = true, override = group, label = "Primary fallback", group = true))
        compose.onNodeWithText("Group: Primary fallback").assertIsDisplayed()
    }

    @Test fun followingShowsTheSettingsMainModel() {
        chip(MainModelUi(available = true, label = "DeepSeek V3"))
        compose.onNodeWithText("Following · DeepSeek V3").assertIsDisplayed()
    }

    @Test fun unavailableChoiceShowsTheFallbackAndNextTaskNote() {
        chip(MainModelUi(available = true, override = model, label = "DeepSeek V3", fallback = true), busy = true)
        compose.onNodeWithText("Fell back: DeepSeek V3").assertIsDisplayed()
        compose.onNodeWithText("Applies to the next task").assertIsDisplayed()
    }

    @Test fun sheetPicksFollowSettingsAndCloses() {
        var picked: ModelChoice? = model
        var closed = false
        compose.setContent {
            AiraTheme {
                MainModelSheet(MainModelUi(available = true, override = model, label = "DeepSeek V3", globalLabel = "DeepSeek V3"),
                    onPick = { picked = it }, onMore = {}, onDismiss = { closed = true })
            }
        }
        compose.onNodeWithText("Following Settings").performClick()
        compose.runOnIdle {
            assertNull(picked)
            assertTrue(closed)
        }
    }

    @Test fun sheetPicksAGroup() {
        var picked: ModelChoice? = null
        compose.setContent {
            AiraTheme {
                MainModelSheet(MainModelUi(available = true,
                    options = listOf(MainModelOption(group, "Primary fallback", group = true, memberCount = 2))),
                    onPick = { picked = it }, onMore = {}, onDismiss = {})
            }
        }
        compose.onNodeWithText("Primary fallback").performClick()
        compose.runOnIdle { assertEquals(group, picked) }
    }
}

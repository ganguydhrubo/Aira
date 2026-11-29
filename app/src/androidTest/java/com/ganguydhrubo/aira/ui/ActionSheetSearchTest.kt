package com.ganguydhrubo.aira.ui

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.ui.components.ActionSheet
import com.ganguydhrubo.aira.ui.components.SHEET_SEARCH_MIN
import com.ganguydhrubo.aira.ui.components.SheetAction
import com.ganguydhrubo.aira.ui.components.SheetTrailing
import com.ganguydhrubo.aira.ui.theme.AiraIcons
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Action sheet: shows a search box when there are many items, keeps pinned items while filtering; a trailing row button only does its own job and does not select the row or close the sheet. */
@RunWith(AndroidJUnit4::class)
class ActionSheetSearchTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun searchFiltersAndTrailingButtonDoesNotPick() {
        val played = mutableListOf<String>()
        var picked: String? = null
        var dismissed = false
        val voices = (1..SHEET_SEARCH_MIN).map { "voice-$it" } + "alpha"
        compose.setContent {
            AiraTheme {
                if (!dismissed) ActionSheet(
                    "Voice",
                    listOf(SheetAction("Default", searchable = false) { picked = "" }) + voices.map { v ->
                        SheetAction(v, trailing = SheetTrailing(AiraIcons.Sound, "Listen to $v") { played += v }) { picked = v }
                    },
                    searchHint = "Search",
                ) { dismissed = true }
            }
        }
        compose.onNodeWithTag("sheet-search").performTextInput("ALP")
        compose.onNodeWithText("voice-1").assertDoesNotExist()
        compose.onNodeWithText("Default").assertExists()
        compose.onNodeWithContentDescription("Listen to alpha").assertHasClickAction().performClick()
        compose.runOnIdle {
            assertEquals(listOf("alpha"), played)
            assertEquals(null, picked)
            assertTrue(!dismissed)
        }
        compose.onNodeWithText("alpha").performClick()
        compose.runOnIdle {
            assertEquals("alpha", picked)
            assertTrue(dismissed)
        }
    }

    @Test
    fun shortListsHaveNoSearch() {
        compose.setContent {
            AiraTheme { ActionSheet("Engine", listOf(SheetAction("A") {}, SheetAction("B") {}), searchHint = "Search") {} }
        }
        compose.onNodeWithText("A").assertExists()
        compose.onNodeWithTag("sheet-search").assertDoesNotExist()
    }
}

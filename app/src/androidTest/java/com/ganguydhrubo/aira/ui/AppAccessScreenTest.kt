package com.ganguydhrubo.aira.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.EnglishUi
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.ganguydhrubo.aira.settings.ui.AppAccessScreen

@RunWith(AndroidJUnit4::class)
class AppAccessScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()
    @get:Rule val compose = createComposeRule()

    @Test fun appAccessLoadsWithoutModelAndRecommendedCanBeCancelled() {
        compose.setContent { com.ganguydhrubo.aira.ui.theme.AiraTheme { AppAccessScreen(onBack = {}, classifyApps = false) } }
        compose.onNodeWithText("App access").assertIsDisplayed()
        compose.onNodeWithText("Recommended to block", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("Recommended to block: finance apps").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Allow all").performScrollTo().assertIsDisplayed()
    }
}

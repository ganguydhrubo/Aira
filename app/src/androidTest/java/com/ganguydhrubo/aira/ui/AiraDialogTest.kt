package com.ganguydhrubo.aira.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.ui.components.AiraNoticeDialog
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AiraDialogTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()
    @get:Rule val compose = createComposeRule()

    @Test
    fun noticeRendersMarkdownAndKeepsDismissAction() {
        var dismissed by mutableStateOf(false)
        compose.setContent {
            AiraTheme {
                if (!dismissed) AiraNoticeDialog("Finished **tidying**\n\n- First item\n- Second item", onDismiss = { dismissed = true })
            }
        }
        compose.onNodeWithText("Finished tidying").assertIsDisplayed()
        compose.onNodeWithText("First item").assertIsDisplayed()
        compose.onNodeWithText("Second item").assertIsDisplayed()
        compose.onNodeWithText("Finished **tidying**").assertDoesNotExist()
        compose.onNodeWithText("Got it").performClick()
        compose.runOnIdle { assertTrue(dismissed) }
        compose.onNodeWithText("Finished tidying").assertDoesNotExist()
    }
}

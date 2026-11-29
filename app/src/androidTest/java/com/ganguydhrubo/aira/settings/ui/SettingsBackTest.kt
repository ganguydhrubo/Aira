package com.ganguydhrubo.aira.settings.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellStatus
import com.ganguydhrubo.aira.settings.AccessibilityState
import com.ganguydhrubo.aira.settings.KeyCipher
import com.ganguydhrubo.aira.settings.ProviderStore
import com.ganguydhrubo.aira.settings.SystemStatus
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** Back from a settings sub-page: goes back to the level it was entered from, not straight to the settings home. */
@RunWith(AndroidJUnit4::class)
class SettingsBackTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule val tmp = TemporaryFolder()

    private val status = SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true)

    private fun settings() {
        val store = ProviderStore(tmp.root, TrivialCipher())
        compose.setContent {
            SettingsScreen(store, status, androidRelease = "14", onFix = {}, onBack = {}, onOpenModels = {})
        }
    }

    /** Tap a row: a group heading with the same name has no click action, so it is skipped. */
    private fun open(text: String) {
        compose.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
    }

    @Test
    fun pluginBackReturnsToAdvanced() {
        settings()
        open("Advanced")
        open("Plugins")
        compose.onNodeWithText("Install plugin").assertIsDisplayed()

        Espresso.pressBack()
        compose.onNodeWithText("Install plugin").assertDoesNotExist()
        compose.onNodeWithText("Advanced").assertIsDisplayed()
    }

    @Test
    fun checklistsAndWorkflowsBackReturnToRecommendations() {
        settings()
        open("Saved tasks")

        open("Saved checklists")
        Espresso.pressBack()
        compose.onNodeWithText("Multi-step tasks").assertIsDisplayed()

        open("Multi-step tasks")
        Espresso.pressBack()
        compose.onNodeWithText("Saved checklists").assertIsDisplayed()
    }

    private class TrivialCipher : KeyCipher {
        override fun encrypt(plain: ByteArray) = plain
        override fun decrypt(data: ByteArray) = data
    }
}

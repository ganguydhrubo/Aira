package com.ganguydhrubo.aira.mcp.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.core.cap.mcp.McpCatalog
import com.ganguydhrubo.aira.settings.KeyCipher
import com.ganguydhrubo.aira.settings.McpServerStore
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** Back on the MCP servers page: go back one level at a time inside the page, and leave the page only when the service list is reached (before, the system back key quit the whole page directly). */
@RunWith(AndroidJUnit4::class)
class McpServersBackTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun systemBackReturnsOneLevelInsideTheMcpPageThenLeaves() {
        val store = McpServerStore(tmp.root, TrivialCipher(), OkHttpClient(), catalog = McpCatalog.Empty)
        var left = 0
        compose.setContent { McpServersScreen(store, onBack = { left++ }) }

        compose.onNodeWithText("MCP servers").assertIsDisplayed()
        compose.onNodeWithText("Browse service catalog").performClick()
        compose.onNodeWithText("MCP services").assertIsDisplayed()

        Espresso.pressBack()
        compose.onNodeWithText("MCP servers").assertIsDisplayed()
        assertEquals(0, left)

        Espresso.pressBack()
        assertEquals(1, left)
    }

    private class TrivialCipher : KeyCipher {
        override fun encrypt(plain: ByteArray) = plain
        override fun decrypt(data: ByteArray) = data
    }
}

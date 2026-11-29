package com.ganguydhrubo.aira.settings.ui.models

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The key section in provider details: the title, every key, the add row and the footnote all speak according to the number of keys in the pool, and follow the UI language
 * (assertions are written in English).
 */
@RunWith(AndroidJUnit4::class)
class KeyPoolSectionDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()
    @get:Rule val compose = createComposeRule()

    private val removed = mutableListOf<String>()
    private var added = 0

    private fun show(keys: List<String>) {
        compose.setContent {
            AiraTheme {
                KeyPoolSection(keys, showKeys = false, onToggleShow = {}, onRemove = { removed += it }, onAdd = { added++ })
            }
        }
    }

    @Test
    fun withoutKeysTheSectionSaysSoAndOffersToAddOne() {
        show(emptyList())
        compose.onNodeWithText("API Key").assertIsDisplayed()
        compose.onNodeWithText("No key configured").assertIsDisplayed()
        compose.onNodeWithText("Add a key to connect this provider").assertIsDisplayed()
        compose.onNodeWithText("Required").assertIsDisplayed()
        compose.onNodeWithText("Add API Key").assertIsDisplayed()
        compose.onNodeWithText("Paste your key to connect").assertIsDisplayed()
        // With no key configured there is no show/hide toggle and no footnote
        compose.onNodeWithTag("toggle-show-keys").assertDoesNotExist()
        compose.onNodeWithText("Add more keys to enable automatic failover rotation.").assertDoesNotExist()
    }

    @Test
    fun oneKeyIsListedMaskedWithANudgeToAddMore() {
        show(listOf("key-one-0123456789"))
        compose.onNodeWithText("API Key Pool · 1 key").assertIsDisplayed()
        compose.onNodeWithText("Key 1").assertIsDisplayed()
        // The middle is hidden by default; the plain text does not appear
        compose.onNodeWithText("key-one-…6789").assertIsDisplayed()
        compose.onNodeWithText("key-one-0123456789").assertDoesNotExist()
        compose.onNodeWithText("Active").assertIsDisplayed()
        compose.onNodeWithText("Add another key to the rotation pool").assertIsDisplayed()
        compose.onNodeWithText("Add more keys to enable automatic failover rotation.").assertIsDisplayed()
        // With only one key there is no separate remove
        compose.onNodeWithText("Remove").assertDoesNotExist()
    }

    @Test
    fun showKeysToggleRevealsTheKeysInPlain() {
        var showKeys by mutableStateOf(false)
        compose.setContent {
            AiraTheme {
                KeyPoolSection(listOf("key-one-0123456789"), showKeys, onToggleShow = { showKeys = !showKeys }, onRemove = {}, onAdd = {})
            }
        }
        compose.onNodeWithText("Show Keys").assertIsDisplayed()
        compose.onNodeWithTag("toggle-show-keys").performClick()
        compose.onNodeWithText("key-one-0123456789").assertIsDisplayed()
        compose.onNodeWithText("Hide Keys").assertIsDisplayed()
    }

    @Test
    fun severalKeysAreEachRemovableAndTheFooterExplainsRotation() {
        show(listOf("key-one-0123456789", "key-two-0123456789", "key-abc-0123456789"))
        compose.onNodeWithText("API Key Pool · 3 keys · auto-rotating").assertIsDisplayed()
        compose.onNodeWithText("Key 2").assertIsDisplayed()
        compose.onNodeWithText("Keys rotate automatically. Any key that hits a 429 rate-limit or timeout is skipped until it recovers — zero downtime.").assertIsDisplayed()
        compose.onNodeWithTag("remove-key-0").assertIsDisplayed()
        compose.onNodeWithTag("remove-key-2").assertIsDisplayed()
        compose.onNodeWithTag("remove-key-1").performClick()
        assertEquals(listOf("key-two-0123456789"), removed)
        compose.onNodeWithText("Add API Key").performClick()
        assertEquals(1, added)
    }
}

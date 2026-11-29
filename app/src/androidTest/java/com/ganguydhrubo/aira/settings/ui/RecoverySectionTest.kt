package com.ganguydhrubo.aira.settings.ui

import com.ganguydhrubo.aira.EnglishUi
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.core.device.shell.RecoveryCapability
import com.ganguydhrubo.aira.core.device.shell.RecoveryConsent
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Settings > Recovery & repair: a few items show as on by default, toggling takes effect directly, with no confirmation dialog. */
@RunWith(AndroidJUnit4::class)
class RecoverySectionTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createComposeRule()

    private val calls = mutableListOf<Pair<RecoveryCapability, Boolean>>()

    private fun show(consent: RecoveryConsent, notes: Map<RecoveryCapability, String> = emptyMap()) {
        compose.setContent {
            RecoverySection(consent = consent, busy = null, notes = notes, lastRestore = null, onToggle = { c, on -> calls += c to on })
        }
    }

    @Test
    fun untouchedOnesShowOnAndExplanationsAppearOnToggle() {
        show(RecoveryConsent(), notes = mapOf(RecoveryCapability.Accessibility to RecoveryCopy.NEED_SETUP))
        RecoveryCapability.entries.forEach { compose.onNodeWithTag("recovery-${it.name}").assertIsOn() }
        compose.onAllNodesWithText("On by default").assertCountEquals(0)
        compose.onNodeWithText(RecoveryCopy.NEED_SETUP).assertIsDisplayed()

        // The explanation is collapsed by default, and only shows after tapping "Learn what these do".
        compose.onAllNodesWithText(RecoveryCopy.switch(RecoveryCapability.BatteryWhitelist).explain).assertCountEquals(0)
        compose.onNodeWithText(RecoveryCopy.LEARN).performClick()
        compose.onNodeWithText(RecoveryCopy.switch(RecoveryCapability.BatteryWhitelist).explain).assertExists()
    }

    @Test
    fun tappingOnAppliesDirectlyWithoutADialog() {
        show(RecoveryConsent(declined = setOf(RecoveryCapability.BatteryWhitelist)))
        val tag = "recovery-${RecoveryCapability.BatteryWhitelist.name}"
        compose.onNodeWithTag(tag).assertIsOff()
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
        assertEquals(listOf(RecoveryCapability.BatteryWhitelist to true), calls)
        compose.onAllNodesWithText("Cancel").assertCountEquals(0)
    }

    @Test
    fun tappingOffTurnsItOff() {
        show(RecoveryConsent(applied = setOf(RecoveryCapability.Accessibility)))
        compose.onNodeWithTag("recovery-${RecoveryCapability.Accessibility.name}").performClick()
        compose.waitForIdle()
        assertEquals(listOf(RecoveryCapability.Accessibility to false), calls)
    }
}

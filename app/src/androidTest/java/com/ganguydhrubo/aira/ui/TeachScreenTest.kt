package com.ganguydhrubo.aira.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.teach.TeachNotice
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.ganguydhrubo.aira.teach.ui.Summarizing
import com.ganguydhrubo.aira.teach.ui.TeachDonePage
import com.ganguydhrubo.aira.teach.ui.TeachIntroPage
import com.ganguydhrubo.aira.teach.ui.TeachSummaryPage
import com.ganguydhrubo.aira.teach.ui.TeachSummaryView

@RunWith(AndroidJUnit4::class)
class TeachScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun str(id: Int, vararg args: Any): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    private fun view(
        folded: List<String> = listOf("Switched to the Home screen", "Tapped Pinterest"),
        basic: Boolean = false,
    ) = TeachSummaryView(
        display = "Search Pinterest for renovation ideas and save one",
        description = "Use when you say: find renovation ideas and save the first one",
        body = """
            ## Entry
            Launch Pinterest directly.
            ## Steps
            1. Launch Pinterest
            ## Common mistakes
            The save button is at the bottom right of the pin.
            ## Done when (proof)
            Saved appears at the bottom.
            ## When to stop and hand over
            Stop when the login page appears.
        """.trimIndent(),
        folded = folded,
        basic = basic,
    )

    @Test fun summaryShowsTheSkillSectionsAndFoldedNote() {
        compose.setContent { AiraTheme { TeachSummaryPage(view(), {}, {}, {}) } }
        compose.onNodeWithText("Entry").assertIsDisplayed()
        compose.onNodeWithText("Done when", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(str(R.string.teach_folded_n, 2)).assertIsDisplayed()
        compose.onNodeWithTag("teach-accept").assertHasClickAction()
    }

    @Test fun summaryWithoutFoldedStepsHidesTheNote() {
        compose.setContent { AiraTheme { TeachSummaryPage(view(folded = emptyList()), {}, {}, {}) } }
        compose.onNodeWithTag("teach-folded").assertDoesNotExist()
    }

    @Test fun summaryWithoutModelExplainsTheLocalSummary() {
        compose.setContent { AiraTheme { TeachSummaryPage(view(basic = true), {}, {}, {}) } }
        compose.onNodeWithText(str(R.string.teach_basic_note)).assertIsDisplayed()
    }

    @Test fun acceptButtonCallsBack() {
        var accepted = 0
        compose.setContent { AiraTheme { TeachSummaryPage(view(), { accepted++ }, {}, {}) } }
        compose.onNodeWithTag("teach-accept").performClick()
        assertEquals(1, accepted)
    }

    @Test fun introStartCallsBack() {
        val started = mutableListOf<String>()
        compose.setContent { AiraTheme { TeachIntroPage("", { started += it }) } }
        // No goal written: it does not start, and the message is said directly below the box
        compose.onNodeWithTag("teach-start").performClick()
        assertEquals(0, started.size)
        compose.onNodeWithText("Enter a goal first.").assertExists()
        // Start once the goal is written
        compose.onNodeWithTag("teach-goal").performTextInput("Clock in every morning")
        compose.onNodeWithTag("teach-start").performClick()
        assertEquals(listOf("Clock in every morning"), started)
    }

    @Test fun donePageOffersChatAndTeachAgain() {
        compose.setContent {
            AiraTheme { TeachDonePage("Search Pinterest for renovation ideas and save one", "Finds ideas on Pinterest and saves the first one", {}, {}) }
        }
        compose.onNodeWithTag("teach-done").assertIsDisplayed()
        compose.onNodeWithTag("teach-back-chat").assertHasClickAction()
        compose.onNodeWithTag("teach-again").assertHasClickAction()
    }

    /** The summary page when no actions were seen: it says which kind of failure it was, and leaves two ways out, "Organize again" and "Give up". */
    @Test fun failedSummaryExplainsItselfAndOffersRetryAndDiscard() {
        var retried = 0
        var discarded = 0
        compose.setContent {
            AiraTheme {
                Summarizing(failed = true, notice = TeachNotice.NoSteps, onRetry = { retried++ }, onDiscard = { discarded++ })
            }
        }
        compose.onNodeWithText(str(R.string.teach_no_steps_again)).assertIsDisplayed()
        compose.onNodeWithTag("teach-retry").assertHasClickAction().performClick()
        compose.onNodeWithTag("teach-discard").assertHasClickAction().performClick()
        assertEquals(1, retried)
        assertEquals(1, discarded)
    }
}

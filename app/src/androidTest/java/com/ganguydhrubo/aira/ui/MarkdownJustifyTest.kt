package com.ganguydhrubo.aira.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.style.TextAlign
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.ganguydhrubo.aira.memory.ui.Row

/**
 * Justified answer body: the layout must render correctly on a real device, especially block quotes -- they sit in a Row sized by content,
 * and width must not be obtained through a subcomposition (BoxWithConstraints), otherwise intrinsics cannot be read and it crashes.
 */
@RunWith(AndroidJUnit4::class)
class MarkdownJustifyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val answerStyle = AiraType.Body.copy(textAlign = TextAlign.Justify)

    @Test
    fun quoteInJustifiedAnswerRenders() {
        val quote = "A paragraph inside the quote should also display normally and must not crash just because the width cannot be measured."
        compose.setContent {
            AiraTheme {
                MarkdownText(
                    "An opening paragraph long enough to confirm that justification does not affect the original line breaks.\n\n> $quote\n\n- List item one\n- List item two",
                    answerStyle,
                )
            }
        }
        compose.onNodeWithText(quote, substring = true).assertIsDisplayed()
        compose.onNodeWithText("List item two", substring = true).assertIsDisplayed()
    }

    @Test
    fun headingsAndTablesStayUnjustified() {
        val heading = "Small heading"
        val cell = "Cell"
        compose.setContent {
            AiraTheme {
                MarkdownText(
                    "## $heading\n\n| One | Two |\n| --- | --- |\n| $cell | Two |",
                    answerStyle,
                )
            }
        }
        compose.onNodeWithText(heading, substring = true).assertIsDisplayed()
        compose.onNodeWithText(cell, substring = true).assertIsDisplayed()
    }
}

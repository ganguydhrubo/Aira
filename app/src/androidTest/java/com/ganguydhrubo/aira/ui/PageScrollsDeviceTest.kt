package com.ganguydhrubo.aira.ui

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.ui.components.GroupCard
import com.ganguydhrubo.aira.ui.components.ListRow
import com.ganguydhrubo.aira.ui.components.PageScaffold
import com.ganguydhrubo.aira.ui.components.PageScrolls
import com.ganguydhrubo.aira.ui.components.PlainListTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A page switched in one place returns from a sub-page to its original position: the same structure as the settings page, where the side that switches pages holds [PageScrolls] and each page takes its own from it.
 * The rows of the list page all have notes: in the simple list the notes move below the card as footnotes and appear one frame late, so the first frame of the page is shorter, and a carried position near the bottom would be cut short.
 */
@RunWith(AndroidJUnit4::class)
class PageScrollsDeviceTest {
    @get:Rule val compose = createComposeRule()

    private enum class Page { List, Child }

    private var page by mutableStateOf(Page.List)

    @Before fun startOnTheList() {
        page = Page.List
    }

    private fun show(scrolls: @Composable () -> PageScrolls) {
        compose.setContent { Screens(scrolls()) }
    }

    @Composable private fun Screens(scrolls: PageScrolls) {
        PlainListTheme {
            when (page) {
                Page.List -> PageScaffold("List", onBack = {}, scrollState = scrolls.of(Page.List)) {
                    GroupCard {
                        repeat(ROWS) { i ->
                            key(i) { ListRow(null, "Row $i", note = "Note for row $i", onClick = { page = Page.Child }) }
                        }
                    }
                    Text("End of list", Modifier.testTag("end"))
                }
                Page.Child -> PageScaffold("Child page", onBack = { page = Page.List }) {
                    TextButton(onClick = { page = Page.List }) { Text("Back to list") }
                }
            }
        }
    }

    /** The vertical screen coordinate of this row. A row scrolled off screen is clipped and its coordinate is 0, so first confirm it is really on screen, so both sides being 0 does not pass vacuously. */
    private fun topOf(row: String): Float =
        compose.awaitOne(row).fetchSemanticsNode().boundsInRoot.top.also { assertTrue("$row must be on screen", it > 0f) }

    private fun roundTrip(row: String) {
        val before = topOf(row)
        compose.awaitOne(row).performClick()
        compose.awaitOne("Back to list").assertIsDisplayed()
        compose.awaitOne("Back to list").performClick()
        compose.waitForIdle()
        assertEquals(before, topOf(row), 1f)
    }

    // Resting at the very bottom: in the first frame after returning the card footnotes have not appeared yet, the carried position is cut short by the smaller limit, and it must wait for the limit to grow back before putting it back
    @Test fun aPageScrolledToTheBottomComesBackWhereItWas() {
        show { PageScrolls() }
        compose.onNodeWithTag("end").performScrollTo()
        compose.waitForIdle()
        roundTrip("Row ${ROWS - 1}")
    }

    @Test fun aPageScrolledToTheMiddleComesBackWhereItWas() {
        show { PageScrolls() }
        compose.awaitOne("Row ${ROWS / 2}").performScrollTo()
        compose.waitForIdle()
        roundTrip("Row ${ROWS / 2}")
    }

    // After the UI language changes or the process is reclaimed the page is rebuilt: the position is saved through PageScrolls.Saver and picked up again after the rebuild. Resting at the bottom, the first frame of the rebuild is cut short in the same way
    @Test fun positionsComeBackAfterThePageIsRebuilt() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Screens(rememberSaveable(saver = PageScrolls.Saver) { PageScrolls() }) }
        compose.onNodeWithTag("end").performScrollTo()
        compose.waitForIdle()
        val row = "Row ${ROWS - 1}"
        val before = topOf(row)

        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        assertEquals(before, topOf(row), 1f)
    }

    private companion object {
        /** Long enough that on a phone in portrait it scrolls several screens. */
        const val ROWS = 30
    }
}

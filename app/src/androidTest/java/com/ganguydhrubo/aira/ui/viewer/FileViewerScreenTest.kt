package com.ganguydhrubo.aira.ui.viewer

import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.R
import android.content.ClipboardManager
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class FileViewerScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun file(name: String, content: String): Uri =
        Uri.fromFile(File(context.cacheDir, name).apply { writeText(content) })

    private fun show(uri: Uri, name: String) {
        val kind = FileViewer.kindOf(context, uri, name)
        compose.setContent { AiraTheme { FileViewerScreen(uri, name, kind, onBack = {}) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("viewer.loading").fetchSemanticsNodes().isEmpty() }
    }

    private fun openFind(query: String) {
        compose.onNodeWithContentDescription(context.getString(R.string.viewer_find)).performClick()
        compose.onNodeWithTag("viewer-find-input").performTextInput(query)
    }

    private fun waitForCount(count: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("viewer-find-count").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText(count).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun markdownFileIsRendered() {
        show(file("notes.md", "# Weekly report\n\nFinished **three things** this week.\n\n- First item\n- Second item\n"), "notes.md")
        compose.onNodeWithTag("viewer.markdown").assertIsDisplayed()
        compose.onNodeWithText("Weekly report").assertIsDisplayed()
        compose.onNodeWithText("First item").assertIsDisplayed()
        compose.onNodeWithText("notes.md").assertIsDisplayed()
    }

    @Test fun textFileIsShownAsIs() {
        show(file("run.log", "line one\nline two: ok\n"), "run.log")
        compose.onNodeWithTag("viewer.text").assertIsDisplayed()
        compose.onNodeWithText("line two: ok", substring = true).assertIsDisplayed()
    }

    @Test fun unsupportedFileFallsBackToOtherApps() {
        val uri = file("archive.zip", "PK")
        assertNull(FileViewer.kindOf(context, uri, "archive.zip"))
        show(uri, "archive.zip")
        compose.onNodeWithTag("viewer.unsupported").assertIsDisplayed()
        compose.onNodeWithText("Open with another app").assertIsDisplayed()
    }

    @Test fun textCanBeSearched() {
        show(file("run.log", "line one: ok\nline two: ok\n"), "run.log")
        openFind("ok")
        waitForCount("1/2")
        compose.onNodeWithTag("viewer-find-next").performClick()
        waitForCount("2/2")
        compose.onNodeWithTag("viewer-find-next").performClick()
        waitForCount("1/2")
    }

    @Test fun markdownCanBeSearched() {
        show(file("readme.md", "# Notes\n\nKeyword in the body\n\n- Keyword two\n"), "readme.md")
        openFind("Keyword")
        waitForCount("1/2")
    }

    @Test fun searchSaysWhenNothingMatches() {
        show(file("run.log", "line one\n"), "run.log")
        openFind("word that is not found")
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(context.getString(R.string.viewer_find_no_matches)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun copyCopiesTheWholeText() {
        val text = "line one\nline two\n"
        show(file("notes.txt", text), "notes.txt")
        compose.onNodeWithContentDescription(context.getString(R.string.viewer_copy)).performClick()
        // The system does not let the clipboard be read until the test window has focus
        compose.waitUntil(5_000) { compose.activity.hasWindowFocus() }
        compose.runOnIdle {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            assertEquals(text, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        }
    }
}

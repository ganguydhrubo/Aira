package com.ganguydhrubo.aira.about.ui

import com.ganguydhrubo.aira.EnglishUi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.content.ClipboardManager
import com.ganguydhrubo.aira.about.CheckStatus
import com.ganguydhrubo.aira.about.AiraLinks
import com.ganguydhrubo.aira.about.ReleaseInfo
import com.ganguydhrubo.aira.about.UpdateState
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellStatus
import com.ganguydhrubo.aira.settings.AccessibilityState
import com.ganguydhrubo.aira.settings.Prerequisites
import com.ganguydhrubo.aira.settings.SystemStatus
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.ganguydhrubo.aira.chat.ui.ChatDrawer
import com.ganguydhrubo.aira.chat.ui.DrawerSections
import com.ganguydhrubo.aira.settings.ui.SettingsContent
import com.ganguydhrubo.aira.ui.awaitOne

@RunWith(AndroidJUnit4::class)
class AboutScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createComposeRule()

    private val r020 = ReleaseInfo(
        "0.2.0", "Aira 0.2.0", "### Added\n- Attachment panel", "2026-11-05",
        "https://github.com/ganguydhrubo/Aira/releases/tag/v0.2.0", "https://github.com/x/aira-0.2.0.apk",
    )

    private class Calls {
        val urls = mutableListOf<String>()
        var checks = 0
        var saves = 0
        var licenses = 0
    }

    private val sampleDiagnostics = "Aira diagnostics\n\n[App]\nversion: 0.1.0 (build abc1234)\n"

    private fun about(update: UpdateState = UpdateState()): Calls {
        val calls = Calls()
        compose.setContent {
            AiraTheme {
                AboutScreen(
                    versionName = "0.1.0", build = "abc1234", beta = true, update = update, issueUrl = "issue://prefilled",
                    onCheck = { calls.checks++ }, onOpenUrl = { calls.urls += it },
                    onSaveQr = { calls.saves++; true }, onOpenLicense = { calls.licenses++ }, onBack = {},
                    diagnostics = { sampleDiagnostics },
                )
            }
        }
        return calls
    }

    private fun scrollTo(text: String) {
        compose.awaitOne(text).performScrollTo()
        compose.waitForIdle()
    }

    @Test
    fun showsHeroRowsNoteAndFooter() {
        about()
        compose.onNodeWithText("Aira").assertIsDisplayed()
        compose.onNodeWithText(AboutCopy.TAGLINE).assertIsDisplayed()
        compose.onNodeWithText("Version 0.1.0").assertIsDisplayed()
        compose.onNodeWithText("Beta").assertIsDisplayed()
        compose.onNodeWithText("· Build abc1234").assertIsDisplayed()
        for (t in listOf("Check for updates", "Release notes", "Contact the author", "Send feedback", "Source code", "Guide & how to contribute", AboutCopy.DATA_NOTE, AboutCopy.AUTHOR)) {
            scrollTo(t)
            compose.onNodeWithText(t).assertIsDisplayed()
        }
        // The license is only in the footer, no longer a separate row
        compose.onAllNodesWithText("Apache-2.0 license").assertCountEquals(0)
    }

    @Test
    fun externalRowsOpenLinks() {
        val calls = about()
        for (t in listOf("Source code", "Guide & how to contribute")) {
            scrollTo(t)
            compose.onNodeWithText(t).performClick()
        }
        assertEquals(listOf(AiraLinks.REPO, AiraLinks.README), calls.urls)
    }

    @Test
    fun footerOpensLicense() {
        val calls = about()
        compose.onNodeWithTag("about-license").performScrollTo().performClick()
        assertEquals(1, calls.licenses)
    }

    @Test
    fun feedbackSheetHasGitHubAndDiagnostics() {
        val calls = about()
        compose.onNodeWithText("Send feedback").performClick()
        compose.awaitOne(AboutCopy.FEEDBACK_SHEET_SUB)
        compose.onAllNodesWithTag("feedback-option").assertCountEquals(2)
        compose.onNodeWithText("Copy diagnostics").assertIsDisplayed()
        compose.onNodeWithText(AboutCopy.FEEDBACK_GITHUB).performClick()
        compose.waitForIdle()
        assertEquals(listOf("issue://prefilled"), calls.urls)
    }

    /** "Copy diagnostics" first opens a preview: the whole text is visible, and only tapping "Copy" puts it on the clipboard. */
    @Test
    fun feedbackDiagnosticsPreviewsThenCopies() {
        about()
        compose.onNodeWithText("Send feedback").performClick()
        compose.awaitOne("Copy diagnostics").performClick()
        compose.awaitOne("Contains no API keys, chat content or screen content")
        compose.waitUntil(5_000) { compose.onAllNodesWithText(sampleDiagnostics).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("diagnostics-text").assertIsDisplayed()
        compose.onNodeWithTag("diagnostics-share").assertExists()
        compose.onNodeWithTag("diagnostics-copy").performClick()
        compose.waitForIdle()
        var clip: String? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val cm = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(ClipboardManager::class.java)
            clip = cm.primaryClip?.getItemAt(0)?.text?.toString()
        }
        assertEquals(sampleDiagnostics, clip)
    }

    /** Contact-author sheet: the author's QR code, the hint and the save button are all there, and tapping save triggers the callback once. */
    @Test
    fun groupRowOpensGroupSheet() {
        val calls = about()
        scrollTo("Contact the author")
        compose.onNodeWithText("Contact the author").performClick()
        compose.awaitOne(AboutCopy.GROUP_SHEET_SUB).assertIsDisplayed()
        compose.onNodeWithTag("repo-qr").assertExists()
        compose.onNodeWithText(AboutCopy.GROUP_HINT).assertExists()
        compose.onNodeWithText(AboutCopy.SAVE_QR).performClick()
        compose.waitForIdle()
        assertEquals(1, calls.saves)
    }

    @Test
    fun checkRowStartsCheckWhenNoUpdate() {
        val calls = about(UpdateState(latest = r020.copy(version = "0.1.0")))
        compose.onNodeWithText(AboutCopy.UP_TO_DATE).assertIsDisplayed()
        compose.onNodeWithText("Check for updates").performClick()
        assertEquals(1, calls.checks)
        compose.onAllNodesWithTag("update-dot", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun checkingShowsSpinner() {
        about(UpdateState(status = CheckStatus.Checking))
        compose.onNodeWithTag("update-spinner").assertExists()
    }

    @Test
    fun offlineShowsReason() {
        about(UpdateState(status = CheckStatus.Failed))
        compose.onNodeWithText(AboutCopy.OFFLINE).assertIsDisplayed()
    }

    @Test
    fun updateRowOpensUpdateSheet() {
        val calls = about(UpdateState(latest = r020, update = r020, status = CheckStatus.Done))
        compose.onNodeWithText("0.2.0 available").assertIsDisplayed()
        compose.onNodeWithTag("update-dot", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Check for updates").performClick()
        compose.awaitOne("New version 0.2.0")
        compose.onNodeWithText("Current 0.1.0 Beta · released 2026-11-05").assertExists()
        compose.onNodeWithText("Later").assertExists()
        compose.onNodeWithText("Download update").assertExists()
        compose.waitForIdle()
        assertEquals(0, calls.checks)
        assertTrue(calls.urls.isEmpty())
    }

    @Test
    fun updateWithoutApkStillOpensReleasePage() {
        val r = r020.copy(apkUrl = null)
        val calls = about(UpdateState(latest = r, update = r))
        compose.onNodeWithText("Check for updates").performClick()
        compose.awaitOne("Download from GitHub").performClick()
        assertEquals(listOf(r.pageUrl), calls.urls)
    }

    @Test
    fun downloadedUpdateOffersInstallAndDelete() {
        var installs = 0
        var deletes = 0
        compose.setContent {
            AiraTheme {
                androidx.compose.foundation.layout.Column {
                    UpdateDownloadActions(com.ganguydhrubo.aira.about.ApkDownloadState(com.ganguydhrubo.aira.about.DownloadPhase.Ready),
                        false, null, {}, { installs++ }, { deletes++ })
                }
            }
        }
        compose.onNodeWithText("Install update").performClick()
        compose.onNodeWithText("Delete download").performClick()
        assertEquals(1, installs)
        assertEquals(1, deletes)
    }

    @Test
    fun downloadingShowsProgressAndCanBeCancelled() {
        var deletes = 0
        compose.setContent {
            AiraTheme {
                androidx.compose.foundation.layout.Column {
                    UpdateDownloadActions(com.ganguydhrubo.aira.about.ApkDownloadState(com.ganguydhrubo.aira.about.DownloadPhase.Downloading, 50, 100),
                        false, null, {}, {}, { deletes++ })
                }
            }
        }
        compose.onNodeWithText("Downloading 50%").assertIsNotEnabled()
        compose.onNodeWithText("Delete download").performClick()
        assertEquals(1, deletes)
    }

    @Test
    fun failedDownloadCanBeRetried() {
        var retries = 0
        compose.setContent {
            AiraTheme {
                androidx.compose.foundation.layout.Column {
                    UpdateDownloadActions(com.ganguydhrubo.aira.about.ApkDownloadState(com.ganguydhrubo.aira.about.DownloadPhase.Failed),
                        false, null, { retries++ }, {}, {})
                }
            }
        }
        compose.onNodeWithText("Download again").performClick()
        assertEquals(1, retries)
    }

    @Test
    fun changelogSheetShowsLatestNotes() {
        val calls = about(UpdateState(latest = r020))
        compose.onNodeWithText("Release notes").performClick()
        compose.awaitOne(AboutCopy.CHANGELOG_ALL)
        compose.onNodeWithText("0.2.0 · 2026-11-05").assertExists()
        compose.onNodeWithText(AboutCopy.CHANGELOG_ALL).performClick()
        compose.waitForIdle()
        assertEquals(listOf(AiraLinks.RELEASES), calls.urls)
    }

    /** The bottom row of the side bar: Settings on the left; only when there is a new version does "Update" appear on the right with a red dot (the dot at the far right), and tapping it goes to "About Aira". */
    @Test
    fun drawerFooterShowsUpdateOnlyWhenAvailable() {
        val calls = mutableListOf<String>()
        compose.setContent {
            AiraTheme {
                ChatDrawer(
                    Prerequisites.Check(emptyList()), DrawerSections(emptyList(), emptyList()), canSwitch = true,
                    onNew = {},
                    onSettings = { calls += "settings" }, onOpen = {},
                    onAbout = { calls += "about" }, aboutDot = true,
                )
            }
        }
        compose.onNodeWithText("Settings").assertIsDisplayed()
        compose.onNodeWithText("Update").assertIsDisplayed()
        compose.onNodeWithTag("update-dot", useUnmergedTree = true).assertExists()
        val footer = compose.onNodeWithTag("drawer-footer").getUnclippedBoundsInRoot()
        // Measure the text itself (the unmerged tree): the merged clickable row node is wider than the text, so measuring it cannot tell the left half from the right
        val settings = compose.onNodeWithText("Settings", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val update = compose.onNodeWithText("Update", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val dot = compose.onNodeWithTag("update-dot", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val mid = (footer.left + footer.right) / 2
        assertTrue(settings.right < mid)
        assertTrue(update.left > mid)
        // The Update item hugs the right edge: the red dot is separated from the row's right edge by only two layers of padding (row 12dp + item 12dp)
        assertTrue(footer.right - dot.right <= 25.dp)
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Update").performClick()
        assertEquals(listOf("settings", "about"), calls)
    }

    @Test
    fun drawerFooterNoUpdateEntryWithoutUpdate() {
        compose.setContent {
            AiraTheme {
                ChatDrawer(
                    Prerequisites.Check(emptyList()), DrawerSections(emptyList(), emptyList()), canSwitch = true,
                    onNew = {}, onSettings = {}, onOpen = {},
                )
            }
        }
        compose.onNodeWithText("Settings").assertIsDisplayed()
        compose.onNodeWithText("Update").assertDoesNotExist()
        compose.onAllNodesWithTag("update-dot", useUnmergedTree = true).assertCountEquals(0)
    }

    /** The "About Aira" row on the settings home: when there is a new version it shows "x available" with a red dot. */
    @Test
    fun settingsAboutRowShowsUpdate() {
        compose.setContent {
            AiraTheme {
                SettingsContent(
                    status = SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true),
                    androidRelease = "14", mainModel = "DeepSeek", onBack = {}, onProblem = {}, onOpenModels = {},
                    versionName = "0.1.0", updateVersion = "0.2.0",
                )
            }
        }
        scrollTo("0.2.0 available")
        compose.onNodeWithText("0.2.0 available").assertIsDisplayed()
        compose.onNodeWithTag("update-dot", useUnmergedTree = true).assertExists()
    }
}

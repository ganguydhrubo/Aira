package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.cap.sandbox.AttachmentFailure
import com.ganguydhrubo.aira.cap.sandbox.AttachmentFailureReason
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import androidx.core.content.FileProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.chat.AttachFilesProvider
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.AiraType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

/** Attachments on the chat page: the callback of the "+", the album page, the row waiting to be sent above the input box, and how a sent message is drawn. */
@RunWith(AndroidJUnit4::class)
class ChatAttachmentsTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** Fake images: each is an empty 40x30 block, nothing is read from the phone. */
    private val images = AttachImages { _, _ -> ImageBitmap(40, 30) }

    private fun composer(
        attachments: List<PendingAttachment> = emptyList(),
        text: String = "",
        mode: ComposerMode = ComposerMode.Idle,
        rejected: List<AttachmentFailure> = emptyList(),
        onSend: () -> Unit = {},
        onPlus: (() -> Unit)? = null,
        attachBlocked: Boolean = false,
    ) = compose.setContent {
        AiraTheme {
            CompositionLocalProvider(LocalAttachImages provides images) {
                var t by remember { mutableStateOf(text) }
                Box(Modifier.fillMaxSize()) {
                    Composer(
                        Modifier, t, { t = it }, mode, hasHistory = false, onSend = onSend, onStop = {},
                        onPlus = onPlus,
                        attachBlocked = attachBlocked,
                        attachments = attachments,
                        rejected = rejected,
                    )
                }
            }
        }
    }

    @Test fun rejectedAttachmentsShowTheirIndividualReasons() {
        composer(rejected = listOf(
            AttachmentFailure("big.zip", AttachmentFailureReason.TOO_LARGE),
            AttachmentFailure("photo.jpg", AttachmentFailureReason.LOW_DEVICE_SPACE),
            AttachmentFailure("notes.txt", AttachmentFailureReason.IO_ERROR),
        ))
        compose.onNodeWithText("big.zip: exceeds", substring = true).assertIsDisplayed()
        compose.onNodeWithText("photo.jpg: not enough device storage", substring = true).assertIsDisplayed()
        compose.onNodeWithText("notes.txt: couldn’t read or copy the file", substring = true).assertIsDisplayed()
    }

    @Test fun plusOpensTheSheetThroughCallback() {
        var opened = 0
        composer(onPlus = { opened++ })
        compose.onNodeWithContentDescription(AttachCopy.ADD).performClick()
        assertEquals(1, opened)
    }

    @Test fun waitingForAnAnswerCanStillOpenTheSheet() {
        var opened = 0
        composer(mode = ComposerMode.Answer, onPlus = { opened++ })
        compose.onNodeWithContentDescription(AttachCopy.ADD).assertIsDisplayed().performClick()
        assertEquals(1, opened)
    }

    @Test fun blockedAttachmentsKeepThePlusButOnlyExplain() {
        var opened = 0
        composer(onPlus = { opened++ }, attachBlocked = true)
        compose.onNodeWithContentDescription(AttachCopy.ADD).performClick()
        assertEquals(0, opened)
    }

    @Test fun noPlusWhenAttachmentsAreOff() {
        composer()
        compose.onAllNodesWithContentDescription(AttachCopy.ADD).assertCountEquals(0)
    }

    @Test fun trayShowsPhotosAndFileCardsAndAttachmentsAloneCanBeSent() {
        var sent = 0
        composer(
            listOf(
                PendingAttachment("content://m/1", "a.jpg", 1000),
                PendingAttachment("content://m/2", "b.png", 1000),
                PendingAttachment("content://f/1", "Rental contract.pdf", 1200 * 1024),
            ),
            onSend = { sent++ },
        )
        compose.onAllNodesWithTag("tray-photo").assertCountEquals(2)
        compose.onAllNodesWithTag("tray-file").assertCountEquals(1)
        compose.onNodeWithText("Rental contract.pdf").assertIsDisplayed()
        compose.onNodeWithText("1.2 MB").assertIsDisplayed()
        compose.onNodeWithContentDescription(AttachCopy.remove("a.jpg")).assertIsDisplayed()
        compose.onNodeWithContentDescription("Send").assertIsEnabled().performClick()
        assertEquals(1, sent)
    }

    @Test fun sendIsOffWithNothingToSend() {
        composer()
        compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
    }

    @Test fun removingFromTheTrayCallsBack() {
        val removed = mutableListOf<String>()
        compose.setContent {
            AiraTheme {
                CompositionLocalProvider(LocalAttachImages provides images) {
                    PendingTray(listOf(PendingAttachment("content://f/9", "a.pdf", 10)), { removed += it })
                }
            }
        }
        compose.onNodeWithContentDescription(AttachCopy.remove("a.pdf")).performClick()
        assertEquals(listOf("content://f/9"), removed)
    }

    @Test fun clickingLocalTrayItemsOpensThem() {
        val opened = mutableListOf<String>()
        val removed = mutableListOf<String>()
        compose.setContent {
            AiraTheme {
                CompositionLocalProvider(LocalAttachImages provides images) {
                    PendingTray(
                        items = listOf(
                            PendingAttachment("content://m/1", "a.jpg", 1000),
                            PendingAttachment("content://f/9", "a.pdf", 10),
                        ),
                        onRemove = { removed += it },
                        onOpen = { opened += it.uri },
                    )
                }
            }
        }
        compose.onNodeWithTag("tray-photo").assertHasClickAction().performClick()
        compose.onNodeWithTag("tray-file").assertHasClickAction().performClick()
        assertEquals(listOf("content://m/1", "content://f/9"), opened)
        assertEquals(emptyList<String>(), removed)
    }

    @Test fun localPendingAttachmentOpensInFileViewerAndMissingReturnsFalse() {
        val context = compose.activity
        assertFalse(runBlocking { AttachFiles.openPending(context, "content://nonexistent.invalid/missing.txt", "missing.txt") })
        val dir = File(context.cacheDir, "attach/viewing").apply { mkdirs() }
        val file = File(dir, "pending-preview.txt").apply { writeText("pending preview body") }
        try {
            val uri = FileProvider.getUriForFile(context, AttachFilesProvider.authority(context.packageName), file).toString()
            compose.setContent {
                AiraTheme {
                    CompositionLocalProvider(LocalAttachImages provides images) {
                        PendingTray(listOf(PendingAttachment(uri, "pending-preview.txt", file.length())), onRemove = {})
                    }
                }
            }
            compose.onNodeWithTag("tray-file").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("viewer.text").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("pending preview body", substring = true).assertIsDisplayed()
            Espresso.pressBack()
        } finally {
            file.delete()
        }
    }

    @Test fun externalUriPendingAttachmentCopiesToViewingAndOpensInFileViewer() {
        val context = compose.activity
        val file = File(context.cacheDir, "external-pending.txt").apply { writeText("copied external body") }
        try {
            val uri = Uri.fromFile(file).toString()
            compose.setContent {
                AiraTheme {
                    CompositionLocalProvider(LocalAttachImages provides images) {
                        PendingTray(listOf(PendingAttachment(uri, "external-pending.txt", file.length())), onRemove = {})
                    }
                }
            }
            compose.onNodeWithTag("tray-file").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("viewer.text").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("copied external body", substring = true).assertIsDisplayed()
            Espresso.pressBack()
        } finally {
            file.delete()
        }
    }

    private fun photosPage(access: PhotoAccess, recent: List<PendingAttachment>?, selected: List<PendingAttachment> = emptyList(), onGrant: () -> Unit = {}) =
        compose.setContent {
            AiraTheme {
                CompositionLocalProvider(LocalAttachImages provides images) {
                    PlusPhotosPage(access, recent, selected, {}, onGrant, {}, {})
                }
            }
        }

    @Test fun photosPageWithoutPhotoAccessExplainsAndOffersToAllow() {
        var granted = 0
        photosPage(PhotoAccess.None, emptyList(), onGrant = { granted++ })
        compose.onNodeWithText(AttachCopy.NEED_ACCESS).assertIsDisplayed()
        compose.onNodeWithText(AttachCopy.GRANT).performClick()
        assertEquals(1, granted)
        compose.onAllNodesWithTag("recent-photo").assertCountEquals(0)
    }

    @Test fun photosPageListsRecentPhotosWithNumberedSelection() {
        val recent = (1..6).map { PendingAttachment("content://m/$it", "p$it.jpg", 1, photo = true) }
        photosPage(PhotoAccess.Full, recent, selected = listOf(recent[4], recent[1]))
        compose.onNodeWithText(AttachCopy.RECENT).assertIsDisplayed()
        compose.onNodeWithText(AttachCopy.ALL).assertIsDisplayed()
        compose.onAllNodesWithTag("recent-photo").assertCountEquals(6)
        compose.onAllNodes(hasTestTag("recent-photo") and isSelected()).assertCountEquals(2)
        compose.onNodeWithText("1").assertIsDisplayed()
        compose.onNodeWithText("2").assertIsDisplayed()
    }

    @Test fun partialAccessOffersToChangeTheSelection() {
        photosPage(PhotoAccess.Partial, listOf(PendingAttachment("content://m/1", "p.jpg", 1, photo = true)))
        compose.onNodeWithText(AttachCopy.RECENT_PARTIAL).assertIsDisplayed()
        compose.onNodeWithText(AttachCopy.CHANGE).assertIsDisplayed()
    }

    /** The photo strip: a few fake photos plus "More" at the end. [fontScale] is stacked on the system font size, [width] is a narrow screen, [extra] is drawn below the strip. */
    private fun recentRow(
        recent: List<PendingAttachment> = (1..4).map { PendingAttachment("content://m/$it", "p$it.jpg", 1, photo = true) },
        selected: List<PendingAttachment> = emptyList(),
        onToggle: (PendingAttachment) -> Unit = {},
        onPreview: ((PendingAttachment) -> Unit)? = null,
        onMore: () -> Unit = {},
        fontScale: Float = 1f,
        width: Dp = 320.dp,
        extra: @Composable () -> Unit = {},
    ) = compose.setContent {
        val density = LocalDensity.current
        AiraTheme {
            CompositionLocalProvider(
                LocalAttachImages provides images,
                LocalDensity provides Density(density.density, density.fontScale * fontScale),
            ) {
                Column {
                    Box(Modifier.width(width)) { PlusRecentRow(recent, selected, onToggle, onMore, onPreview = onPreview) }
                    extra()
                }
            }
        }
    }

    /** A real 40x30 PNG, for the viewer page to decode. */
    private fun png(): ByteArray = ByteArrayOutputStream().also { out ->
        Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, out)
    }.toByteArray()

    /** A real photo placed in a FileProvider, which the viewer page can read. */
    private fun viewablePhoto(): Pair<File, PendingAttachment> {
        val context = compose.activity
        val file = File(context.cacheDir, "attach/viewing/recent-preview.png").apply { parentFile?.mkdirs(); writeBytes(png()) }
        val uri = FileProvider.getUriForFile(context, AttachFilesProvider.authority(context.packageName), file).toString()
        return file to PendingAttachment(uri, "recent-preview.png", file.length(), photo = true)
    }

    /** Wait for a tag to appear. In the instant when the viewer has just started and neither UI is registered yet, no UI can be queried, so keep waiting. */
    private fun waitForKey(tag: String) = compose.waitUntil(5_000) {
        try {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        } catch (e: IllegalStateException) {
            false
        }
    }

    @Test fun moreTileKeepsItsLabelOnOneLineWithLargeFonts() {
        // A narrow 320dp screen with 1.3x font size: a longer label does not fit here; before the fix it wrapped onto two lines
        recentRow(fontScale = 1.3f) {
            // Draw the same text again with no width limit, to compare widths: when not ellipsized, both are equally wide
            Text(AttachCopy.MORE, Modifier.testTag("unconstrained-label"), style = AiraType.Caption)
        }
        val label = compose.onNodeWithTag("plus-more-photos-label", useUnmergedTree = true)
        val layout = mutableListOf<TextLayoutResult>()
        label.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
        assertEquals(1, layout.single().lineCount)
        val inTile = label.getBoundsInRoot()
        val full = compose.onNodeWithTag("unconstrained-label", useUnmergedTree = true).getBoundsInRoot()
        assertTrue("label was cut down: $inTile vs $full", inTile.right - inTile.left >= full.right - full.left - 1.dp)
        assertTrue("label was clipped: $inTile vs $full", inTile.bottom - inTile.top >= full.bottom - full.top - 1.dp)
        val tile = compose.onNodeWithTag("plus-more-photos").getBoundsInRoot()
        assertTrue("label leaves its tile: $inTile vs $tile", inTile.left >= tile.left && inTile.right <= tile.right && inTile.top >= tile.top && inTile.bottom <= tile.bottom)
    }

    @Test fun moreTileOpensTheRecentPhotosPage() {
        var opened = 0
        recentRow(onMore = { opened++ })
        compose.onNodeWithTag("plus-more-photos").assertHasClickAction().performClick()
        assertEquals(1, opened)
    }

    @Test fun longPressPreviewsAResentPhotoWithoutChangingTheSelection() {
        val recent = (1..4).map { PendingAttachment("content://m/$it", "p$it.jpg", 1, photo = true) }
        val toggled = mutableListOf<String>()
        val previewed = mutableListOf<String>()
        recentRow(recent, selected = listOf(recent[0]), onToggle = { toggled += it.uri }, onPreview = { previewed += it.uri })
        val cells = compose.onAllNodesWithTag("recent-photo")
        // Long-press the selected 1st photo: preview only, it stays selected and its number is unchanged
        cells[0].performTouchInput { longClick() }
        assertEquals(listOf("content://m/1"), previewed)
        cells[0].assertIsSelected()
        compose.onNodeWithText("1").assertIsDisplayed()
        // Long-press the unselected 3rd photo: preview only, it is not selected
        cells[2].performTouchInput { longClick() }
        assertEquals(listOf("content://m/1", "content://m/3"), previewed)
        compose.onAllNodes(hasTestTag("recent-photo") and isSelected()).assertCountEquals(1)
        assertEquals(emptyList<String>(), toggled)
        // Tap once still selects or deselects, with no preview
        cells[1].performClick()
        assertEquals(listOf("content://m/2"), toggled)
        assertEquals(2, previewed.size)
    }

    @Test fun longPressOpensTheFullSizeViewerFromTheStrip() {
        val (file, photo) = viewablePhoto()
        try {
            recentRow(listOf(photo))
            compose.onAllNodesWithTag("recent-photo")[0].performTouchInput { longClick() }
            waitForKey("viewer.image")
            compose.onNodeWithTag("viewer.image").assertIsDisplayed()
        } finally {
            file.delete()
        }
    }

    @Test fun longPressOpensTheFullSizeViewerFromTheGrid() {
        val (file, photo) = viewablePhoto()
        try {
            photosPage(PhotoAccess.Full, listOf(photo))
            compose.onAllNodesWithTag("recent-photo")[0].performTouchInput { longClick() }
            waitForKey("viewer.image")
            compose.onNodeWithTag("viewer.image").assertIsDisplayed()
        } finally {
            file.delete()
        }
    }

    @Test fun plusSheetGroupsIntoAttachTurnAndReuse() {
        // Avoid the "first open asks for photo permission" dialog interrupting the assertions
        RecentPhotos.markAsked(compose.activity)
        compose.setContent {
            AiraTheme {
                ChatPlusSheet(
                    selected = emptyList(),
                    onDismiss = {},
                    onPicked = {},
                    onToggle = { false },
                    onFull = {},
                    onDeviceFiles = null,
                    onPaste = {},
                    onTeach = {},
                    onChecklists = {},
                    onWorkflows = {},
                    tasks = emptyList(),
                    onPickTask = {},
                    onPickSkill = {},
                )
            }
        }
        // First row has four buttons, in the middle Teach Aira and Skills, and below one row "Saved"
        listOf("plus-camera", "plus-album", "plus-files", "plus-clipboard", "plus-teach", "plus-skills")
            .forEach { compose.onNodeWithTag(it).assertExists() }
        compose.onNodeWithText("Saved").assertExists()
        // Browser, checklists and multi-step tasks are no longer listed directly on the panel
        compose.onAllNodesWithText("Browser").assertCountEquals(0)
        compose.onAllNodesWithText("Saved checklists").assertCountEquals(0)
        // Under "Saved" are the saved phrases, and further down the saved checklists and multi-step tasks
        compose.onNodeWithText("Saved").performClick()
        compose.onNodeWithText("Saved phrases").assertExists()
        compose.onNodeWithText("Saved checklists").assertExists()
        compose.onNodeWithText("Multi-step tasks").assertExists()
    }

    private fun bubble(text: String) = compose.setContent {
        AiraTheme {
            CompositionLocalProvider(LocalAttachImages provides images) {
                Box(Modifier.width(360.dp)) { UserBubble(text, "c-test") }
            }
        }
    }

    @Test fun sentMessageShowsPhotosFilesAndWordsButNoPaths() {
        bubble(
            "Please look at these\n" + listOf("a.jpg", "b.jpg", "c.webp").joinToString("\n") { com.ganguydhrubo.aira.core.agent.AttachmentLines.line("/workspace/inbox/$it", "1 KB") } + "\n" +
                com.ganguydhrubo.aira.core.agent.AttachmentLines.line("/workspace/inbox/Rental contract (1).pdf", "48 KB"),
        )
        compose.onAllNodesWithTag("sent-photo").assertCountEquals(3)
        compose.onAllNodesWithTag("sent-file").assertCountEquals(1)
        compose.onNodeWithText("Rental contract (1).pdf").assertIsDisplayed()
        compose.onNodeWithText("48 KB").assertIsDisplayed()
        compose.onNodeWithText("Please look at these").assertIsDisplayed()
        compose.onAllNodesWithText("/workspace", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("Attachment:", substring = true).assertCountEquals(0)
    }

    @Test fun singlePhotoAloneHasNoWordsBubble() {
        bubble(com.ganguydhrubo.aira.core.agent.AttachmentLines.line("/workspace/inbox/a.jpg", "1 KB"))
        compose.onAllNodesWithTag("sent-photo").assertCountEquals(1)
        compose.onAllNodesWithText("Attachment", substring = true).assertCountEquals(0)
    }

    @Test fun plainMessageIsUnchanged() {
        bubble("Remind me to take an umbrella at 8 tomorrow morning")
        compose.onNodeWithText("Remind me to take an umbrella at 8 tomorrow morning").assertIsDisplayed()
        compose.onAllNodesWithTag("sent-photo").assertCountEquals(0)
        compose.onAllNodesWithTag("sent-file").assertCountEquals(0)
    }
}

package com.ganguydhrubo.aira.memory.ui

import com.ganguydhrubo.aira.EnglishUi
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.core.learn.memory.MemoryItem
import com.ganguydhrubo.aira.core.learn.memory.MemoryKind
import com.ganguydhrubo.aira.core.learn.memory.MemoryPersistence
import com.ganguydhrubo.aira.core.learn.memory.MemorySource
import com.ganguydhrubo.aira.core.learn.memory.MemoryStatus
import com.ganguydhrubo.aira.core.learn.memory.MemoryStore
import com.ganguydhrubo.aira.skills.PersonalSkillFiles
import com.ganguydhrubo.aira.settings.MemorySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import com.ganguydhrubo.aira.settings.ui.models.use

@RunWith(AndroidJUnit4::class)
class MemoryScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createComposeRule()

    private val store = MemoryStore(object : MemoryPersistence {
        override fun load() = emptyList<MemoryItem>()
        override fun save(items: List<MemoryItem>) {}
    }, System::currentTimeMillis, { java.util.UUID.randomUUID().toString() })

    private fun show(opened: MutableList<String>? = null, skills: PersonalSkillFiles? = null) {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val vm = MemoryViewModel(store, MemorySettings(File(dir, "memory-screen-test.json").apply { delete() }), skills,
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
        compose.setContent {
            MemoryScreen(
                vm, onBack = {},
                webSitesCount = opened?.let { 3 }, onOpenWebSites = { opened?.add("web") },
                routes = opened?.let { 8 }, onOpenRoutes = { opened?.add("routes") },
            )
        }
    }

    @Test fun addEditDeleteRoundTrip() {
        show()
        compose.onNodeWithText("Write one yourself").performClick()
        compose.onNodeWithTag("memory-content").performTextInput("User lives in Springfield")
        compose.onNodeWithTag("memory-save").performClick()
        // Tap a row to raise the action sheet, and choose "Edit"
        compose.onNodeWithText("User lives in Springfield").performClick()
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithTag("memory-content").performTextClearance()
        compose.onNodeWithTag("memory-content").performTextInput("User lives in Springfield Heights")
        compose.onNodeWithTag("memory-save").performClick()
        compose.waitForIdle()
        assertEquals("User lives in Springfield Heights", store.items.value.single().content)
        compose.onNodeWithText("User lives in Springfield Heights").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()
        assertTrue(store.items.value.isEmpty())
    }

    @Test fun approveProcedure() {
        store.add(MemoryKind.procedure, "Compare prices before ordering takeout", emptyList(), MemorySource("user_said", "From now on compare prices before ordering takeout", atMs = 1)).getOrThrow()
        show()
        compose.onNodeWithTag("segment-Pending").performClick()
        compose.onNodeWithText("OK").performClick()
        compose.waitForIdle()
        assertEquals(MemoryStatus.active, store.items.value.single().status)
        // After approval it is taken out of "To review" and appears in the memory list
        compose.onNodeWithText("Nothing to review").assertExists()
        compose.onNodeWithTag("segment-Memories").performClick()
        assertEquals(1, compose.onAllNodesWithTag("memory-row").fetchSemanticsNodes().size)
    }

    /** Explicit device smoke test: runs against the public sample repository only when requested. */
    @Test fun liveMarketSkillGoesToPending() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("liveSkillMarket") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val files = PersonalSkillFiles(File(context.cacheDir, "market-test-" + java.util.UUID.randomUUID()))
        fun capture(page: String) {
            File(context.cacheDir, "market-$page.png").outputStream().use { output ->
                compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
            }
        }
        show(skills = files)
        compose.onNodeWithTag("segment-Skills").performClick()
        compose.onNodeWithText("Import a skill").assertExists()
        compose.onNodeWithText("Skill market").performScrollTo().performClick()
        val title = "Meeting notes to action list"
        compose.waitUntil(30_000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        capture("list")
        compose.onNodeWithText(title).performScrollTo().performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithText("Add to review").fetchSemanticsNodes().isNotEmpty() }
        capture("preview")
        compose.onNodeWithText("Add to review").performScrollTo().performClick()
        compose.waitUntil(10_000) { files.pending().size == 1 }
        assertEquals("meeting-action-list", files.pending().single().name)
        assertTrue(files.list().isEmpty())
        compose.onNodeWithText(title).assertExists()
    }

    @Test fun savedDataRowsOpenWebsiteSignInsAndRoutes() {
        val opened = mutableListOf<String>()
        show(opened)
        compose.onNodeWithText("Memory & data").assertExists()
        compose.onNodeWithText("Website sign-ins").performScrollTo().performClick()
        compose.onNodeWithText("Saved routes").performScrollTo().performClick()
        assertEquals(listOf("web", "routes"), opened)
    }
}

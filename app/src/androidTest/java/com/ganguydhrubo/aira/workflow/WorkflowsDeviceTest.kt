package com.ganguydhrubo.aira.workflow

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.settings.AesGcmKeyCipher
import com.ganguydhrubo.aira.settings.KeyCipher
import com.ganguydhrubo.aira.workflow.ui.WorkflowsScreen
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator

@RunWith(AndroidJUnit4::class)
class WorkflowsDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.cacheDir, "workflows-test-${UUID.randomUUID()}").apply { mkdirs() }
    private val file = File(directory, "store.bin")
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AesGcmKeyCipher { key }
    private var fail = false
    private val store = WorkflowStore(file, object : KeyCipher {
        override fun encrypt(plain: ByteArray) = if (fail) error("disk") else cipher.encrypt(plain)
        override fun decrypt(data: ByteArray) = cipher.decrypt(data)
    })
    private val dispatched = CopyOnWriteArrayList<WorkflowDispatch>()
    private val runtime = WorkflowRuntime(store) { dispatched += it }
    private var reused = ""
    @After fun clean() { directory.deleteRecursively() }
    private fun show() {
        compose.setContent { WorkflowsScreen(runtime, onBack = {}, onOpenConversation = {}, onUseResult = { reused = it }) }
        compose.waitUntil(5_000) { store.loaded.value }
    }
    private fun seed(): WorkflowTemplate = store.saveTemplate("study", 0, "Spanish study notes", listOf(
        WorkflowStep(title = "Find study material", instruction = "Search for beginner Spanish alphabet study material"),
        WorkflowStep(title = "Plan seven days of study", instruction = "Make a daily twenty-minute study plan from the material")))
    private fun snapshot(name: String) {
        compose.waitForIdle(); Thread.sleep(800)
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null), "workflow-$name-${shot.width}.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        shot.recycle()
    }
    @Test fun createEditExecutePauseContinueAndReuse() {
        show()
        compose.onNodeWithTag("workflow-new").performClick()
        compose.onNodeWithTag("workflow-title").performTextReplacement("Spanish study notes")
        compose.onNodeWithTag("workflow-step-title-0").performTextReplacement("Find study material")
        compose.onNodeWithTag("workflow-step-instruction-0").performTextReplacement("Search for beginner alphabet material")
        compose.onNodeWithTag("workflow-step-title-1").performScrollTo().performTextReplacement("Plan seven days of study")
        compose.onNodeWithTag("workflow-step-instruction-1").performScrollTo().performTextReplacement("Make a daily twenty-minute study plan from the material")
        compose.onNodeWithTag("workflow-save").performScrollTo().performClick()
        compose.waitUntil(5_000) { store.data.value.templates.size == 1 }
        compose.onNodeWithTag("workflow-start").performClick()
        compose.onNodeWithTag("workflow-dialog-input").performTextReplacement("Start with the alphabet, twenty minutes a day")
        snapshot("start")
        compose.onNodeWithTag("workflow-dialog-apply").performClick()
        compose.waitUntil(5_000) { dispatched.size == 1 }
        val first = dispatched[0]; store.claim(first.attemptId)
        compose.onNodeWithText("Pause after this step").performClick()
        compose.waitUntil(5_000) { store.data.value.runs.single().phase == WorkflowPhase.Pausing }
        runtime.complete(first.attemptId, true, "Learn the vowels first, note one row a day, and review with words.")
        compose.waitUntil(5_000) { store.data.value.runs.single().phase == WorkflowPhase.Paused }
        snapshot("paused")
        assertEquals(1, dispatched.size)
        compose.onNodeWithTag("workflow-continue").performClick()
        compose.waitUntil(5_000) { dispatched.size == 2 }
        val second = dispatched[1]
        assertTrue(second.previous.contains("vowels")); assertTrue(second.input.contains("twenty minutes"))
        store.claim(second.attemptId)
        runtime.complete(second.attemptId, true, "Day 1: vowels. Day 2: consonants. Day 3: accents. Review with words daily.")
        compose.waitUntil(5_000) { store.data.value.runs.single().phase == WorkflowPhase.Completed }
        snapshot("completed")
        compose.onNodeWithTag("workflow-use-result").performClick()
        assertTrue(reused.contains("Day 1"))
        assertEquals(store.data.value, WorkflowStore(file, cipher).also { it.load() }.data.value)
        compose.onNodeWithText("Run again").performScrollTo().performClick()
        compose.onNodeWithTag("workflow-dialog-input").performTextReplacement("This time study the second script")
        compose.onNodeWithTag("workflow-dialog-apply").performClick()
        compose.waitUntil(5_000) { dispatched.size == 3 }
        assertEquals("This time study the second script", dispatched.last().input)
        assertEquals("", dispatched.last().previous)
        assertEquals(2, store.data.value.runs.size)
    }
    @Test fun interruptedStepManualResultAndSaveFailureDoNotRepeatActions() {
        val template = seed(); val id = runtime.start(template, "alphabet")
        val first = dispatched.single(); store.claim(first.attemptId)
        runtime.complete(first.attemptId, false, "Found beginner material, but could not verify the links.", "Test interruption")
        show()
        compose.onAllNodesWithText("Spanish study notes").onLast().performClick()
        compose.onNodeWithTag("workflow-resolve").performClick()
        compose.onNodeWithTag("workflow-dialog-input").performTextReplacement("Material checked: learn the vowels first, one row a day.")
        fail = true
        compose.onNodeWithTag("workflow-dialog-apply").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Could not save progress. Following steps have not started. Retry saving to continue.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("workflow-dialog-input").assertTextContains("Material checked: learn the vowels first, one row a day.")
        assertEquals(1, dispatched.size); assertEquals(WorkflowPhase.Review, store.data.value.runs.single().phase)
        fail = false
        compose.onNodeWithTag("workflow-dialog-apply").performClick()
        compose.waitUntil(5_000) { dispatched.size == 2 }
        assertTrue(dispatched.last().previous.contains("Material checked"))
        val second = dispatched.last(); store.claim(second.attemptId)
        runtime.complete(second.attemptId, false, "Plan not completed", "Network interrupted")
        compose.onNodeWithTag("workflow-retry").performScrollTo().performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(2, dispatched.size)
        snapshot("review")
        compose.onNodeWithTag("workflow-retry").performScrollTo().performClick()
        compose.onNodeWithTag("workflow-retry-confirm").performClick()
        compose.waitUntil(5_000) { dispatched.size == 3 }
        assertNotEquals(second.attemptId, dispatched.last().attemptId)
        assertEquals(2, store.data.value.runs.single().attempts.last().size)
        assertEquals(id, store.data.value.runs.single().id)
    }
}

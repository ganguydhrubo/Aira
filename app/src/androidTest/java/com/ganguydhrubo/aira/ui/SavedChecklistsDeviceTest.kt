package com.ganguydhrubo.aira.ui

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.chat.*
import com.ganguydhrubo.aira.settings.AesGcmKeyCipher
import com.ganguydhrubo.aira.settings.KeyCipher
import javax.crypto.KeyGenerator
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.settings.Prerequisites
import com.ganguydhrubo.aira.settings.RecommendedTaskStore
import com.ganguydhrubo.aira.takeover.Takeover
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import com.ganguydhrubo.aira.chat.ui.ChatScreen
import com.ganguydhrubo.aira.chat.ui.ChatViewModel
import com.ganguydhrubo.aira.chat.ui.TaskActions
import com.ganguydhrubo.aira.chat.ui.draft
import com.ganguydhrubo.aira.settings.ui.models.use
import com.ganguydhrubo.aira.task.ui.SavedChecklistsScreen

@RunWith(AndroidJUnit4::class)
class SavedChecklistsDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.cacheDir, "saved-checklists-test-${UUID.randomUUID()}").apply { mkdirs() }
    private val taskFile = File(directory, "tasks.json")
    private val tasks = RecommendedTaskStore(taskFile).also { it.ensureLoaded { emptyList() } }
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AesGcmKeyCipher { key }
    private var failWrite = false
    private val listFile = File(directory, "lists.bin")
    private val lists = SavedChecklistStore(listFile, object : KeyCipher {
        override fun encrypt(plain: ByteArray) = if (failWrite) error("unavailable") else cipher.encrypt(plain)
        override fun decrypt(data: ByteArray) = cipher.decrypt(data)
    })
    private val conversations = ConversationStore(File(directory, "chats"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val started = mutableListOf<String>()
    private val actions = object : TaskActions {
        override fun start(goal: String, conversationId: String) { started += goal }
        override fun cancel() {}
        override fun resume() {}
        override fun takeOver() {}
        override fun handBack() {}
        override fun finishedMyself() {}
        override fun skip() {}
        override fun answer(text: String) {}
        override fun approve(key: Int) {}
        override fun decline(key: Int) {}
    }

    @After fun cleanUp() { scope.cancel(); directory.deleteRecursively() }

    private fun show(): ChatViewModel {
        val vm = ChatViewModel(scope, MutableStateFlow(TaskState.Idle), MutableStateFlow(Takeover.Stage.None),
            actions, conversations, parallelFlag = { false }, sandboxReady = MutableStateFlow(false),
            io = Dispatchers.Main.immediate)
        compose.runOnUiThread { vm.openConversation("history") }
        compose.setContent {
            ChatScreen(vm, Prerequisites.Check(emptyList()), MutableStateFlow<Bitmap?>(null), MutableStateFlow(false),
                reduceMotion = true, onOpenDrawer = {}, openSettings = {}, recommendations = tasks, checklists = lists)
        }
        compose.waitForIdle()
        return vm
    }

    /** The checklist management page is now reached only through the settings page; management cases compose this screen directly and no longer go through the star in the input bar. */
    private fun showChecklists() {
        compose.setContent { SavedChecklistsScreen(lists, onBack = {}) }
        compose.waitForIdle()
    }


    @Test fun saveSupplementUpdateCompareAndReuseLatestReply() {
        val first = "Confirmed: quantity 20.\n\nTo add: delivery date."
        val updated = "Confirmed: quantity 30, delivered on Friday.\n\nNext step: confirm the delivery address."
        conversations.append("history", Turn("Sort purchasing needs", first, "succeeded"))
        conversations.append("history", Turn("Change quantity to 30, deliver on Friday", updated, "succeeded"))
        show()
        compose.onNodeWithText("Confirmed: quantity 20.").performTouchInput { longClick() }
        compose.onNodeWithTag("message-menu-checklist").performClick()
        compose.onNodeWithText("New checklist").performClick()
        compose.onNodeWithTag("checklist-title").performTextReplacement("Purchasing needs")
        compose.onNodeWithTag("checklist-save").performClick()
        compose.waitUntil(5_000) { lists.items.value.size == 1 }
        val id = lists.items.value.single().id
        assertEquals("history", lists.items.value.single().current.source!!.conversationId)
        compose.onNodeWithTag("checklist-update").performClick()
        compose.onNodeWithTag("checklist-action-apply").assertIsNotEnabled()
        compose.onNodeWithTag("checklist-action-input").performTextReplacement("Change quantity to 30, deliver on Friday")
        snapshot("supplement")
        compose.onNodeWithTag("checklist-action-apply").performClick()
        val updateRequest = compose.onNodeWithTag("composer-field").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
        assertTrue(updateRequest.contains("quantity 20"))
        assertTrue(updateRequest.contains("Change quantity to 30, deliver on Friday"))
        assertTrue(started.isEmpty())

        // A completed update reply is a fixture: no model or external app is called by this UI test.
        compose.onNodeWithText("Confirmed: quantity 30, delivered on Friday.").performTouchInput { longClick() }
        compose.onNodeWithTag("message-menu-checklist").performClick()
        compose.onNodeWithText("Purchasing needs").performClick()
        compose.onNodeWithTag("checklist-input").assert(hasText("quantity 30", substring = true))
        compose.onNodeWithTag("checklist-save").performClick()
        compose.waitUntil(5_000) { lists.items.value.single().current.version == 2 }
        snapshot("latest")
        compose.onNodeWithText("Changes and history").performScrollTo().performClick()
        compose.onNodeWithText("Version 2").performClick()
        compose.onNodeWithText("Added or rewritten").assertExists()
        compose.onNodeWithText("Removed or replaced").assertExists()
        snapshot("changes")
        compose.onNodeWithText("Saved source reply").performScrollTo().performClick()
        compose.onNodeWithText("Got it").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Copy").performScrollTo().performClick()
        compose.runOnIdle {
            val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
            assertEquals(lists.items.value.single().current.body, clipboard.primaryClip!!.getItemAt(0).text.toString())
        }
        compose.onNodeWithTag("checklist-reuse").performScrollTo().performClick()
        compose.onNodeWithTag("checklist-action-input").performTextReplacement("Draft a confirmation message")
        compose.onNodeWithTag("checklist-action-apply").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("composer-field").assertTextEquals(updateRequest)
        compose.onNodeWithText("Confirmed: quantity 30, delivered on Friday.").performTouchInput { longClick() }
        compose.onNodeWithTag("message-menu-checklist").performClick()
        compose.onNodeWithText("Purchasing needs").performClick()
        compose.onNodeWithTag("checklist-reuse").performClick()
        compose.onNodeWithTag("checklist-action-input").performTextReplacement("Draft a confirmation message")
        compose.onNodeWithTag("checklist-action-apply").performClick()
        compose.onNodeWithTag("checklist-replace-draft").performClick()
        val next = compose.onNodeWithTag("composer-field").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
        assertTrue(next.contains("Draft a confirmation message") && next.contains("quantity 30"))
        assertFalse(next.contains("quantity 20"))
        val reopened = SavedChecklistStore(listFile, cipher).also { assertTrue(it.load()) }
        assertEquals(lists.items.value, reopened.items.value)
        assertEquals(id, reopened.items.value.single().id)
        assertEquals(2, reopened.items.value.single().revisions.size)
        assertTrue(started.isEmpty())
    }

    @Test fun failedSavePreservesEditsAndHistoryThenDeletionPersists() {
        showChecklists()
        compose.onNodeWithText("New checklist").performClick()
        compose.onNodeWithTag("checklist-title").performTextReplacement("Repair schedule")
        compose.onNodeWithTag("checklist-input").performTextReplacement("Fault: will not start\nVisit time: to be confirmed")
        compose.onNodeWithTag("checklist-save").performClick()
        compose.waitUntil(5_000) { lists.items.value.size == 1 }
        compose.onNodeWithText("Edit checklist").performClick()
        val revised = "Fault: will not start\nVisit time: Saturday morning"
        compose.onNodeWithTag("checklist-input").performTextReplacement(revised)
        failWrite = true
        compose.onNodeWithTag("checklist-save").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Could not save. Try again.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("checklist-input").assert(hasText(revised))
        assertEquals(1, lists.items.value.single().current.version)
        failWrite = false
        compose.onNodeWithTag("checklist-save").performClick()
        compose.waitUntil(5_000) { lists.items.value.single().current.version == 2 }
        compose.onNodeWithText("Delete").performScrollTo().performClick()
        compose.onNodeWithTag("checklist-delete").performClick()
        compose.waitUntil(5_000) { lists.items.value.isEmpty() }
        assertTrue(SavedChecklistStore(listFile, cipher).also { assertTrue(it.load()) }.items.value.isEmpty())
    }

    private fun snapshot(name: String) {
        compose.waitForIdle()
        // Window-manager dialog animations are outside Compose idling. Capture the settled window.
        android.os.SystemClock.sleep(800)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null), "checklist-$name-${bitmap.width}.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }
}

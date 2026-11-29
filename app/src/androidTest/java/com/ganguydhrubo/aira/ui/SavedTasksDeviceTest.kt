package com.ganguydhrubo.aira.ui

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.chat.ConversationStore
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
import com.ganguydhrubo.aira.task.ui.RecommendedTasksScreen

@RunWith(AndroidJUnit4::class)
class SavedTasksDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(context.cacheDir, "saved-tasks-test-${UUID.randomUUID()}").apply { mkdirs() }
    private val taskFile = File(directory, "tasks.json")
    private val tasks = RecommendedTaskStore(taskFile).also { it.ensureLoaded { emptyList() } }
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

    /** Switching back and forth between the chat screen and the saved tasks page in one case: the Compose test rule allows setContent only once, so only one host is mounted and the page changes through state. */
    private var page by mutableStateOf<(@Composable () -> Unit)?>(null)
    private var hosted = false

    private fun host(content: @Composable () -> Unit) {
        compose.runOnUiThread { page = content }
        if (!hosted) {
            hosted = true
            compose.setContent { page?.invoke() }
        }
        compose.waitForIdle()
    }

    private fun show(): ChatViewModel {
        val vm = ChatViewModel(scope, MutableStateFlow(TaskState.Idle), MutableStateFlow(Takeover.Stage.None),
            actions, conversations, parallelFlag = { false }, sandboxReady = MutableStateFlow(false),
            io = Dispatchers.Main.immediate)
        compose.runOnUiThread { vm.openConversation("history") }
        host {
            ChatScreen(vm, Prerequisites.Check(emptyList()), MutableStateFlow<Bitmap?>(null), MutableStateFlow(false),
                reduceMotion = true, onOpenDrawer = {}, openSettings = {}, recommendations = tasks)
        }
        return vm
    }

    /** The recommended tasks page is now reached only through the settings page; management cases compose this screen directly and no longer go through the star in the input bar. */
    private fun showSavedTasks() = host { RecommendedTasksScreen(tasks, onBack = {}, onPick = {}) }

    @Test fun saveHistoryEditAndReuseWithoutSendingOrLosingDraft() {
        val prompt = "Open the browser, search for Japanese kana study materials, and list three practice methods for beginners."
        val original = Turn("> [Quoting your earlier reply]\n> Learn the kana first, then practise words.\n\n$prompt", "The study materials are ready.", "succeeded")
        conversations.append("history", original)
        val historyBefore = conversations.turns("history")
        show()
        compose.onNodeWithText("The study materials are ready.").performTouchInput { longClick() }
        compose.onNodeWithTag("message-menu-save-task").assertDoesNotExist()
        InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("message-menu").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText(prompt).performTouchInput { longClick() }
        compose.onNodeWithTag("message-menu-save-task").performClick()
        compose.onNodeWithTag("saved-task-prompt").assert(hasText(prompt))
        compose.onNodeWithTag("saved-task-title").performTextReplacement("Japanese starter materials")
        snapshot("save")
        compose.onNodeWithTag("recommendations-save").performClick()
        compose.waitUntil(5_000) { tasks.tasks.value.size == 1 }
        assertEquals(historyBefore, conversations.turns("history"))

        showSavedTasks()
        snapshot("list")
        compose.onNodeWithContentDescription("Edit task").performClick()
        val edited = "$prompt\nAdd the source links."
        compose.onNodeWithTag("saved-task-prompt").performTextReplacement(edited)
        compose.onNodeWithTag("recommendations-save").performClick()
        compose.waitUntil(5_000) { tasks.tasks.value.single().prompt == edited }
        val reopened = RecommendedTaskStore(taskFile).also { it.ensureLoaded { emptyList() } }
        assertEquals(tasks.tasks.value, reopened.tasks.value)
        assertTrue(started.isEmpty())
    }

    @Test fun manuallyCreateValidateCancelAndDelete() {
        showSavedTasks()
        compose.onNodeWithText("Add task").performClick()
        compose.onNodeWithTag("recommendations-save").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Enter a title").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Enter a title").assertExists()
        compose.onNodeWithTag("saved-task-title").performTextReplacement("Sort downloaded files")
        compose.onNodeWithTag("saved-task-prompt").performTextReplacement("Look in the downloads folder and make a list grouped by file type.")
        compose.onNodeWithTag("recommendations-save").performClick()
        compose.waitUntil(5_000) { tasks.tasks.value.size == 1 }
        compose.onNodeWithContentDescription("Edit task").performClick()
        compose.onNodeWithTag("saved-task-title").performTextReplacement("Cancelled edit")
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Sort downloaded files").assertExists()
        compose.onNodeWithContentDescription("Delete").performClick()
        compose.onNodeWithTag("recommendations-delete").performClick()
        compose.waitUntil(5_000) { tasks.tasks.value.isEmpty() }
        compose.onNodeWithText("No saved tasks").assertExists()
        val reopened = RecommendedTaskStore(taskFile).also { it.ensureLoaded { listOf("Do not restore" to "Default content") } }
        assertTrue(reopened.tasks.value.isEmpty())
        assertTrue(started.isEmpty())
    }


    @OptIn(ExperimentalTestApi::class)
    @Test fun insertFieldsAndReuseForPurchasingLearningAndRepairs() {
        showSavedTasks()
        compose.onNodeWithText("Add task").performClick()
        compose.onNodeWithTag("saved-task-title").performTextReplacement("Sort communication needs")
        compose.onNodeWithTag("saved-task-prompt").performTextReplacement("Check messages from Test contact")
        compose.onNodeWithTag("saved-task-prompt").performTextInputSelection(androidx.compose.ui.text.TextRange(20, 32))
        for ((name, suffix) in listOf("Contact" to " during ", "Period" to " and summarize ", "Focus" to ".")) {
            compose.onNodeWithTag("task-field-add").performScrollTo().performClick()
            compose.onNodeWithTag("task-field-insert").assertIsNotEnabled()
            compose.onNodeWithTag("task-field-name").performTextReplacement(name)
            compose.onNodeWithTag("task-field-insert").performClick()
            compose.onNodeWithTag("saved-task-prompt").performTextInput(suffix)
        }
        val template = "Check messages from {{Contact}} during {{Period}} and summarize {{Focus}}."
        compose.onNodeWithTag("saved-task-prompt").assert(hasText(template))
        snapshot("template-editor")
        compose.onNodeWithTag("recommendations-save").performClick()
        compose.waitUntil(5_000) { tasks.tasks.value.size == 1 }
        assertTrue(tasks.tasks.value.single().fillIn)
        show()
        compose.onNodeWithText("Sort communication needs").performClick()
        compose.onNodeWithTag("task-fill-apply").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("composer-field").assertTextEquals("")

        var previous = ""
        val scenarios = listOf(
            listOf("Test purchasing", "the last three days", "size, quantity and delivery date"),
            listOf("Japanese study group", "today", "kana memory methods"),
            listOf("repair technician", "this week", "the fault, the address and the visit time"),
        )
        for ((index, values) in scenarios.withIndex()) {
            compose.onNodeWithText("Sort communication needs").performClick()
            compose.onNodeWithTag("task-fill-0").assert(hasText(""))
            compose.onNodeWithTag("task-fill-apply").assertIsNotEnabled()
            values.forEachIndexed { i, value -> compose.onNodeWithTag("task-fill-$i").performTextReplacement(value) }
            if (index == 0) snapshot("template-form")
            compose.onNodeWithTag("task-fill-apply").performClick()
            if (previous.isNotEmpty()) {
                compose.onNodeWithTag("composer-field").assertTextEquals(previous)
                compose.onNodeWithTag("confirm-replace-draft").performClick()
            }
            previous = "Check messages from ${values[0]} during ${values[1]} and summarize ${values[2]}."
            compose.onNodeWithTag("composer-field").assertTextEquals(previous)
            if (index == 0) snapshot("template-filled")
        }
        assertEquals(template, tasks.tasks.value.single().prompt)
        val reopened = RecommendedTaskStore(taskFile).also { it.ensureLoaded { emptyList() } }
        assertEquals(tasks.tasks.value, reopened.tasks.value)
        assertFalse(taskFile.readText().contains("Test purchasing"))
        assertTrue(started.isEmpty())
    }

    @Test fun homeTemplatesProtectDraftAndLegacyBracesStayLiteral() {
        tasks.add("Plain text", "Keep as is {{Content}}")
        tasks.add("Study methods", "Search {{Topic}} and summarize practice methods for {{Topic}}.", fillIn = true)
        show()
        compose.onNodeWithText("Plain text").performClick()
        compose.onNodeWithTag("composer-field").assertTextEquals("Keep as is {{Content}}")
        compose.onNodeWithTag("task-fill-apply").assertDoesNotExist()
        compose.onNodeWithText("Study methods").performClick()
        compose.onNodeWithTag("task-fill-1").assertDoesNotExist()
        compose.onNodeWithTag("task-fill-0").performTextReplacement("Japanese kana")
        compose.onNodeWithTag("task-fill-apply").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("composer-field").assertTextEquals("Keep as is {{Content}}")
        compose.onNodeWithText("Study methods").performClick()
        compose.onNodeWithTag("task-fill-0").performTextReplacement("Japanese kana")
        compose.onNodeWithTag("task-fill-apply").performClick()
        compose.onNodeWithTag("confirm-replace-draft").performClick()
        compose.onNodeWithTag("composer-field").assertTextEquals("Search Japanese kana and summarize practice methods for Japanese kana.")
        assertTrue(started.isEmpty())
    }

    private fun snapshot(name: String) {
        compose.waitForIdle()
        // Window-manager dialog animations are outside Compose idling. Capture the settled window.
        android.os.SystemClock.sleep(800)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null), "saved-task-$name-${bitmap.width}.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }
}

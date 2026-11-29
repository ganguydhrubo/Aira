package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.DeviceTaskState
import android.app.UiAutomation
import kotlinx.coroutines.runBlocking
import com.ganguydhrubo.aira.cap.sandbox.ShareExporter
import com.ganguydhrubo.aira.cap.sandbox.SandboxState
import com.ganguydhrubo.aira.cap.sandbox.SandboxDirs
import com.ganguydhrubo.aira.cap.sandbox.WorkspaceKey
import com.ganguydhrubo.aira.core.agent.SpeedFlags
import com.ganguydhrubo.aira.core.cap.sandbox.SandboxStatus
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.model.Usage
import com.ganguydhrubo.aira.core.model.usage.UsagePurpose
import com.ganguydhrubo.aira.core.model.usage.UsageSink
import com.ganguydhrubo.aira.core.model.usage.UsageSource
import com.ganguydhrubo.aira.core.model.usage.metered
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.chat.ConversationStore
import androidx.compose.ui.test.onAllNodesWithContentDescription
import android.net.Uri
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import com.ganguydhrubo.aira.ui.viewer.FileViewerActivity
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.cap.phone.a11y.DeviceSupport
import com.ganguydhrubo.aira.cap.phone.a11y.DeviceSupport.SETTINGS
import com.ganguydhrubo.aira.cap.phone.a11y.DeviceSupport.pollUntil
import com.ganguydhrubo.aira.cap.phone.a11y.DeviceSupport.sh
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.settings.Prerequisites
import com.ganguydhrubo.aira.task.ScriptedModel
import com.ganguydhrubo.aira.task.TaskService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import com.ganguydhrubo.aira.task.testTasks
import com.ganguydhrubo.aira.task.TaskEnvironment
import com.ganguydhrubo.aira.settings.ui.models.use
import com.ganguydhrubo.aira.ui.MainActivity
import com.ganguydhrubo.aira.ui.typeAndSend

/**
 * Walks through the chat page on a real device: the scripted model opens Settings on the virtual screen; checks the steps, the small window (collapse, expand, drag, auto-expand when it needs you) and the result card,
 * and takes a screenshot at each stage into the App's external files folder shots/ (pulled out by the dev machine with adb pull for manual review).
 * Needs the built-in assistant running and the Aira accessibility service turned on.
 */
@RunWith(AndroidJUnit4::class)
class ChatScreenDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    // A task started from the UI asks the intent once more before the first action; it always answers "operate", and every question in the script is itself a step of the task loop
    private val model = ScriptedModel().apply { intent = "ACT" }
    private val vm get() = (context.applicationContext as AiraApp).chat
    private val anyway = Prerequisites.Check(emptyList())
    private var savedSpeed: SpeedFlags? = null

    @Before
    fun setUp() {
        DeviceSupport.shell()
        DeviceSupport.service()
        sh("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        testTasks.modelFactory = { _, _ -> model }
        testTasks.lightModelFactory = { _, _ -> null }
        testTasks.visionModelFactory = { _, _ -> null }
        File(context.getExternalFilesDir(null), "shots").mkdirs()
        // UI state is shared by the whole process: wait for all tasks of the previous test to wind down, then switch to a new conversation, so it does not pick up that test's end state
        DeviceTaskState.runs.value.forEach { it.cancel() }
        pollUntil(20_000) { DeviceTaskState.busy.value.takeIf { !it } }
        // The parallel switch is a persistent setting, other tests (or ones that crashed midway) may have left it true; each test decides for itself, default off
        FeatureFlags.get(context).let { f -> savedSpeed = f.speedFlags(); f.setSpeed(savedSpeed!!.copy(parallelTasks = false)) }
        // While the chat page still holds the previous conversation's end state, newConversation counts as "busy" and does nothing: wait for it to return to idle, and confirm it really switched to an empty conversation
        assertNotNull("composer never went idle", pollUntil(20_000) { true.takeIf { !vm.busy() } })
        compose.runOnUiThread { vm.newConversation() }
        compose.waitForIdle()
        assertTrue("not a fresh conversation: ${vm.ui.value.exchanges}", vm.ui.value.exchanges.isEmpty())
    }

    @After
    fun tearDown() {
        DeviceTaskState.runs.value.forEach { it.cancel() }
        TaskService.cancel(context)
        pollUntil(10_000) { DeviceTaskState.state.value.takeIf { !it.active() } }
        pollUntil(20_000) { DeviceTaskState.busy.value.takeIf { !it } }
        testTasks.modelFactory = TaskEnvironment.defaultModelFactory
        testTasks.lightModelFactory = TaskEnvironment.defaultLightModelFactory
        testTasks.visionModelFactory = TaskEnvironment.defaultVisionModelFactory
        // Restore the persistent setting to how it was before this test, do not leave the device on the test switch
        savedSpeed?.let { FeatureFlags.get(context).setSpeed(it) }
    }

    private fun TaskState.active() = this !is TaskState.Succeeded && this !is TaskState.Failed && this !is TaskState.Cancelled && this != TaskState.Idle

    private fun shot(name: String) {
        compose.waitForIdle()
        Thread.sleep(400)
        compose.waitForIdle()
        // The default UiAutomation suppresses other accessibility services, which would disconnect Aira's service
        val bmp = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).takeScreenshot()
        File(context.getExternalFilesDir(null), "shots/$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The dumpsys line of the Activity that is in the foreground right now. */
    private fun topResumed(dump: String): String? =
        dump.lineSequence().firstOrNull { it.contains("topResumedActivity") || it.contains("mResumedActivity") }

    /** Whether the foreground Activity is this App's [cls] (dumpsys writes it as "package/.relative.ClassName"). */
    private fun onTop(cls: Class<*>): Boolean {
        val line = topResumed(sh("dumpsys activity activities")) ?: return false
        val short = "${context.packageName}/" + cls.name.removePrefix(context.packageName)
        return line.contains("$short ") || line.contains("${context.packageName}/${cls.name} ")
    }

    /**
     * Opens a child conversation created by a foreground dispatch and switches to it: once chat goes through the foreground, text typed in the top-level conversation goes to the foreground (real model) first and then dispatches;
     * this test is about how the task itself is drawn on the chat page (steps, small window, result, usage, parallel), so we type in the child conversation, where the text goes straight to the task and the scripted model replies.
     * The child conversation mark is written with another store: its foreground conversation was never saved, so the child conversation enters the conversation list as usual (the same as when the foreground conversation was not saved after a restart).
     */
    private fun openTaskConversation(): String {
        val id = ConversationStore.shared(context).newConversation()
        ConversationStore(context).setDeskParent(id, "desk-test-parent-$id")
        compose.runOnUiThread { vm.openConversation(id) }
        compose.waitUntil(5_000) { vm.ui.value.conversationId == id }
        compose.waitForIdle()
        return id
    }

    private fun awaitState(predicate: (TaskState) -> Boolean): TaskState =
        pollUntil(15_000) { DeviceTaskState.state.value.takeIf(predicate) } ?: error("state never matched: ${DeviceTaskState.state.value}")

    @Test
    fun titleShowsLiveAndCompletedConversationUsage() {
        val counted = object : ChatModel by model {
            override val name = "fixture"
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                if (tools.isEmpty()) return ModelReply(listOf(Part.Text("OK")), StopReason.EndTurn, Usage(0, 0))
                return model.complete(system, messages, tools).copy(usage = Usage(1_000, 120, 800))
            }
        }.metered(UsageSource("fixture", "Fixture", "fixture", UsagePurpose.Main), UsageSink { _, _ -> })
        testTasks.modelFactory = { _, _ -> counted }

        fun open() = compose.onNodeWithTag("chat-usage-title").performClick()
        fun waitFor(text: String) = compose.waitUntil(10_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        fun close() = compose.onNodeWithTag("close-conversation-usage").performClick()
        // The user's configured start page can be Personal or onboarding. Open this chat via its normal entry point.
        // Tests the task's usage: send in the child conversation dispatched by the foreground, the text goes straight to the task (see openTaskConversation)
        val id = ConversationStore.shared(context).newConversation()
        ConversationStore(context).setDeskParent(id, "desk-test-parent-$id")
        compose.runOnUiThread {
            val intent = android.content.Intent(compose.activity.intent).putExtra(MainActivity.EXTRA_OPEN_CONVERSATION, id)
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(compose.activity, intent)
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("chat-usage-title").fetchSemanticsNodes().isNotEmpty() }
        compose.runOnUiThread { assertTrue(vm.send("Hello", anyway)) }
        model.awaitCall()
        open()
        waitFor("Latest main model request")
        compose.onNodeWithText("System prompt and tool definitions").assertExists()
        model.answer("Hello.")
        waitFor("This chat: 1.1K Token")
        compose.onNodeWithText("80%").assertExists()
        close()
        compose.waitUntil(15_000) { !vm.busy() }
        compose.onNodeWithText("80%").assertDoesNotExist()
        compose.runOnUiThread { assertTrue(vm.send("Ask once more", anyway)) }
        model.awaitCall()
        model.answer("Okay.")
        compose.waitUntil(15_000) { !vm.busy() }
        open()
        waitFor("This chat: 2.2K Token")
        compose.onNodeWithText("80%").assertExists()
        close()
        compose.runOnUiThread { vm.newConversation() }
        open()
        waitFor("This chat: 0 Token")
        compose.onNodeWithText("No context breakdown recorded yet.").assertExists()
    }

    @Test
    fun runsTaskWithStepsPipAndResult() {
        shot("01-idle")

        openTaskConversation()
        compose.typeAndSend("Open Settings and check the battery")
        if (vm.ui.value.blocked != null) {
            // This phone has no model configured and so on: also take a screenshot of the blocked notice, then bypass the check and run with the scripted model
            shot("02-blocked")
            // Bypassing the check hands it straight to the UI state, which does not clear the text in the input box for it; the input is not editable once the task starts, so clear it first
            compose.onNode(hasSetTextAction()).performTextClearance()
            compose.runOnUiThread { vm.dismissBlocked(); assertTrue(vm.send("Open Settings and check the battery", anyway)) }
        }

        assertEquals(1, model.awaitCall().number)
        model.feed("phone_launch_app", """{"package":"$SETTINGS","reason":"Open system settings first"}""")
        assertEquals(2, model.awaitCall().number)
        model.feed("phone_observe", """{"reason":"See what is on the Settings home page"}""")
        assertEquals(3, model.awaitCall().number)
        assertNotNull(pollUntil(5_000) { DeviceTaskState.frames.value })
        // While running there is one line of current progress, and below it a vertical line lists what was done: actions in the model's own words, reads say where they looked (not the intent the model gave the read).
        // Now waiting for the model's 3rd call, so the progress line says "Working", and the last step "Viewed Settings" is the current step
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Working").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Viewed Settings").assertExists()
        compose.onNodeWithText(ChatCopy.BACKGROUND_NOTE).assertExists()
        compose.onNodeWithText("Open system settings first").assertExists()
        // On a machine that can hold to talk, the input bar shows the voice-version grey hint, otherwise the typing version; both mean "you can add something now"
        compose.onNode(hasText(ChatCopy.placeholder(ComposerMode.Busy, hasHistory = true)) or
            hasText(ChatCopy.voicePlaceholder(ComposerMode.Busy), substring = true)).assertExists()
        assertTrue(vm.ui.value.pip.visible)
        shot("03-running-collapsed")

        compose.onNodeWithContentDescription("Aira’s virtual screen").performClick()
        compose.waitForIdle()
        assertTrue(vm.ui.value.pip.expanded)
        shot("04-running-expanded")
        compose.onNodeWithContentDescription("Collapse").performClick()
        compose.waitForIdle()

        // The small window is normally at the bottom right (above the input bar): flick it to the top left, it should snap to the top left corner
        val d = context.resources.displayMetrics.density
        val pip = compose.onNodeWithContentDescription("Aira’s virtual screen").fetchSemanticsNode().boundsInWindow
        val x = pip.center.x
        val y = pip.center.y
        sh("input swipe ${x.toInt()} ${y.toInt()} ${(x - 250 * d).toInt()} ${(y - 300 * d).toInt()} 120")
        compose.waitForIdle()
        val moved = compose.onNodeWithContentDescription("Aira’s virtual screen").fetchSemanticsNode().boundsInWindow
        assertTrue("pip did not move up-left: $pip -> $moved", moved.center.x < x && moved.center.y < y)
        shot("05-dragged")

        model.feed("hand_to_user", """{"reason":"captcha","message":"A verification popped up in Settings (script demo), it needs you."}""")
        awaitState { it is TaskState.WaitingTakeover }
        compose.waitForIdle()
        assertTrue(vm.ui.value.pip.expanded)
        compose.onNodeWithText("Needs you: CAPTCHA").assertExists()
        compose.onNodeWithText("Paused").assertExists()
        shot("06-takeover")

        // The expanded small window and the scrim cover the card in the conversation: collapse first, then tap the button on the card
        compose.onNodeWithContentDescription("Collapse").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Cancel task").performClick()
        awaitState { it == TaskState.Cancelled }
        // The account added after stopping (the scripted model does not write it, it is assembled straight from the record) comes below "Stopped."
        compose.onNodeWithText("Stopped.").assertExists()
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Stopped. Actions before stop:", substring = true).fetchSemanticsNodes().isNotEmpty() }
        shot("06b-stopped-summary")

        // Start a new task right away: the service may still be winding down the previous one, so the UI has to wait for it to finish before handing over
        compose.runOnUiThread { assertTrue(vm.send("What is the battery level in Settings", anyway)) }
        model.awaitCall() // The scripted model's call numbering continues from the previous task
        model.feed("phone_launch_app", """{"package":"$SETTINGS"}""", say = "Open Settings")
        model.awaitCall()
        model.answer("Script demo: battery info is under “Settings › Battery”.")
        awaitState { it is TaskState.Succeeded }
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithContentDescription("Source", substring = true).fetchSemanticsNodes().isNotEmpty())
        // The cancelled question and the completed question each have one "See how it went"
        assertEquals(2, compose.onAllNodesWithContentDescription("See how it went").fetchSemanticsNodes().size)
        shot("07-done")

        // Drawer: tap "Menu" to open it (when the drawer is closed, Back is handed to the system and no longer counts as opening the menu); the drawer keeps only the main line: search, projects, recent conversations, settings
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("drawer").assertIsDisplayed()
        compose.onNodeWithTag("drawer-search").assertIsDisplayed()
        compose.onNodeWithText("Projects").assertIsDisplayed()
        compose.onNodeWithText("Recent").assertIsDisplayed()
        compose.onNodeWithText("Settings").assertIsDisplayed()
        shot("08-drawer")
    }

    @Test
    fun sentTurnIsVisibleAtTheTailOfALongConversation() {
        val store = ConversationStore(context)
        val id = store.newConversation()
        repeat(30) { i ->
            store.append(id, Turn("Old question $i", "Old answer $i\n" + "This is history text that fills the long conversation viewport.\n".repeat(8), "succeeded"), emptyList())
        }
        compose.runOnUiThread { vm.openConversation(id) }
        compose.waitUntil(5_000) { vm.ui.value.conversationId == id && vm.ui.value.exchanges.size == 30 }
        compose.waitForIdle()

        val message = "The newly sent turn must show right away"
        compose.runOnUiThread { assertTrue(vm.send(message, anyway)) }
        compose.waitUntil(5_000) { vm.ui.value.exchanges.size == 31 }
        // Not enough to only assertExists: the regression is exactly that the new row exists but is left outside the viewport by the old layout row count.
        compose.onNodeWithText(message).assertIsDisplayed()
    }

    /** The attach button appears only when the sandbox is not "unsupported on this device" (not installed, installing, broken can all still be installed or repaired). */
    @Test
    fun attachButtonHiddenOnlyWhenSandboxUnsupported() {
        val unsupported = SandboxState.get(context).status.value is SandboxStatus.Unsupported
        compose.waitForIdle()
        val nodes = compose.onAllNodesWithContentDescription("Add attachment").fetchSemanticsNodes()
        assertEquals("sandbox unsupported=$unsupported", !unsupported, nodes.isNotEmpty())
    }

    /** The file card shows name and size; tapping a text file opens the in-App viewer page (no longer handed to a system App chooser), the file content is visible, and Back returns to the conversation. */
    @Test
    fun fileCardOpens() {
        val ws = SandboxDirs(context).workspace(WorkspaceKey.Conversation("card-device-test")).apply { mkdirs() }
        val f = File(ws, "card.txt").apply { writeText("hello") }
        val name = "aira-card-${System.currentTimeMillis()}.txt"
        val card = runBlocking { com.ganguydhrubo.aira.cap.sandbox.AndroidFdSys.gate.openRead(ws, f.name).use { ShareExporter(context).export(it, name) } }
        val store = ConversationStore(context)
        val id = store.newConversation()
        store.append(id, Turn("Export", "All set", "succeeded"), listOf(card))
        try {
            compose.runOnUiThread { vm.openConversation(id) }
            compose.onNodeWithText(card.name).assertExists()
            compose.onNodeWithText(card.name).performClick()
            val shown = pollUntil(5_000) { true.takeIf { onTop(FileViewerActivity::class.java) } }
            assertNotNull("file viewer did not open: ${topResumed(sh("dumpsys activity activities"))}", shown)
            // The viewer page is another Activity, but it is in the same process as the chat page, so its UI can be queried here too: the name is in the top bar, the content is shown as it is
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("viewer.text").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("hello", substring = true, useUnmergedTree = true).assertIsDisplayed()
            shot("file-viewer")
            sh("input keyevent KEYCODE_BACK")
            val back = pollUntil(5_000) { true.takeIf { onTop(MainActivity::class.java) } }
            assertNotNull("back did not return to the chat page", back)
        } finally {
            context.contentResolver.delete(Uri.parse(card.uri), null, null)
            ws.deleteRecursively()
        }
    }

    /** With the parallel switch on: two conversations each run one task, the menu has a small dot, and tapping the other conversation under "Running" in the drawer switches to it. */
    @Test
    fun otherTaskChipSwitches() {
        val flags = FeatureFlags.get(context)
        val prior = flags.speedFlags()
        flags.setSpeed(prior.copy(parallelTasks = true))
        val models = listOf(ScriptedModel().apply { intent = "ACT" }, ScriptedModel().apply { intent = "ACT" })
        // The model factory is not only read when a task starts: a new conversation's title is also fetched in the background once more, in an unknown order. Rotating by count would give the first task the second model;
        // so instead the first model is given until the first task has really asked the model, and the second afterwards (the title question gets a fixed answer from either model)
        val firstStarted = AtomicBoolean(false)
        testTasks.modelFactory = { _, _ -> if (firstStarted.get()) models[1] else models[0] }
        try {
            val first = openTaskConversation()
            compose.runOnUiThread { assertTrue(vm.send("First task", anyway)) }
            assertEquals(1, models[0].awaitCall().number)
            firstStarted.set(true)
            val second = openTaskConversation()
            compose.runOnUiThread { assertTrue(vm.send("Second task", anyway)) }
            assertEquals(1, models[1].awaitCall().number)
            assertTrue(first != second)

            compose.onNodeWithContentDescription("Menu").performClick()
            compose.waitForIdle()
            // "Running" is both a section title and the small text under the other conversation's row: tell them apart by position, the title is above and below it is that row (the title and small text are merged into one clickable node)
            val inDrawer = hasAnyAncestor(hasTestTag("drawer"))
            val other = compose.onNode(hasText("First task") and hasText("Running") and inDrawer)
            other.assertIsDisplayed()
            val header = compose.onNode(hasText("Running") and !hasText("First task") and inDrawer)
            header.assertIsDisplayed()
            val headerTop = header.fetchSemanticsNode().boundsInWindow.top
            val otherTop = other.fetchSemanticsNode().boundsInWindow.top
            assertTrue("running entry not under the Running header: $headerTop vs $otherTop", otherTop > headerTop)
            other.performClick()
            compose.waitForIdle()
            assertEquals(first, vm.ui.value.conversationId)
            assertEquals("First task", vm.ui.value.exchanges.last().goal)
            shot("parallel-drawer")

            models.forEach { it.answer("done") }
            assertNotNull(pollUntil(20_000) { DeviceTaskState.busy.value.takeIf { !it } })
        } finally {
            DeviceTaskState.runs.value.forEach { it.cancel() }
            pollUntil(15_000) { DeviceTaskState.busy.value.takeIf { !it } }
            flags.setSpeed(prior)
        }
    }
}

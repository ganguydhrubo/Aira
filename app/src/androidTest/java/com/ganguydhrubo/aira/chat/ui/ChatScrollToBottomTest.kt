package com.ganguydhrubo.aira.chat.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.settings.Prerequisites
import com.ganguydhrubo.aira.settings.RecommendedTaskStore
import com.ganguydhrubo.aira.takeover.Takeover
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * When scrolling up away from the end on the chat page, a "Back to bottom" frosted-glass round button floats up above the input bar;
 * tapping it scrolls smoothly back to the end (including the case where the last message is taller than one screen) and hides the button; with a small window at the bottom right, it stays clear of it.
 */
@RunWith(AndroidJUnit4::class)
class ChatScrollToBottomTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ConversationStore(File(context.cacheDir, "chat-scroll-test-" + UUID.randomUUID()))
    private val recommendations = RecommendedTaskStore(File(context.cacheDir, "recommendations-" + UUID.randomUUID())).also {
        it.ensureLoaded { emptyList() }
    }

    private val actions = object : TaskActions {
        override fun start(goal: String, conversationId: String) {}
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

    private fun vm(
        taskState: MutableStateFlow<TaskState> = MutableStateFlow(TaskState.Idle),
        screenOpen: MutableStateFlow<Boolean> = MutableStateFlow(false),
    ) = ChatViewModel(
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        taskState,
        MutableStateFlow(Takeover.Stage.None),
        actions,
        store,
        screenOpen = screenOpen,
        io = Dispatchers.Main.immediate,
    )

    private fun show(vm: ChatViewModel, reduceMotion: Boolean = false) {
        compose.setContent {
            AiraTheme {
                ChatScreen(
                    vm,
                    Prerequisites.Check(emptyList()),
                    MutableStateFlow(null),
                    MutableStateFlow(false),
                    reduceMotion = reduceMotion,
                    onOpenDrawer = {},
                    openSettings = {},
                    recommendations = recommendations,
                )
            }
        }
        compose.waitForIdle()
    }

    private fun waitButtonVisible() {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("scroll-to-bottom").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitButtonGone() {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("scroll-to-bottom").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun shortConversationDoesNotShowScrollToBottomButton() {
        store.append("short", Turn("Hello", "Hello, how can I help you?", "succeeded"))
        val vm = vm()
        compose.runOnUiThread { vm.openConversation("short") }
        show(vm)

        compose.onNodeWithText("Hello, how can I help you?").assertIsDisplayed()
        compose.onNodeWithTag("scroll-to-bottom").assertDoesNotExist()
    }

    @Test
    fun scrollingUpShowsButtonAndTappingReturnsToLatestMessage() {
        for (i in 1..20) {
            store.append("long", Turn("Question number $i", "This is the answer content of turn $i, used to fill a long enough conversation history list.", "succeeded"))
        }
        val vm = vm()
        compose.runOnUiThread { vm.openConversation("long") }
        show(vm)

        compose.onNodeWithText("answer content of turn 20", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("scroll-to-bottom").assertDoesNotExist()

        repeat(3) {
            compose.onNodeWithTag("chat-list").performTouchInput { swipeDown() }
        }
        waitButtonVisible()
        compose.onNodeWithContentDescription("Scroll to bottom").assertIsDisplayed().performClick()

        waitButtonGone()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("answer content of turn 20", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("answer content of turn 20", substring = true).assertIsDisplayed()
    }

    @Test
    fun veryLongFinalAnswerScrollsAllTheWayToItsEnd() {
        for (i in 1..5) {
            store.append("tall", Turn("Earlier question $i", "Earlier answer $i", "succeeded"))
        }
        val lines = (1..45).joinToString("\n\n") { "Paragraph $it of long body text: enough extra lines so that the last answer is taller than the whole screen." }
        val finalAnswer = "$lines\n\nFinal line end marker-TAIL_END"
        store.append("tall", Turn("Expand the long answer", finalAnswer, "succeeded"))

        val vm = vm()
        compose.runOnUiThread { vm.openConversation("tall") }
        show(vm)

        repeat(4) {
            compose.onNodeWithTag("chat-list").performTouchInput { swipeDown() }
        }
        waitButtonVisible()
        compose.onNodeWithTag("scroll-to-bottom").performClick()

        waitButtonGone()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("TAIL_END", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("TAIL_END", substring = true).assertIsDisplayed()
    }

    @Test
    fun activePipShiftsButtonAwayFromBottomEndCorner() {
        for (i in 1..15) {
            store.append("pip", Turn("History step $i", "History result $i", "succeeded"))
        }
        val taskState = MutableStateFlow<TaskState>(TaskState.Idle)
        val screenOpen = MutableStateFlow(false)
        val vm = vm(taskState, screenOpen)
        compose.runOnUiThread {
            vm.openConversation("pip")
            vm.send("A running task", Prerequisites.Check(emptyList()))
        }
        taskState.value = TaskState.Running(step = 1, note = "Operating the phone")
        screenOpen.value = true
        show(vm, reduceMotion = true)

        repeat(3) {
            compose.onNodeWithTag("chat-list").performTouchInput { swipeDown() }
        }
        waitButtonVisible()

        val buttonBounds = compose.onNodeWithTag("scroll-to-bottom").getBoundsInRoot()
        val pipNodes = compose.onAllNodesWithTag("pip-window").fetchSemanticsNodes()
        assertTrue("expected pip-window to be displayed", pipNodes.isNotEmpty())
        val pipBounds = compose.onNodeWithTag("pip-window").getBoundsInRoot()
        assertTrue(
            "expected scroll-to-bottom ($buttonBounds) to stay left of bottom-end pip ($pipBounds)",
            buttonBounds.right <= pipBounds.left || buttonBounds.bottom <= pipBounds.top,
        )
    }
}

package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.EnglishUi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.settings.Prerequisites
import com.ganguydhrubo.aira.takeover.Takeover
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Sidebar search: typing a word from the title or from the body lists the conversation; after clearing, the entry and the original list come back; tapping a result opens that conversation.
 * It does not need the task environment of a real device.
 */
@RunWith(AndroidJUnit4::class)
class ChatSearchTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ConversationStore(File(context.cacheDir, "chat-search-test-" + UUID.randomUUID()))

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

    private fun vm() = ChatViewModel(
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        MutableStateFlow(TaskState.Idle), MutableStateFlow(Takeover.Stage.None), actions, store,
        io = Dispatchers.Main.immediate,
    )

    private fun show(vm: ChatViewModel) {
        compose.setContent {
            ChatWithDrawer(
                vm, Prerequisites.Check(emptyList()), reduceMotion = true,
                conversations = { store.list() }, conversationChanges = store.changes, conversationTitle = store::title,
                search = store.search,
                onSettings = {}, reopen = true,
            ) { open ->
                ChatScreen(vm, Prerequisites.Check(emptyList()), MutableStateFlow(null), MutableStateFlow(false), reduceMotion = true,
                    onOpenDrawer = open, openSettings = {})
            }
        }
        compose.waitForIdle()
    }

    private fun awaitRow(title: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("conversation-row") and hasText(title)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun searchesTitleAndBodyClearsAndOpensTheResult() {
        store.append("a", Turn("Book tickets", "The verification code keeps failing", "failed"))
        store.append("b", Turn("Check the weather", "Sunny tomorrow", "succeeded"))
        val vm = vm()
        show(vm)

        // Title hit
        compose.onNodeWithTag("drawer-search").performClick().performTextInput("Book tickets")
        awaitRow("Book tickets")
        compose.onNodeWithText("Search results").assertExists()

        // Body hit: the title is "Book tickets", and what is searched is a word in the answer
        compose.onNodeWithTag("drawer-search").performTextReplacement("verification code")
        awaitRow("Book tickets")
        compose.onNode(hasTestTag("conversation-row") and hasText("Book tickets"))
            .assert(hasText("verification code", substring = true))

        // Nothing at all
        compose.onNodeWithTag("drawer-search").performTextReplacement("no such word")
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("No chats match “no such word”").fetchSemanticsNodes().isNotEmpty()
        }

        // Cleared: the entry comes back, and the clear button of the search box disappears
        compose.onNodeWithTag("drawer-search-clear").performClick()
        compose.onNodeWithTag("drawer-search-clear").assertDoesNotExist()
        compose.onNodeWithContentDescription("New chat").assertExists()

        // Search for another conversation and tap the result to open it
        compose.onNodeWithTag("drawer-search").performTextReplacement("weather")
        awaitRow("Check the weather")
        compose.onNode(hasTestTag("conversation-row") and hasText("Check the weather")).performClick()
        compose.waitUntil(5_000) { vm.ui.value.conversationId == "b" }
    }
}

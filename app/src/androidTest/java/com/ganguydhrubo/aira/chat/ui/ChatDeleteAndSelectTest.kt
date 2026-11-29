package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.EnglishUi
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.chat.DeleteImpact
import com.ganguydhrubo.aira.core.agent.QuoteMessage
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.settings.Prerequisites
import com.ganguydhrubo.aira.settings.RecommendedTaskStore
import com.ganguydhrubo.aira.takeover.Takeover
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Long-pressing a conversation in the side drawer opens a menu in place (pin, rename, delete; tap outside to close): delete asks first, deletes, and the list updates at once; after a rename the list shows the new name; a pinned chat moves to the top with a pin.
 * Also on the chat page, long-pressing an answer or the user's own words opens copy / quote / select text: after selecting text it can be selected, and the quote is sent with the next message. Does not need a real device task environment.
 */
@RunWith(AndroidJUnit4::class)
class ChatDeleteAndSelectTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ConversationStore(File(context.cacheDir, "chat-delete-test-" + UUID.randomUUID()))
    private val recommendations = RecommendedTaskStore(File(context.cacheDir, "recommendations-" + UUID.randomUUID())).also {
        it.ensureLoaded { emptyList() }
    }
    private val removed = mutableListOf<String>()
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

    private fun vm(impact: DeleteImpact = DeleteImpact(runningTask = false, schedules = 0), parallel: Boolean = false, attachments: Boolean = false) = ChatViewModel(
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        MutableStateFlow(TaskState.Idle), MutableStateFlow(Takeover.Stage.None), actions, store,
        deletionImpact = { impact },
        removeConversation = { removed += it; store.delete(it) },
        branchTitle = { it + " · branch" },
        parallelFlag = { parallel }, sandboxReady = MutableStateFlow(attachments),
        io = Dispatchers.Main.immediate,
    )

    private fun show(vm: ChatViewModel, drawerOpen: Boolean) {
        compose.setContent {
            ChatWithDrawer(
                vm, Prerequisites.Check(emptyList()), reduceMotion = true,
                conversations = { store.list() }, conversationChanges = store.changes, conversationTitle = store::title,
                onSettings = {}, reopen = drawerOpen,
            ) { open ->
                ChatScreen(vm, Prerequisites.Check(emptyList()), MutableStateFlow(null), MutableStateFlow(false), reduceMotion = true,
                    onOpenDrawer = open, openSettings = {}, recommendations = recommendations)
            }
        }
        compose.waitForIdle()
    }

    @Test fun typingNewDraftKeepsFocusAndBothDraftsCanBeReopenedFromTheDrawer() {
        val vm = vm()
        show(vm, drawerOpen = false)
        compose.onNodeWithTag("composer-field").performClick().performTextInput("First draft")
        compose.onNodeWithTag("composer-field").assertIsFocused()
        compose.onNode(hasContentDescription("New chat") and hasAnyAncestor(hasTestTag("drawer")).not()).performClick()
        compose.onNodeWithTag("composer-field").assert(hasText(""))
        compose.onNodeWithTag("composer-field").performTextReplacement("Second draft")
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.onNode(hasTestTag("conversation-row") and hasText("First draft")).performClick()
        compose.onNodeWithTag("composer-field").assertTextContains("First draft")
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.onNode(hasTestTag("conversation-row") and hasText("Second draft")).performClick()
        compose.onNodeWithTag("composer-field").assertTextContains("Second draft")
        assertTrue(started.isEmpty())
    }

    @Test fun parallelConversationSwitchRestoresTextAttachmentAndQuoteTogether() {
        store.append("a", Turn("Weather", "Sunny", "succeeded"))
        store.append("b", Turn("Book tickets", "All set", "succeeded"))
        val vm = vm(parallel = true, attachments = true)
        compose.runOnUiThread { vm.openConversation("a") }
        show(vm, drawerOpen = false)
        compose.onNodeWithTag("composer-field").performTextReplacement("Plan for next week")
        compose.runOnUiThread {
            vm.quote(QuoteMessage.From.Aira, "Sunny")
            vm.attach(listOf("content://test/plan.pdf"))
        }
        compose.waitForIdle()
        compose.onNodeWithText("plan.pdf").assertExists()
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("drawer"))).performScrollToNode(hasText("Book tickets"))
        compose.onNode(hasTestTag("conversation-row") and hasText("Book tickets")).performClick()
        compose.onNodeWithTag("composer-field").assert(hasText(""))
        compose.onNodeWithText("plan.pdf").assertDoesNotExist()
        compose.onNodeWithTag("composer-field").performTextReplacement("Weekend train tickets")
        compose.onNodeWithContentDescription("Menu").performClick()
        compose.onNode(hasTestTag("conversation-row") and hasText("Weather")).performClick()
        compose.onNodeWithTag("composer-field").assertTextContains("Plan for next week")
        compose.onNodeWithText("plan.pdf").assertExists()
        compose.onNodeWithContentDescription("Remove quote").assertExists()
        compose.onNodeWithContentDescription(AttachCopy.ADD).assertExists()
        assertTrue(started.isEmpty())
    }

    @Test fun savedStateRestoresConversationTextsIntoARecreatedModel() {
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(compose)
        var current: ChatViewModel? = null
        restoration.setContent {
            val model = androidx.compose.runtime.remember { vm() }
            current = model
            ChatScreen(model, Prerequisites.Check(emptyList()), MutableStateFlow(null), MutableStateFlow(false),
                reduceMotion = true, onOpenDrawer = {}, openSettings = {}, recommendations = recommendations)
        }
        compose.runOnIdle { current!!.openConversation("a") }
        compose.onNodeWithTag("composer-field").performTextReplacement("A preserved")
        compose.runOnIdle { current!!.openConversation("b") }
        compose.onNodeWithTag("composer-field").performTextReplacement("B preserved")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("composer-field").assertTextContains("B preserved")
        compose.runOnIdle { current!!.openConversation("a") }
        compose.onNodeWithTag("composer-field").assertTextContains("A preserved")
    }

    @Test fun longPressARowAsksThenDeletes() {
        store.append("a", Turn("Check the weather", "Sunny", "succeeded"))
        store.setTitle("a", "Weather")
        store.append("b", Turn("Book tickets", "All set", "succeeded"))
        val vm = vm(DeleteImpact(runningTask = true, schedules = 2))
        show(vm, drawerOpen = true)

        compose.onNodeWithText("Weather").performTouchInput { longClick() }
        compose.onNodeWithTag("drawer-menu-delete").performClick()
        compose.onNodeWithText("Delete this chat?").assertExists()
        val body = compose.onNodeWithTag("delete-conversation-body").fetchSemanticsNode().config
            .getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.joinToString { it.text }.orEmpty()
        assertTrue(body, "Weather" in body && "stopped" in body && "2" in body && "kept" in body)

        // Cancel: nothing is deleted
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertTrue(removed.isEmpty())

        compose.onNodeWithText("Weather").performTouchInput { longClick() }
        compose.onNodeWithTag("drawer-menu-delete").performClick()
        compose.onNodeWithTag("confirm-delete-conversation").performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) { removed.isNotEmpty() }
        assertEquals(listOf("a"), removed)
        assertEquals(0, compose.onAllNodesWithText("Weather").fetchSemanticsNodes().size)
        compose.onNodeWithText("Book tickets").assertExists()
    }

    /** Multi-select bulk delete: enter from the top "Select", tick rows / select all, the bottom shows how many are selected; the confirm dialog says how many are deleted and how many tasks stop; after deleting only the unselected remain in the list. */
    @Test fun selectModeDeletesSeveralChatsAtOnce() {
        listOf("a" to "Weather", "b" to "Book tickets", "c" to "Weekly report").forEach { (id, title) ->
            store.append(id, Turn("Tell me about $title", "OK", "succeeded"))
            store.setTitle(id, title)
        }
        val vm = vm(DeleteImpact(runningTask = true, schedules = 2))
        show(vm, drawerOpen = true)

        // Upstream moved the multi-select entry into the conversation long-press menu, which selects that conversation by default.
        compose.onNodeWithText("Weather").performTouchInput { longClick() }
        compose.onNodeWithTag("drawer-menu-select").performClick()
        compose.onNodeWithText("1 selected").assertExists()
        compose.onNode(hasTestTag("conversation-row") and hasText("Weather")).performClick()
        compose.waitForIdle()
        // A checkbox appears at the left of each row; tapping a row ticks it and no longer opens the conversation
        compose.onAllNodesWithTag("conversation-check", useUnmergedTree = true).assertCountEquals(3)
        compose.onNodeWithText("0 selected").assertExists()
        compose.onNodeWithTag("drawer-delete-selected").assertIsNotEnabled()

        // Select all / clear all
        compose.onNodeWithTag("drawer-select-all").performClick()
        compose.onNodeWithText("3 selected").assertExists()
        compose.onNodeWithTag("drawer-select-all").performClick()
        compose.onNodeWithText("0 selected").assertExists()

        // Tick two
        compose.onNode(hasTestTag("conversation-row") and hasText("Weather")).performClick()
        compose.onNode(hasTestTag("conversation-row") and hasText("Weekly report")).performClick()
        compose.onNodeWithText("2 selected").assertExists()

        compose.onNodeWithTag("drawer-delete-selected").performClick()
        compose.onNodeWithText("Delete selected chats?").assertExists()
        val body = compose.onNodeWithTag("delete-many-conversation-body").fetchSemanticsNode().config
            .getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.joinToString { it.text }.orEmpty()
        assertTrue(body, "2" in body && "stopped" in body && "4" in body && "kept" in body)

        // Cancel: nothing is deleted, and it stays in multi-select
        compose.onNodeWithTag("dismiss-delete-many-conversation").performClick()
        compose.waitForIdle()
        assertTrue(removed.isEmpty())
        compose.onNodeWithText("2 selected").assertExists()

        compose.onNodeWithTag("drawer-delete-selected").performClick()
        compose.onNodeWithTag("confirm-delete-many-conversation").performClick()
        compose.waitUntil(5_000) { removed.size == 2 }
        assertEquals(setOf("a", "c"), removed.toSet())
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText("Weather").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Weekly report").fetchSemanticsNodes().size)
        compose.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("drawer"))).performScrollToNode(hasText("Book tickets"))
        compose.onNodeWithText("Book tickets").assertExists()
        // After deleting, multi-select exits automatically
        compose.onNodeWithTag("drawer-select-bar").assertDoesNotExist()
        compose.onNodeWithTag("drawer-select-cancel").assertDoesNotExist()
        compose.onNode(hasTestTag("conversation-row") and hasText("Book tickets")).performClick()
        compose.waitUntil(5_000) { vm.ui.value.conversationId == "b" }
    }

    /** Long-press opens a menu in place: the lifted row (still the same title) and three items pin, rename, delete; just opening the menu changes nothing. */
    @Test fun longPressShowsTheThreeActions() {
        store.append("a", Turn("Check the weather", "Sunny", "succeeded"))
        store.setTitle("a", "Weather")
        show(vm(), drawerOpen = true)

        compose.onNodeWithText("Weather").performTouchInput { longClick() }
        compose.onNodeWithTag("drawer-menu").assertExists()
        compose.onNodeWithTag("drawer-menu-pin").assert(hasText("Pin"))
        compose.onNodeWithTag("drawer-menu-rename").assert(hasText("Rename"))
        compose.onNodeWithTag("drawer-menu-delete").assert(hasText("Delete"))
        compose.onNodeWithText("Unpin").assertDoesNotExist()
        // While the menu is open the content behind it is hidden from accessibility, only the lifted row remains
        assertEquals(1, compose.onAllNodesWithText("Weather").fetchSemanticsNodes().size)
        assertEquals("Weather", store.title("a"))
        assertEquals(null, store.pinnedAt("a"))
    }

    /** Tapping outside the menu closes it and changes nothing; the row in the side drawer is still there. */
    @Test fun tappingOutsideClosesTheMenu() {
        store.append("a", Turn("Check the weather", "Sunny", "succeeded"))
        store.setTitle("a", "Weather")
        show(vm(), drawerOpen = true)

        compose.onNodeWithText("Weather").performTouchInput { longClick() }
        compose.onNodeWithTag("drawer-menu-pin").assertExists()
        // Bottom right: the menu is attached to the left below the row, so it cannot be hit
        compose.onNodeWithTag("drawer-menu").performTouchInput { click(percentOffset(0.95f, 0.95f)) }
        compose.waitForIdle()
        compose.onNodeWithTag("drawer-menu").assertDoesNotExist()
        compose.onNodeWithTag("drawer-menu-pin").assertDoesNotExist()
        compose.onNodeWithText("Weather").assertExists()
        assertTrue(removed.isEmpty())
        assertEquals("Weather", store.title("a"))
        assertEquals(null, store.pinnedAt("a"))
    }

    /** Rename: the input shows the current title, replace it with a new one and save; the list changes name at once and what is stored is also the new one. */
    @Test fun renameUpdatesTheRow() {
        store.append("a", Turn("Check the weather", "Sunny", "succeeded"))
        store.setTitle("a", "Weather")
        show(vm(), drawerOpen = true)

        compose.onNodeWithText("Weather").performTouchInput { longClick() }
        compose.onNodeWithTag("drawer-menu-rename").performClick()
        compose.onNodeWithTag("rename-conversation-field").assert(hasText("Weather"))
        compose.onNodeWithTag("rename-conversation-field").performTextReplacement("   ")
        compose.onNodeWithTag("confirm-rename-conversation").assertIsNotEnabled()
        compose.onNodeWithTag("rename-conversation-field").performTextReplacement("Shanghai trip")
        compose.onNodeWithTag("confirm-rename-conversation").performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Shanghai trip").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, compose.onAllNodesWithText("Weather").fetchSemanticsNodes().size)
        assertEquals("Shanghai trip", store.title("a"))
        // A title generated later does not overwrite it
        assertTrue(!store.setTitle("a", "Weather"))
    }

    /** Pin: moves to the top of the "Pinned" section with a pin; unpin returns it to "Recent". */
    @Test fun pinMovesTheRowToTheTop() {
        store.append("a", Turn("Check the weather", "Sunny", "succeeded"))
        store.setTitle("a", "Weather")
        store.append("b", Turn("Book tickets", "All set", "succeeded"))
        show(vm(), drawerOpen = true)
        compose.onAllNodesWithTag("conversation-pin", useUnmergedTree = true).assertCountEquals(0)

        compose.onNodeWithText("Weather").performTouchInput { longClick() }
        compose.onNodeWithTag("drawer-menu-pin").assert(hasText("Pin")).performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("conversation-pin", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("Pinned").assertExists()
        compose.onAllNodesWithTag("conversation-row")[0].assert(hasText("Weather"))
        assertTrue(store.pinnedAt("a") != null)

        compose.onNodeWithText("Weather").performTouchInput { longClick() }
        compose.onNodeWithTag("drawer-menu-pin").assert(hasText("Unpin")).performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("conversation-pin", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Pinned").assertDoesNotExist()
        assertEquals(null, store.pinnedAt("a"))
    }

    // Long-press a message to open the menu; after choosing "Select text" that message switches back to the system long-press selection, and the drawer does not open
    @Test fun answerAndUserTextAreSelectableFromTheMenu() {
        store.append("s", Turn("How is the weather today?", "Shanghai today is **sunny**, see [weather](https://example.com)", "succeeded"))
        val vm = vm()
        compose.runOnUiThread { vm.openConversation("s") }
        show(vm, drawerOpen = false)

        compose.onNode(hasText("Shanghai today", substring = true) and hasAnyAncestor(hasTestTag("selectable-answer"))).assertDoesNotExist()
        compose.onNodeWithText("Shanghai today", substring = true).performTouchInput { longClick() }
        compose.onNodeWithTag("message-menu-select").assert(hasText("Select text")).performClick()
        compose.waitForIdle()
        val answer = compose.onNode(hasText("Shanghai today", substring = true) and hasAnyAncestor(hasTestTag("selectable-answer")))
        answer.assertExists()
        answer.performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("message-menu").assertDoesNotExist()
        compose.onNodeWithTag("drawer").assertIsNotDisplayed()

        compose.onNodeWithText("How is the weather today?").performTouchInput { longClick() }
        compose.onNodeWithTag("message-menu-select").performClick()
        compose.waitForIdle()
        compose.onNode(hasText("How is the weather today?") and hasAnyAncestor(hasTestTag("selectable-user"))).assertExists()
    }

    // Long-press an answer and choose "Quote": a small quote strip appears above the input, write a line and send it, the quote goes to the task with that line and the strip disappears; the quoted message is shown above the bubble
    @Test fun longPressQuoteThenSend() {
        store.append("q", Turn("How is the weather today?", "Shanghai today is **sunny**", "succeeded"))
        val vm = vm()
        compose.runOnUiThread { vm.openConversation("q") }
        show(vm, drawerOpen = false)

        compose.onNodeWithText("Shanghai today is sunny").performTouchInput { longClick() }
        compose.onNodeWithTag("message-menu-copy").assert(hasText("Copy"))
        compose.onNodeWithTag("message-menu-quote").assert(hasText("Quote")).performClick()
        compose.waitForIdle()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("message-menu").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("quote-chip").assertExists()

        compose.onNodeWithTag("composer-field").performTextReplacement("What about tomorrow?")
        compose.onNodeWithContentDescription("Send").performClick()
        compose.waitForIdle()
        assertEquals(listOf("> [Quoting your earlier reply]\n> Shanghai today is sunny\n\nWhat about tomorrow?"), started)
        compose.onNodeWithTag("quote-chip").assertDoesNotExist()
        compose.onNodeWithTag("sent-quote").assertExists()

        // × removes the quote
        compose.runOnUiThread { vm.quote(QuoteMessage.From.You, "How is the weather today?") }
        compose.onNodeWithContentDescription("Remove quote").performClick()
        compose.onNodeWithTag("quote-chip").assertDoesNotExist()
    }

    // Long-press a finished answer and choose "Branch from here": copies up to and including this turn, switches to the new conversation, the title gets a suffix, the original conversation is unchanged
    @Test fun branchFromAnAnswerOpensTheCopiedChat() {
        store.append("s", Turn("How is the weather today?", "Shanghai today is sunny", "succeeded"))
        store.append("s", Turn("What about tomorrow?", "Cloudy tomorrow", "succeeded"))
        val vm = vm()
        compose.runOnUiThread { vm.openConversation("s") }
        show(vm, drawerOpen = false)

        compose.onNodeWithText("Cloudy tomorrow").performTouchInput { longClick() }
        compose.onNodeWithTag("message-menu-branch").assert(hasText("Branch from here")).performClick()
        compose.waitUntil(10_000) { vm.ui.value.conversationId != "s" }
        val branch = vm.ui.value.conversationId
        assertNotNull(branch)
        assertEquals(listOf("How is the weather today?", "What about tomorrow?"), store.turns(branch!!).map { it.userText })
        assertEquals("How is the weather today? · branch", store.title(branch))
        assertEquals(store.branchOrigin(branch)?.parentId, "s")
        assertEquals(listOf("How is the weather today?", "What about tomorrow?"), vm.ui.value.exchanges.map { it.goal })
        // The original conversation still has two turns
        assertEquals(2, store.turns("s").size)
    }

    // Long-press your own words and choose "Ask again from here": copies the turns before this one, the input is prefilled with the original words, nothing is sent automatically
    @Test fun retryFromAUserMessagePrefillsTheNewChat() {
        store.append("s", Turn("How is the weather today?", "Shanghai today is sunny", "succeeded"))
        store.append("s", Turn("What about tomorrow?", "Cloudy tomorrow", "succeeded"))
        val vm = vm()
        compose.runOnUiThread { vm.openConversation("s") }
        show(vm, drawerOpen = false)

        compose.onNodeWithText("What about tomorrow?").performTouchInput { longClick() }
        compose.onNodeWithTag("message-menu-branch-retry").assert(hasText("Ask again from here")).performClick()
        compose.waitUntil(10_000) { vm.ui.value.conversationId != "s" }
        val branch = vm.ui.value.conversationId
        assertNotNull(branch)
        assertEquals(listOf("How is the weather today?"), store.turns(branch!!).map { it.userText })
        assertEquals(false, store.branchOrigin(branch)?.afterTurn)
        compose.onNodeWithTag("composer-field").assertTextContains("What about tomorrow?")
    }
}

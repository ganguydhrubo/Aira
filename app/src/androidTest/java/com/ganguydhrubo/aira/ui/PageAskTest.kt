package com.ganguydhrubo.aira.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.browser.PageAskMode
import com.ganguydhrubo.aira.browser.UserBrowser
import com.ganguydhrubo.aira.capsule.CapsuleModel
import com.ganguydhrubo.aira.capsule.CapsuleRun
import com.ganguydhrubo.aira.capsule.ChatThread
import com.ganguydhrubo.aira.capsule.ThreadItem
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.task.TaskGate
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.ganguydhrubo.aira.browser.ui.PageAskBar
import com.ganguydhrubo.aira.browser.ui.PageAskCopy
import com.ganguydhrubo.aira.browser.ui.PageAskOverlay
import com.ganguydhrubo.aira.browser.ui.PageChat
import com.ganguydhrubo.aira.chat.ui.ConversationRowContent
import com.ganguydhrubo.aira.chat.ui.DrawerConversation

/**
 * The several looks of the "Ask Aira" block on a browser page: the usual input bar -> the half-screen panel while working (glowing edge, steps, stop) -> a small card after you act on the page,
 * with a "Continue" strip on top; when Aira asks you, the panel opens by itself. It does not run tasks and is given the state directly.
 */
@RunWith(AndroidJUnit4::class)
class PageAskTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createComposeRule()

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var chat: PageChat
    private val model = CapsuleModel()

    private fun card(state: TaskState) = model.cardRunOf(CapsuleRun("run-1", "conv-1", state, goal = "Pick the best reviewed one", onScreen = true))
    private val thread = ChatThread(listOf(ThreadItem.User("u0", "Pick the best reviewed one"), ThreadItem.Answer("a0", "OK, let me look at this page first.")))

    private fun start() {
        compose.setContent {
            AiraTheme {
                val scope = rememberCoroutineScope()
                chat = remember { PageChat(ctx, UserBrowser.of(ctx), scope) }
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) { PageAskOverlay(chat, site = "shop.example.com", pageTitle = "Noise-cancelling headphones search results") }
                    if (chat.mode == PageAskMode.Bar) PageAskBar(chat)
                }
            }
        }
    }

    @Test
    fun barThenPanelThenPausedCard() {
        start()
        compose.onNodeWithTag("page-ask-bar").assertIsDisplayed()
        compose.onNodeWithText(PageAskCopy.HINT).assertIsDisplayed()

        // The user asked: the panel opens, Aira is working, the edges glow, and the right of the input box is the stop key
        compose.runOnIdle {
            chat.show("conv-1", card(TaskState.Running(2, "", reason = "Tapping \"Add to cart\"")), thread)
            chat.open = true
        }
        compose.onNodeWithTag("page-panel").assertIsDisplayed()
        compose.onNodeWithTag("page-glow").assertExists()
        compose.onNodeWithText(PageAskCopy.FROM_PAGE, substring = true).assertIsDisplayed()
        compose.onNodeWithTag("page-panel-open-chat").assertIsDisplayed()
        compose.onNodeWithText("OK, let me look at this page first.").assertIsDisplayed()
        compose.onNodeWithTag("capsule-stop").assertIsDisplayed()

        // You act on the page: it collapses into a small card, with a "Continue" strip on top, and the glow edge is gone
        compose.runOnIdle { chat.show("conv-1", card(TaskState.Held(TaskGate.paused(TaskGate.USER_ON_PAGE))), thread) }
        compose.onNodeWithTag("page-card").assertIsDisplayed()
        compose.onNodeWithTag("page-paused-banner").assertIsDisplayed()
        compose.onNodeWithTag("page-card-resume").assertIsDisplayed()
        compose.onNodeWithTag("page-glow").assertDoesNotExist()
        compose.onNodeWithTag("page-panel").assertDoesNotExist()
        compose.runOnIdle { assertEquals(PageAskMode.Card, chat.mode) }

        // Tapping the card expands it back into the panel
        compose.onNodeWithTag("page-card").performClick()
        compose.onNodeWithTag("page-panel").assertIsDisplayed()
        compose.onNodeWithTag("page-panel-collapse").performClick()
        compose.onNodeWithTag("page-card").assertIsDisplayed()
    }

    @Test
    fun questionOpensThePanelAndEndedRunReturnsToTheBar() {
        start()
        compose.runOnIdle { chat.show("conv-1", card(TaskState.Running(1, "")), thread) }
        compose.onNodeWithTag("page-card").assertIsDisplayed()
        compose.runOnIdle { chat.show("conv-1", card(TaskState.WaitingInput("Which color?", listOf("Midnight black", "Cloud white"))), thread) }
        compose.onNodeWithTag("page-panel").assertIsDisplayed()
        compose.onNodeWithText("Midnight black").assertIsDisplayed()
        // Ended and collapsed: back to the input bar
        compose.runOnIdle {
            chat.show("conv-1", card(TaskState.Succeeded("Added")), thread)
            chat.open = false
        }
        compose.onNodeWithTag("page-ask-bar").assertIsDisplayed()
    }

    /** A conversation in the sidebar that started from a page: a small "Web page" label after the title, and a line below with the site; other conversations do not have it. */
    @Test
    fun drawerRowShowsTheWebTagAndSite() {
        compose.setContent {
            AiraTheme {
                Column {
                    ConversationRowContent(DrawerConversation("a", "Pick noise-cancelling headphones", "", false, false, true, site = "shop.example.com"))
                    ConversationRowContent(DrawerConversation("b", "Alarm for tomorrow morning", "", false, false, true))
                }
            }
        }
        compose.onNodeWithTag("conversation-web").assertIsDisplayed()
        compose.onNodeWithText(PageAskCopy.WEB).assertIsDisplayed()
        compose.onNodeWithText("shop.example.com").assertIsDisplayed()
        compose.onNodeWithText("Alarm for tomorrow morning").assertIsDisplayed()
        compose.onAllNodesWithTag("conversation-web").assertCountEquals(1)
    }
}

package com.ganguydhrubo.aira.capsule

import com.ganguydhrubo.aira.EnglishUi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.performTouchInput
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.task.ConfirmationCopy
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CapsuleCardContentTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val actions = object : CardActions {
        override fun collapse() { calls += "collapse" }
        override fun stop(runKey: String) { calls += "stop $runKey" }
        override fun takeOver(runKey: String) { calls += "takeOver $runKey" }
        override fun resume(runKey: String) { calls += "resume $runKey" }
        override fun answer(runKey: String, text: String) { calls += "answer $runKey $text" }
        override fun approve(runKey: String, requestKey: Int) { calls += "approve $runKey $requestKey" }
        override fun decline(runKey: String, requestKey: Int) { calls += "decline $runKey $requestKey" }
        override fun openAira(conversationId: String) { calls += "open $conversationId" }
        override fun zoom(on: Boolean) { calls += "zoom $on" }
        override fun openInput() { calls += "openInput" }
        override fun draft(text: String) { calls += "draft $text" }
        override fun send() { calls += "send" }
        override fun freshChat(fresh: Boolean) { calls += "fresh $fresh" }
        override fun loadEarlier() { calls += "earlier" }
        override fun captureScreen() { calls += "capture" }
        override fun dropScreen() { calls += "drop" }
        override fun hideCapsule() { calls += "hide" }
        override fun setFollowUpMode(mode: com.ganguydhrubo.aira.chat.ui.FollowUpMode) { calls += "mode:$mode" }
        override fun askQuit() { calls += "askQuit" }
        override fun cancelQuit() { calls += "cancelQuit" }
        override fun quit() { calls += "quit" }
        override fun teach() { calls += "teach" }
        override fun voiceChat() { calls += "voiceChat" }
    }

    private fun run(key: String, state: TaskState, kind: CapsuleKind, line: String = "", startedAt: Long? = null, ahead: Int = 0) =
        CardRun(CapsuleRun(key, "c-$key", state, goal = "Buy two tubes of toothpaste"), kind, line, startedAt, ahead)

    private fun detail(r: CardRun) = CardView.Detail(r, CapsuleCards.content(r))

    private fun show(card: CardView, preview: Bitmap? = null, zoomed: Boolean = false, thread: ChatThread? = null, input: CardInputUi = CardInputUi()) {
        compose.setContent {
            AiraTheme(dark = false, reduceMotion = true) {
                androidx.compose.runtime.CompositionLocalProvider(com.ganguydhrubo.aira.chat.ui.LocalScreenShots provides shots) {
                    CapsuleCard(card, preview, zoomed, actions, { if (it == null) null else "0:23" }, thread = thread, height = 420.dp, input = input)
                }
            }
        }
    }

    /** Fake screen store: s1 is one screen of the Settings page, s2 is a page that does not allow screenshots. */
    private val at = java.time.LocalDateTime.of(2026, 10, 28, 19, 42).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val shots = com.ganguydhrubo.aira.chat.ui.ScreenShots { _, id ->
        when (id) {
            "s1" -> com.ganguydhrubo.aira.chat.ui.ShownScreen(com.ganguydhrubo.aira.core.screen.user.UserScreen("s1", at, "com.android.settings", "Settings"),
                Bitmap.createBitmap(90, 200, Bitmap.Config.ARGB_8888).asImageBitmap())
            "s2" -> com.ganguydhrubo.aira.chat.ui.ShownScreen(com.ganguydhrubo.aira.core.screen.user.UserScreen("s2", at, "com.example.bank", "Bank", blocked = true), null)
            else -> null
        }
    }

    private fun idleThread(vararg userTexts: String) = CapsuleThreads.build(
        userTexts.mapIndexed { i, t -> PastTurn(com.ganguydhrubo.aira.core.agent.Turn(t, "Got it", "succeeded", runId = "r$i")) },
        CapsuleThreads.PAGE, emptyList(),
    )

    private fun footerTextLayout(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single()
    }

    private fun assertEightDpVerticalLinkPadding(text: String) {
        val bounds = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot
        val textHeight = footerTextLayout(text).size.height
        assertEquals(with(compose.density) { 16.dp.toPx() }, bounds.height - textHeight, 1f)
    }

    @Test fun shortFooterLinksStayOnOneRow() {
        val primary = "A primary link over sixteen chars"
        compose.setContent {
            AiraTheme(dark = false, reduceMotion = true) {
                Box(Modifier.width(360.dp).testTag("short-footer")) {
                    FooterLinks(actions, primary to { calls += "primary" })
                }
            }
        }

        val first = compose.onNodeWithText(primary).fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithText(CardCopy.HIDE_CAPSULE).fetchSemanticsNode().boundsInRoot
        val separator = compose.onNodeWithText("·").fetchSemanticsNode().boundsInRoot
        val footer = compose.onNodeWithTag("short-footer").fetchSemanticsNode().boundsInRoot
        assertEquals("measured short links stay together despite character count", first.center.y, second.center.y, 1f)
        assertTrue(first.right <= separator.left && separator.right <= second.left)
        assertTrue(first.left >= footer.left && second.right <= footer.right)
        assertEquals(1, footerTextLayout(primary).lineCount)
        assertEquals(1, footerTextLayout(CardCopy.HIDE_CAPSULE).lineCount)
        assertEightDpVerticalLinkPadding(primary)
        assertEightDpVerticalLinkPadding(CardCopy.HIDE_CAPSULE)
        compose.onNodeWithText(primary).performTouchInput { click(center) }
        compose.onNodeWithText(CardCopy.HIDE_CAPSULE).performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(listOf("primary", "hide"), calls) }
    }

    @Test fun longFooterLinksWrapByMeasuredWidth() {
        // Twelve wide glyphs at large font need more width than the narrow card; a character-count rule would keep one row.
        val primary = "WWWWWWWWWWWW"
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                AiraTheme(dark = false, reduceMotion = true) {
                    Box(Modifier.width(220.dp).testTag("long-footer")) {
                        FooterLinks(actions, primary to { calls += "primary" })
                    }
                }
            }
        }

        val first = compose.onNodeWithText(primary).fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithText(CardCopy.HIDE_CAPSULE).fetchSemanticsNode().boundsInRoot
        val footer = compose.onNodeWithTag("long-footer").fetchSemanticsNode().boundsInRoot
        assertTrue("second complete link wraps below the first: $first / $second", first.bottom <= second.top + 1f)
        assertTrue(first.left >= footer.left && first.right <= footer.right)
        assertTrue(second.left >= footer.left && second.right <= footer.right)
        val primaryLayout = footerTextLayout(primary)
        val hideLayout = footerTextLayout(CardCopy.HIDE_CAPSULE)
        assertTrue("primary layout: ${primaryLayout.lineCount} lines, ${primaryLayout.size}", primaryLayout.lineCount > 1)
        assertTrue("primary clipped: ${primaryLayout.lineCount} lines, ${primaryLayout.size}", !primaryLayout.hasVisualOverflow)
        assertEquals(1, hideLayout.lineCount)
        val hideGlyphWidth = hideLayout.getLineRight(0) - hideLayout.getLineLeft(0)
        assertTrue("complete hide label fits its measured link: $hideGlyphWidth / ${hideLayout.size.width}", hideGlyphWidth <= hideLayout.size.width + 1f)
        assertEightDpVerticalLinkPadding(primary)
        assertEightDpVerticalLinkPadding(CardCopy.HIDE_CAPSULE)
        compose.onNodeWithText(primary).performTouchInput { click(center) }
        compose.onNodeWithText(CardCopy.HIDE_CAPSULE).performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(listOf("primary", "hide"), calls) }
    }

    @Test fun threadShowsScreenMessageWithTagAndWords() {
        show(CardView.Chat("c1", title = "t"), thread = idleThread("[[screen:s1]]", "[[screen:s1]]\nIs the third item a trap?", "[[screen:s2]]"))
        val tag = "Your screen right now · Settings · 19:42"
        // The card rests on the latest messages: the second screen (with a note) and the blocked screen are in view, the first screen is above and not laid out yet
        compose.waitUntil(5_000) { compose.onAllNodesWithText(tag, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        compose.onAllNodesWithTag("screen-thumb", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText("Is the third item a trap?", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(com.ganguydhrubo.aira.chat.ui.ScreenCopy.BLOCKED, useUnmergedTree = true).assertIsDisplayed()
        // The message that carries a screen does not show the id line as text
        compose.onAllNodesWithText("[[screen:", substring = true, useUnmergedTree = true).assertCountEquals(0)
        // Scroll up to the first message: only a screen was sent, there is no note bubble
        compose.onNodeWithTag("capsule-thread").performScrollToIndex(0)
        compose.waitUntil(5_000) { compose.onAllNodesWithText(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText(tag, useUnmergedTree = true)[0].assertIsDisplayed()
        compose.onAllNodesWithText("[[screen:", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun cameraButtonLeftOfInputCapturesScreen() {
        show(CardView.Chat("c1", title = "t"), thread = idleThread())
        compose.onNodeWithTag("capsule-camera").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("capture"), calls) }
        val camera = compose.onNodeWithTag("capsule-camera").fetchSemanticsNode().boundsInRoot
        val field = compose.onNodeWithTag("capsule-input").fetchSemanticsNode().boundsInRoot
        assertTrue("The screenshot button is left of the input box", camera.right <= field.left)
    }

    @Test fun attachmentChipShowsScreenAndCanBeSentOrRemoved() {
        val screen = com.ganguydhrubo.aira.core.screen.user.UserScreen("", at, "com.android.settings", "Settings")
        val pending = PendingScreen(com.ganguydhrubo.aira.core.screen.user.CapturedScreen(byteArrayOf(1), screen),
            Bitmap.createBitmap(90, 200, Bitmap.Config.ARGB_8888).asImageBitmap())
        show(CardView.Chat("c1", title = "t"), thread = idleThread(), input = CardInputUi(screen = pending))
        compose.onNodeWithTag("capsule-attachment").assertIsDisplayed()
        compose.onNodeWithText(com.ganguydhrubo.aira.chat.ui.ScreenCopy.TAG, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Settings · 19:42", useUnmergedTree = true).assertIsDisplayed()
        // A screenshot alone, with no text, can be sent directly
        compose.onNodeWithTag("capsule-send").performClick()
        compose.onNodeWithTag("capsule-attachment-remove").performClick()
        compose.runOnIdle { assertEquals(listOf("send", "drop"), calls) }
    }

    @Test fun blockedChipSaysNotCaptured() {
        val screen = com.ganguydhrubo.aira.core.screen.user.UserScreen("", at, "com.example.bank", "Bank", blocked = true)
        show(CardView.Chat("c1", title = "t"), thread = idleThread(),
            input = CardInputUi(screen = PendingScreen(com.ganguydhrubo.aira.core.screen.user.CapturedScreen(null, screen), null)))
        compose.onNodeWithText(com.ganguydhrubo.aira.chat.ui.ScreenCopy.BLOCKED, useUnmergedTree = true).assertIsDisplayed()
    }

    private fun chat(r: CardRun) = CardView.Chat(r.run.conversationId, r, CapsuleCards.content(r))

    /** [n] question-and-answer turns, each answer [lines] lines long. */
    private fun history(n: Int, lines: Int = 1) = CapsuleThreads.build(
        (1..n).map { i -> PastTurn(com.ganguydhrubo.aira.core.agent.Turn("Question  $i", (1..lines).joinToString("\n") { "Answer $i line $it" }, "succeeded", runId = "r$i")) },
        CapsuleThreads.PAGE, emptyList(),
    )

    @Test fun runningShowsStepsElapsedStopAndLink() {
        show(detail(run("a", TaskState.Running(3, "n", "tap"), CapsuleKind.Running, "Searching for toothpaste", startedAt = 0L)))
        compose.onNodeWithText("Buy two tubes of toothpaste").assertIsDisplayed()
        compose.onNodeWithText("Working · 0:23").assertIsDisplayed()
        compose.onNodeWithText("Searching for toothpaste").assertIsDisplayed()
        // Stop sits at the right of the input box (a black stop button), no longer a separate text button
        compose.onAllNodesWithText(CardCopy.STOP).assertCountEquals(0)
        compose.onNodeWithContentDescription(CardCopy.STOP).performClick()
        compose.onNodeWithText(CardCopy.SEE_PROCESS).performClick()
        compose.onNodeWithContentDescription(CardCopy.COLLAPSE).performClick()
        assertEquals(listOf("stop a", "open c-a", "collapse"), calls)
    }

    @Test fun previewShowsAndZooms() {
        val frame = Bitmap.createBitmap(36, 80, Bitmap.Config.ARGB_8888)
        show(detail(run("a", TaskState.Running(3, "n", "tap"), CapsuleKind.Running, "Searching")), preview = frame)
        compose.onNodeWithContentDescription(CardCopy.SCREEN).performClick()
        assertEquals(listOf("zoom true"), calls)
    }

    @Test fun zoomedClosesOnTap() {
        val frame = Bitmap.createBitmap(36, 80, Bitmap.Config.ARGB_8888)
        show(detail(run("a", TaskState.Running(3, "n", "tap"), CapsuleKind.Running, "Searching")), preview = frame, zoomed = true)
        compose.onNodeWithTag("capsule-zoom").performClick()
        assertEquals(listOf("zoom false"), calls)
    }

    @Test fun noPreviewWithoutFrames() {
        show(detail(run("a", TaskState.Running(3, "n", "tap"), CapsuleKind.Running, "Searching")))
        compose.onAllNodesWithTag("capsule-screen").assertCountEquals(0)
    }

    @Test fun takeoverHasTakeOverAndStop() {
        show(detail(run("a", TaskState.WaitingTakeover("payment", "Enter the payment password"), CapsuleKind.NeedTakeover, "Needs you: payment")))
        compose.onNodeWithText("Enter the payment password").assertIsDisplayed()
        compose.onNodeWithText(CardCopy.TAKE_OVER).performClick()
        compose.onNodeWithText(CardCopy.STOP).performClick()
        assertEquals(listOf("takeOver a", "stop a"), calls)
    }

    @Test fun queuedTakeoverCannotTakeOverYet() {
        show(detail(run("a", TaskState.WaitingTakeover("login", "Please sign in"), CapsuleKind.NeedTakeover, "Needs you: sign in", ahead = 1)))
        compose.onNodeWithText(CapsuleCards.QUEUED_AHEAD).assertIsDisplayed()
        compose.onAllNodesWithTag("capsule-card").assertCountEquals(1)
        compose.onNodeWithText(CardCopy.TAKE_OVER).assertDoesNotExist()
    }

    // Only actions that spend money need approval: the card has just "Approve just this once" and "Decline"
    @Test fun confirmOffersOnceOrDecline() {
        val r = run("a", TaskState.Idle, CapsuleKind.NeedConfirm)
        show(CardView.Detail(r, CardContent.Confirm("Needs your OK: place order", "Amount: USD 19.9", 9)))
        compose.onNodeWithText(ConfirmationCopy.NOTE).assertIsDisplayed()
        compose.onNodeWithText(CardCopy.APPROVE_ONCE_ONLY).performClick()
        compose.onNodeWithText(CardCopy.DECLINE).performClick()
        assertEquals(listOf("approve a 9", "decline a 9"), calls)
    }

    @Test fun questionOptionsAnswer() {
        show(detail(run("a", TaskState.WaitingInput("Which one?", listOf("Big one", "Small one")), CapsuleKind.NeedAnswer)))
        compose.onNodeWithText("Small one").performClick()
        assertEquals(listOf("answer a Small one"), calls)
    }

    @Test fun questionInputOpensOnTap() {
        show(detail(run("a", TaskState.WaitingInput("What time do you leave?"), CapsuleKind.NeedAnswer)))
        compose.onNodeWithTag("capsule-input").performClick()
        assertEquals(listOf("openInput"), calls)
    }

    @Test fun openInputTypesAndSends() {
        var ui by mutableStateOf(CardInputUi(open = true))
        val typing = object : CardActions by actions {
            override fun draft(text: String) { ui = ui.copy(draft = text) }
        }
        val card = detail(run("a", TaskState.Running(1, "n"), CapsuleKind.Running, "Searching"))
        compose.setContent {
            AiraTheme(dark = false, reduceMotion = true) { CapsuleCard(card, null, false, typing, { null }, input = ui) }
        }
        compose.onNodeWithTag("capsule-field").performTextInput("Switch to mint flavour")
        compose.onNodeWithContentDescription(CardCopy.SEND).performClick()
        assertEquals("Switch to mint flavour", ui.draft)
        assertEquals(listOf("send"), calls)
    }

    @Test fun keptDraftShowsClosedAndTypingContinuesAtTheEnd() {
        var ui by mutableStateOf(CardInputUi(draft = "Please take this"))
        val typing = object : CardActions by actions {
            override fun draft(text: String) { ui = ui.copy(draft = text) }
        }
        val card = detail(run("a", TaskState.Running(1, "n"), CapsuleKind.Running, "Searching"))
        compose.setContent {
            AiraTheme(dark = false, reduceMotion = true) { CapsuleCard(card, null, false, typing, { null }, input = ui) }
        }
        compose.onNodeWithText("Please take this").assertIsDisplayed()
        ui = ui.copy(open = true)
        compose.onNodeWithTag("capsule-field").performTextInput(" text")
        compose.runOnIdle { assertEquals("Please take this text", ui.draft) }
        // After spoken text is attached from outside, further typing also goes at the end
        ui = ui.withSpoken("and send it to Sam")
        compose.onNodeWithTag("capsule-field").performTextInput(" please")
        compose.runOnIdle { assertEquals("Please take this text and send it to Sam please", ui.draft) }
    }

    @Test fun noInputWhileTakeoverOrConfirm() {
        show(detail(run("a", TaskState.WaitingTakeover("login", "Please sign in"), CapsuleKind.NeedTakeover, "Needs you: sign in")))
        compose.onAllNodesWithTag("capsule-input").assertCountEquals(0)
    }

    @Test fun idleTeachStaysFoldedAboveTheInput() {
        show(CardView.Chat("c1", title = "Buy toothpaste"), thread = history(1))
        compose.onNodeWithText("Teach Aira").assertDoesNotExist()
        val shelf = compose.onNodeWithTag("capsule-teach-shelf").assertIsDisplayed().fetchSemanticsNode()
        val input = compose.onNodeWithTag("capsule-input").fetchSemanticsNode()
        assertTrue("The arrow is above the input bar", shelf.boundsInRoot.bottom <= input.boundsInRoot.top)
        with(compose.density) {
            assertTrue("When folded only a thin arrow strip remains", shelf.boundsInRoot.height <= 32.dp.toPx())
        }
        assertEquals("Show Teach Aira", shelf.config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription])
        compose.onNodeWithTag("capsule-teach-shelf").performClick()
        compose.onNodeWithText("Teach Aira").assertIsDisplayed().performClick()
        assertEquals(listOf("teach"), calls)
        val opened = compose.onNodeWithTag("capsule-teach-shelf").fetchSemanticsNode()
        val inputAfter = compose.onNodeWithTag("capsule-input").fetchSemanticsNode()
        assertEquals("Hide Teach Aira", opened.config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription])
        assertTrue("After expanding the arrow is still above the input bar", opened.boundsInRoot.bottom <= inputAfter.boundsInRoot.top)
        compose.onNodeWithTag("capsule-teach-shelf").performClick()
        compose.onNodeWithText("Teach Aira").assertDoesNotExist()
    }

    @Test fun idleShelfOffersVoiceChat() {
        show(CardView.Chat("c1", title = "Buy toothpaste"), thread = history(1))
        compose.onNodeWithText("Voice chat").assertDoesNotExist()
        compose.onNodeWithTag("capsule-teach-shelf").performClick()
        compose.onNodeWithText("Voice chat").assertIsDisplayed().performClick()
        assertEquals(listOf("voiceChat"), calls)
    }

    @Test fun runningChatDoesNotShowTeachShelf() {
        val r = run("a", TaskState.Running(1, "n"), CapsuleKind.Running)
        show(chat(r), thread = CapsuleThreads.build(emptyList(), CapsuleThreads.PAGE, listOf(r)))
        compose.onAllNodesWithTag("capsule-teach-shelf").assertCountEquals(0)
        compose.onNodeWithText("Teach Aira").assertDoesNotExist()
    }

    @Test fun idleCardContinuesOrStartsFresh() {
        show(CardView.Chat("c1", title = "Buy toothpaste"), thread = history(1))
        compose.onNodeWithText("Continue “Buy toothpaste”").assertIsDisplayed()
        compose.onNodeWithText("Answer 1 line 1").assertIsDisplayed()
        compose.onNodeWithText(CapsuleCards.HINT_START).assertIsDisplayed()
        compose.onNodeWithText(CardCopy.NEW_CHAT).performClick()
        assertEquals(listOf("fresh true"), calls)
    }

    @Test fun heldResumesOnlyWhenResumable() {
        show(detail(run("a", TaskState.Held(com.ganguydhrubo.aira.core.agent.GateReason("x", "Waiting for you to turn on location", resumable = true)), CapsuleKind.Held)))
        compose.onNodeWithText("Waiting for you to turn on location").assertIsDisplayed()
        compose.onNodeWithText(CardCopy.RESUME).performClick()
        assertEquals(listOf("resume a"), calls)
    }

    @Test fun finishedRunIsAChatCardWithItsConversation() {
        val r = run("a", TaskState.Succeeded("Toothpaste ordered"), CapsuleKind.Done)
        val past = listOf(PastTurn(com.ganguydhrubo.aira.core.agent.Turn("Hi", "Hello there", "succeeded", runId = "r0")))
        val thread = CapsuleThreads.build(past, CapsuleThreads.PAGE, listOf(r)) { listOf("Shopping") }
        show(chat(r), thread = thread)
        // The earlier exchange, the line for the App that was operated and the full answer are all there; no steps and no small screen
        // The conversation title is the first message "Hi" and the bubble below is also "Hi": both are present
        compose.onAllNodesWithText("Hi").assertCountEquals(2)
        compose.onNodeWithText("✓ Shopping · Done").assertIsDisplayed()
        compose.onNodeWithText("Toothpaste ordered").assertIsDisplayed()
        compose.onAllNodesWithTag("capsule-screen").assertCountEquals(0)
        compose.onNodeWithText(CapsuleCards.HINT_CONTINUE).assertIsDisplayed()
        compose.onNodeWithText(CardCopy.BACK_TO_AIRA).performClick()
        assertEquals(listOf("open c-a"), calls)
    }

    @Test fun chatInputOpensOnTapAndStreamingChatHasStop() {
        val r = run("a", TaskState.Running(1, "n"), CapsuleKind.Running)
        show(chat(r), thread = CapsuleThreads.build(emptyList(), CapsuleThreads.PAGE, listOf(r)))
        compose.onNodeWithTag("capsule-input").performClick()
        compose.onNodeWithContentDescription(CardCopy.STOP).performClick()
        assertEquals(listOf("openInput", "stop a"), calls)
    }

    @Test fun chatQuestionKeepsItsOptionsPinned() {
        val r = run("a", TaskState.WaitingInput("Which one?", listOf("Big one", "Small one")), CapsuleKind.NeedAnswer)
        show(chat(r), thread = CapsuleThreads.build(emptyList(), CapsuleThreads.PAGE, listOf(r)))
        compose.onNodeWithText("Which one?").assertIsDisplayed()
        compose.onNodeWithText("Small one").performClick()
        assertEquals(listOf("answer a Small one"), calls)
    }

    @Test fun chatOpensAtTheLatestQuestionAndScrollsUpForEarlier() {
        show(CardView.Chat("c1", title = "Question  1"), thread = history(25, lines = 3))
        // On opening, reading starts from the latest question
        compose.onNodeWithText("Question  25").assertIsDisplayed()
        compose.onNodeWithText("Question  20").assertIsNotDisplayed()
        repeat(30) { compose.onNodeWithTag("capsule-thread").performTouchInput { swipeDown() } }
        compose.onNodeWithText("Question  16").assertIsDisplayed()
        // Scrolled to the top: load more earlier turns
        compose.runOnIdle { assertTrue("earlier" in calls) }
    }

    @Test fun longTakeoverScrollsWhileButtonsStay() {
        val body = (1..60).joinToString("\n") { "Line $it" }
        show(detail(run("a", TaskState.WaitingTakeover("login", body), CapsuleKind.NeedTakeover, "Needs you: sign in")))
        // The whole explanation is one text node: judge by height and position. The scroll area is shorter than the full text, swiping up moves the text up, the buttons stay
        val area = compose.onNodeWithTag("capsule-scroll").fetchSemanticsNode()
        val text = compose.onNodeWithText("Line 1", substring = true).fetchSemanticsNode()
        org.junit.Assert.assertTrue("capped: ${area.size.height} < ${text.size.height}", area.size.height < text.size.height)
        val before = text.positionInRoot.y
        repeat(3) { compose.onNodeWithTag("capsule-scroll").performTouchInput { swipeUp() } }
        val after = compose.onNodeWithText("Line 1", substring = true).fetchSemanticsNode().positionInRoot.y
        org.junit.Assert.assertTrue("scrolled: $after < $before", after < before)
        compose.onNodeWithText(CardCopy.TAKE_OVER).assertIsDisplayed()
        compose.onNodeWithText(CardCopy.SEE_PROCESS).assertIsDisplayed()
    }

    @Test fun chatCardIsFixedWhateverTheContent() {
        var card by mutableStateOf<CardView>(chat(run("b", TaskState.Succeeded("All set"), CapsuleKind.Done)))
        var thread by mutableStateOf(history(1))
        compose.setContent {
            AiraTheme(dark = false, reduceMotion = true) { CapsuleCard(card, null, false, actions, { null }, thread = thread, height = 420.dp) }
        }
        compose.onNodeWithTag("capsule-card").assertHeightIsEqualTo(420.dp)
        // However long the exchange, the height is the same and it scrolls inside
        thread = history(10, lines = 8)
        compose.waitForIdle()
        compose.onNodeWithTag("capsule-card").assertHeightIsEqualTo(420.dp)
        // The idle card is the same
        card = CardView.Chat(null)
        thread = ChatThread(emptyList())
        compose.waitForIdle()
        compose.onNodeWithTag("capsule-card").assertHeightIsEqualTo(420.dp)
    }

    @Test fun taskCardWrapsItsContentAndTheChatCardDoesNot() {
        val height = 520.dp
        val frame = Bitmap.createBitmap(36, 80, Bitmap.Config.ARGB_8888)
        val r = run("a", TaskState.Running(3, "n", "tap"), CapsuleKind.Running, "Searching")
        var card by mutableStateOf<CardView>(CardView.Detail(r, CardContent.Working(listOf("Open Shopping", "Search for toothpaste", "Pick the first one"))))
        compose.setContent {
            AiraTheme(dark = false, reduceMotion = true) { CapsuleCard(card, frame, false, actions, { null }, thread = history(1), height = height) }
        }
        val task = compose.onNodeWithTag("capsule-card").fetchSemanticsNode().size.height
        val screen = compose.onNodeWithTag("capsule-screen").fetchSemanticsNode().size.height
        val full = with(compose.density) { height.roundToPx() }
        // Leave room for the guidance and queue controls so this case stays below the cap: the task card wraps its content, the chat card stays fixed
        assertTrue("wraps: $task < $full", task < full)
        assertTrue("fits the preview: $task > $screen", task > screen)
        compose.onNodeWithTag("capsule-screen").assertIsDisplayed()
        compose.onNodeWithText("Pick the first one").assertIsDisplayed()
        // Switch to a chat card: fixed height
        card = chat(run("a", TaskState.Succeeded("All set"), CapsuleKind.Done))
        compose.waitForIdle()
        compose.onNodeWithTag("capsule-card").assertHeightIsEqualTo(height)
    }

    @Test fun longTaskCardIsCappedAndScrollsWhileButtonsStay() {
        val frame = Bitmap.createBitmap(36, 80, Bitmap.Config.ARGB_8888)
        val body = (1..60).joinToString("\n") { "Line $it" }
        show(detail(run("a", TaskState.WaitingTakeover("login", body), CapsuleKind.NeedTakeover, "Needs you: sign in")), preview = frame)
        // However long the explanation, the task card is at most as tall as the chat card, the text scrolls inside, and the buttons and link stay visible
        compose.onNodeWithTag("capsule-card").assertHeightIsEqualTo(420.dp)
        val area = compose.onNodeWithTag("capsule-scroll").fetchSemanticsNode()
        val text = compose.onNodeWithText("Line 1", substring = true).fetchSemanticsNode()
        assertTrue("capped: ${area.size.height} < ${text.size.height}", area.size.height < text.size.height)
        compose.onNodeWithTag("capsule-screen").assertIsDisplayed()
        compose.onNodeWithText(CardCopy.TAKE_OVER).assertIsDisplayed()
        compose.onNodeWithText(CardCopy.SEE_PROCESS).assertIsDisplayed()
    }

    /** Not drawn in the list (scrolled out or never laid out) also counts as not visible. */
    private fun offScreen(text: String) {
        val nodes = compose.onAllNodesWithText(text)
        if (nodes.fetchSemanticsNodes().isNotEmpty()) nodes[0].assertIsNotDisplayed()
    }

    private fun working(n: Int) = CardView.Detail(
        run("a", TaskState.Running(3, "n", "tap"), CapsuleKind.Running, "Searching"), CardContent.Working((1..n).map { "Step $it" }),
    )

    @Test fun manyStepsFitThePreviewHeightNewestAtTheBottom() {
        val height = 520.dp
        val frame = Bitmap.createBitmap(36, 80, Bitmap.Config.ARGB_8888)
        var card by mutableStateOf<CardView>(working(30))
        compose.setContent {
            AiraTheme(dark = false, reduceMotion = true) { CapsuleCard(card, frame, false, actions, { null }, height = height) }
        }
        val steps = compose.onNodeWithTag("capsule-steps").fetchSemanticsNode().size.height
        val screen = compose.onNodeWithTag("capsule-screen").fetchSemanticsNode().size.height
        val cardHeight = compose.onNodeWithTag("capsule-card").fetchSemanticsNode().size.height
        // However many steps, the height equals the small screen; the cap leaves room for the fixed controls, so the card is not stretched to the cap by steps
        assertTrue("steps fit the preview: $steps <= $screen", steps <= screen + 1)
        assertTrue("card not stretched: $cardHeight < ${with(compose.density) { height.roundToPx() }}", cardHeight < with(compose.density) { height.roundToPx() })
        compose.onNodeWithText("Step 30").assertIsDisplayed()
        offScreen("Step 1")
        // A new step arrives while at the bottom: follow it
        card = working(31)
        compose.waitForIdle()
        compose.onNodeWithText("Step 31").assertIsDisplayed()
        compose.onNodeWithTag("capsule-card").assertHeightIsEqualTo(with(compose.density) { cardHeight.toDp() })
        // Scroll up to the earliest step
        repeat(10) { compose.onNodeWithTag("capsule-steps").performTouchInput { swipeDown() } }
        compose.onNodeWithText("Step 1").assertIsDisplayed()
        // A new step arrives while browsing: do not pull back to the bottom
        card = working(32)
        compose.waitForIdle()
        compose.onNodeWithText("Step 1").assertIsDisplayed()
        offScreen("Step 32")
    }

    @Test fun stepsWithoutPreviewAreCappedAndFewStaysCompact() {
        var card by mutableStateOf<CardView>(working(2))
        compose.setContent {
            AiraTheme(dark = false, reduceMotion = true) { CapsuleCard(card, null, false, actions, { null }, height = 420.dp) }
        }
        val few = compose.onNodeWithTag("capsule-card").fetchSemanticsNode().size.height
        compose.onNodeWithText("Step 1").assertIsDisplayed()
        card = working(40)
        compose.waitForIdle()
        val many = compose.onNodeWithTag("capsule-card").fetchSemanticsNode().size.height
        val full = with(compose.density) { 420.dp.roundToPx() }
        // With few steps the height follows the content; with many it only reaches the small-screen height from the main screen aspect ratio, not the maximum
        assertTrue("few is compact: $few < $many", few < many)
        assertTrue("many is capped: $many < $full", many < full)
        compose.onNodeWithText("Step 40").assertIsDisplayed()
        offScreen("Step 1")
    }

    @Test fun chatAnswerRendersMarkdownInsideTheCard() {
        val answer = "## Result\n\n**Toothpaste** ordered\n\n| Item | Qty | Unit price | Subtotal | Note |\n|---|---|---|---|---|\n| Mint toothpaste extra-large family pack | 2 | $9.95 | $19.9 | Delivered to your door tomorrow |\n\n[Order details](https://example.com/order)"
        val past = listOf(PastTurn(com.ganguydhrubo.aira.core.agent.Turn("Buy toothpaste", answer, "succeeded", runId = "r1")))
        show(CardView.Chat("c1", title = "Buy toothpaste"), thread = CapsuleThreads.build(past, CapsuleThreads.PAGE, emptyList()))
        // The markup is no longer shown as-is
        compose.onNodeWithText("Result").assertExists()
        compose.onNodeWithText("Toothpaste ordered").assertExists()
        compose.onNodeWithText("Mint toothpaste extra-large family pack").assertExists()
        compose.onAllNodesWithText("|", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("**", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("Order details", substring = true).assertCountEquals(1)
        // A wide table slides sideways inside its own block, the card does not get wider
        val card = compose.onNodeWithTag("capsule-card").fetchSemanticsNode().boundsInRoot
        val thread = compose.onNodeWithTag("capsule-thread").fetchSemanticsNode().boundsInRoot
        assertTrue("thread inside card: $thread in $card", thread.right <= card.right && thread.left >= card.left)
    }

    @Test fun headerReportsItsHandleAndDraggingItTapsNothing() {
        var handle: android.graphics.Rect? = null
        val card = detail(run("a", TaskState.Running(1, "n"), CapsuleKind.Running, "Searching"))
        compose.setContent {
            AiraTheme(dark = false, reduceMotion = true) {
                CapsuleCard(card, null, false, actions, { null }, height = 420.dp, onHandle = { handle = it })
            }
        }
        compose.runOnIdle { assertTrue("header bounds reported", handle?.isEmpty == false) }
        // Drag on the header (including starting on the collapse button): nothing collapses and no button is tapped
        compose.onNodeWithTag("capsule-header").performTouchInput { swipeDown() }
        compose.onNodeWithContentDescription(CardCopy.COLLAPSE).performTouchInput { swipe(center, center + Offset(0f, 300f)) }
        compose.runOnIdle { assertEquals(emptyList<String>(), calls) }
    }

    @Test fun steerInputOffersGuidingOrQueueing() {
        show(detail(run("a", TaskState.Running(1, "Searching"), CapsuleKind.Running, "Searching")))
        compose.onNodeWithTag("capsule-follow-up-mode").assertIsDisplayed()
        compose.onNodeWithTag("capsule-follow-up-queue").performClick()
        compose.runOnIdle { assertEquals(listOf("mode:Queue"), calls) }
    }

    @Test fun queuedLineOpensTheChatWhenThereAreQueuedFollowUps() {
        compose.setContent {
            AiraTheme(dark = false, reduceMotion = true) {
                CapsuleCard(
                    detail(run("a", TaskState.Running(1, "Searching"), CapsuleKind.Running, "Searching")), null, false, actions, { null },
                    height = 420.dp, queuedCount = 2, onQueued = { calls += "openQueued" },
                )
            }
        }
        compose.onNodeWithTag("capsule-queued").assertIsDisplayed().performClick()
        compose.onNodeWithText("Queued · 2", substring = true).assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("openQueued"), calls) }
    }

    /** The power button in the header only asks once and does not quit directly; in the confirm card "Quit" and "Cancel" each do their own thing. */
    @Test fun quitIsConfirmedInsideTheCard() {
        show(detail(run("a", TaskState.Running(1, "n"), CapsuleKind.Running, "Searching")))
        compose.onNodeWithContentDescription("Quit Aira completely").performClick()
        compose.runOnIdle { assertEquals(listOf("askQuit"), calls) }
    }

    @Test fun quitCardOffersQuitAndCancel() {
        compose.setContent {
            AiraTheme(dark = false, reduceMotion = true) { QuitCard(actions, 420.dp) }
        }
        compose.onNodeWithText("Quit Aira completely").assertIsDisplayed()
        compose.onNodeWithText("Open Aira again and everything comes back.", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("capsule-quit").performClick()
        compose.onNodeWithTag("capsule-quit-cancel").performClick()
        compose.runOnIdle { assertEquals(listOf("quit", "cancelQuit"), calls) }
    }

    @Test fun chatThreadShowsScrollToBottomWhenAwayFromTailAndReturnsOnClick() {
        val longAnswer = (1..30).joinToString("\n\n") { "Capsule answer paragraph $it" } + "\n\nCapsule end marker-CAPSULE_END"
        val past = listOf(
            PastTurn(com.ganguydhrubo.aira.core.agent.Turn("First message", "First reply", "succeeded", runId = "r1")),
            PastTurn(com.ganguydhrubo.aira.core.agent.Turn("Second message", longAnswer, "succeeded", runId = "r2")),
        )
        show(CardView.Chat("c1", title = "Second message"), thread = CapsuleThreads.build(past, CapsuleThreads.PAGE, emptyList()))

        // On opening the anchor rests at the start of the last question; the answer is taller than the card, so the scroll-to-bottom button shows right away
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("capsule-scroll-to-bottom").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("capsule-scroll-to-bottom").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("capsule-scroll-to-bottom").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText("CAPSULE_END", substring = true).assertIsDisplayed()

        // Scroll up to see history, then it shows again
        repeat(3) { compose.onNodeWithTag("capsule-thread").performTouchInput { swipeDown() } }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("capsule-scroll-to-bottom").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("capsule-scroll-to-bottom").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("capsule-scroll-to-bottom").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText("CAPSULE_END", substring = true).assertIsDisplayed()
    }
}

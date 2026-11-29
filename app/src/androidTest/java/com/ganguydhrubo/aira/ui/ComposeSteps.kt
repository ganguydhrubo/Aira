package com.ganguydhrubo.aira.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.AppLanguage

/**
 * A few steps for UI tests, independent of state left by the previous test: each test activity is newly opened, but the previous test windows (activity, dialogs)
 * take time to leave. Before tapping, first wait until the thing this test will tap really shows on screen and there is only one, so the tap does not land on an old window or one not yet laid out.
 */
internal fun ComposeContentTestRule.awaitOne(text: String, inDialog: Boolean = false, timeoutMs: Long = 5_000): SemanticsNodeInteraction {
    val matcher = if (inDialog) hasText(text) and hasAnyAncestor(isDialog()) else hasText(text)
    waitUntil(timeoutMs) { onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
    return onNode(matcher, useUnmergedTree = true)
}

/** A button inside a dialog: wait for the dialog to appear before tapping. */
internal fun ComposeContentTestRule.clickInDialog(text: String) {
    awaitOne(text, inDialog = true).performClick()
    waitForIdle()
}

/**
 * Writes [text] into the chat page input box and then taps send. Sending uses the button own click action, not screen coordinates: while typing the box gets focus and the keyboard starts to rise,
 * and the input bar moves up with the keyboard; a tap by coordinates takes the position mid-animation and often lands outside the input bar -- missing send,
 * and being treated as "a tap outside the input area", which hides the keyboard, leaving the text in the box and the task not started. The button name is taken in the app current UI language.
 */
internal fun ComposeContentTestRule.typeAndSend(text: String) {
    onNode(hasSetTextAction()).performTextInput(text)
    onNodeWithContentDescription(appString(R.string.chat_send)).performSemanticsAction(SemanticsActions.OnClick)
    waitForIdle()
}

/** Text taken in the app current UI language. */
internal fun appString(id: Int): String =
    AppLanguage.resources(InstrumentationRegistry.getInstrumentation().targetContext).getString(id)

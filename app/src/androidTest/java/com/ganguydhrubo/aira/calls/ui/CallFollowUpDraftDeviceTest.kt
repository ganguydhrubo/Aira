package com.ganguydhrubo.aira.calls.ui

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.calls.*
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import com.ganguydhrubo.aira.chat.ui.draft
import com.ganguydhrubo.aira.settings.ui.models.edit
import com.ganguydhrubo.aira.settings.ui.models.use

@RunWith(AndroidJUnit4::class)
class CallFollowUpDraftDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun failedSaveKeepsEditsAndSuccessfulSaveCanBeCopiedAndReopened() =
        exerciseDraft("About the call just now, I noted that you want to know about mattresses. The size and quantity are still to be confirmed, so please add them when convenient so the quote can be prepared.")

    @Test fun missingDraftCanBeWrittenSavedAndCopied() = exerciseDraft(null)

    private fun exerciseDraft(draft: String?) {
        val app = ApplicationProvider.getApplicationContext<AiraApp>()
        val edited = "About the call just now, please add the mattress size and quantity, and the quote will be prepared once they arrive."
        val record = CallRecord("follow-up-fixture", "Test customer", CallDirection.OUTGOING,
            1794691200000, 1794691260000, "The call has ended", emptyList(),
            summary = CallSummary(purpose = "Find out about mattress purchase needs", highlights = listOf("Needs a mattress quote"),
                uncertainties = listOf("size and quantity to be confirmed"), followUpDraft = draft), summaryStatus = SummaryStatus.READY)
        var stored = listOf(record)
        var failWrite = true
        val storage = object : CallHistory.Storage {
            override fun read() = stored
            override fun write(records: List<CallRecord>): Boolean {
                if (failWrite) return false
                stored = records
                return true
            }
        }
        val history = CallHistory(storage)
        runBlocking { history.load() }
        compose.setContent {
            val records by history.state.collectAsState()
            AiraTheme {
                Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                    CallHistorySection(records, false, { _, _ -> CallActionResult(true, "") },
                        { CallActionResult(true, "") }, { CallActionResult(true, "") }, { CallActionResult(true, "") },
                        focusRecordId = record.id,
                        onSaveDraft = { id, text -> CallActionResult(history.saveFollowUpDraft(id, text) == CallHistory.Result.SAVED, "") })
                }
            }
        }
        val entry = if (draft == null) "call-draft-create" else "call-draft-edit"
        compose.onNodeWithTag(entry).performScrollTo()
        snapshot(app, if (draft == null) "create" else "draft")
        if (draft == null) compose.onNodeWithTag("call-draft-copy").assertDoesNotExist()
        compose.onNodeWithTag(entry).performClick()
        if (draft == null) compose.onNodeWithTag("call-draft-save").assertIsNotEnabled()
        compose.onNodeWithTag("call-draft-input").performTextReplacement(edited)
        compose.onNodeWithTag("call-draft-save").performClick()
        compose.onNodeWithText(app.getString(R.string.calls_draft_save_failed)).assertExists()
        compose.onNodeWithTag("call-draft-input").assertTextContains(edited)
        compose.runOnIdle { assertEquals(draft, stored.single().summary!!.followUpDraft); failWrite = false }
        snapshot(app, "edit")
        compose.onNodeWithTag("call-draft-save").performClick()
        compose.waitUntil {
            compose.onAllNodes(hasTestTag("call-draft-text") and hasText(edited)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("call-draft-input").assertDoesNotExist()
        compose.onNodeWithTag("call-draft-text").assertTextEquals(edited)
        compose.onNodeWithTag("call-draft-copy").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(edited, app.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
        }
        runBlocking {
            val reopened = CallHistory(storage)
            reopened.load()
            assertEquals(edited, reopened.state.value.single().summary!!.followUpDraft)
        }
    }

    private fun snapshot(context: Context, name: String) {
        compose.waitForIdle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null), "follow-up-$name-${bitmap.width}.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }
}

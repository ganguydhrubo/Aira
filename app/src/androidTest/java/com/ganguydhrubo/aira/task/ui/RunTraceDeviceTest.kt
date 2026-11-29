package com.ganguydhrubo.aira.task.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.model.BearerToken
import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.ResponsesModel
import com.ganguydhrubo.aira.settings.Prerequisites
import com.ganguydhrubo.aira.task.TaskEnvironment
import com.ganguydhrubo.aira.task.testTasks
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.ganguydhrubo.aira.settings.ui.models.edit
import com.ganguydhrubo.aira.settings.ui.models.use
import com.ganguydhrubo.aira.ui.MainActivity
import com.ganguydhrubo.aira.ui.awaitOne
import com.ganguydhrubo.aira.ui.clickInDialog

/** Exercise the installed app's settings, TaskRun, recording and timeline with a local Responses endpoint. */
@RunWith(AndroidJUnit4::class)
class RunTraceDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun releaseIgnoresAPreviouslyEnabledRecordingPreference() {
        org.junit.Assume.assumeFalse(com.ganguydhrubo.aira.record.DetailedTraces.supportedBuild)
        val app = compose.activity.application as AiraApp
        val prefs = app.getSharedPreferences("trace_settings", android.content.Context.MODE_PRIVATE)
        val previous = prefs.getBoolean("enabled", false)
        try {
            prefs.edit().putBoolean("enabled", true).apply()
            assertTrue(!app.detailedTraces.enabled && app.detailedTraces.ticket() == null)
            assertTrue(app.detailedTraces.start(null, "release-check") == null)
        } finally {
            prefs.edit().putBoolean("enabled", previous).apply()
        }
    }

    @Test fun recordsAndViewsARequestFromTheSettingsSwitch() {
        org.junit.Assume.assumeTrue(com.ganguydhrubo.aira.record.DetailedTraces.supportedBuild)
        val app = compose.activity.application as AiraApp
        val previous = app.detailedTraces.enabled
        val previousLimit = app.detailedTraces.limitMiB
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    return MockResponse().setHeader("Content-Type", "application/json")
                    .setBody("""{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"Done"}]}],"usage":{"input_tokens":1200,"input_tokens_details":{"cached_tokens":512},"output_tokens":2}}""")
                }
            }
            server.start()
            val model = ResponsesModel(server.url("/v1").toString(), BearerToken.fixed(null), "trace-device",
                Capabilities(true, false, 128_000, false), OkHttpClient())
            try {
                app.detailedTraces.setEnabled(false)
                // One local request exercises clipping without a long task or a large chat reply.
                val fixture = object : ChatModel by model {
                    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) =
                        model.complete(system + " fixture".repeat(5_000), messages, tools)
                }
                testTasks.modelFactory = { _, _ -> fixture }
                testTasks.lightModelFactory = { _, _ -> null }
                testTasks.visionModelFactory = { _, _ -> null }
                // A fresh install starts on the optional setup page above the chat.
                compose.waitForIdle()
                if (compose.onAllNodesWithContentDescription("Menu").fetchSemanticsNodes().isEmpty()) {
                    compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
                }
                compose.onNodeWithContentDescription("Menu").performClick()
                compose.onNodeWithText("Settings").performClick()
                compose.onNodeWithText("Record detailed trace").assertDoesNotExist()
                compose.onNode(hasText("Advanced") and hasClickAction()).performScrollTo().performClick() // developer options are grouped under "Advanced"
                compose.onNodeWithText("Developer options").performScrollTo().performClick()
                compose.onNodeWithText("Trace storage limit").performScrollTo().performClick()
                compose.onNode(hasSetTextAction()).performTextReplacement("0")
                compose.onNode(hasText("Save") and hasClickAction() and hasAnyAncestor(isDialog())).assertIsNotEnabled()
                compose.onNode(hasSetTextAction()).performTextReplacement("37")
                compose.clickInDialog("Save")
                compose.awaitOne("37 MiB").assertExists()
                assertTrue(com.ganguydhrubo.aira.record.DetailedTraces(app).limitMiB == 37)
                compose.onNodeWithText("Record detailed trace").performScrollTo().performClick()
                assertTrue(app.detailedTraces.enabled)
                compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() } // back to "Advanced"
                compose.awaitOne("Developer options").assertExists()
                compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
                compose.awaitOne("Settings").assertExists()
                compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
                // Settings was entered from the side drawer: leaving Settings returns to the open drawer, and going back once more collapses it to reveal the chat page
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("drawer").fetchSemanticsNodes().isNotEmpty() }
                compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
                compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("drawer").assertIsNotDisplayed() }.isSuccess }
                compose.runOnUiThread {
                    app.chat.newConversation()
                    assertTrue(app.chat.send("Please reply Done, TRACE_FIXTURE", Prerequisites.Check(emptyList())))
                }
                compose.waitUntil(30_000) { compose.onAllNodesWithContentDescription("See how it went").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithContentDescription("See how it went").performSemanticsAction(SemanticsActions.OnClick)
                compose.waitUntil(15_000) { compose.onAllNodesWithText("How it went").fetchSemanticsNodes().isNotEmpty() }
                // The run process page shows the title first and then reads the header of this run: wait for the "More details" row in the header
                compose.waitUntil(10_000) { compose.onAllNodesWithText("More details").fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Detailed trace"))
                compose.onNodeWithText("Detailed trace").performScrollTo().performClick()
                // The page was opened right when the task started: the request row only appears after this request has been recorded and the page rereads
                val usage = "Input 1200 · Cached 512 · Uncached 688"
                compose.waitUntil(30_000) { compose.onAllNodesWithText(usage, substring = true).fetchSemanticsNodes().isNotEmpty() }
                val run = com.ganguydhrubo.aira.record.RunStore(app).list().first { "TRACE_FIXTURE" in it.goal }
                compose.waitUntil(30_000) { !app.detailedTraces.store.recording(run.id) }
                // The request body was truncated, and the full Trace once recorded is still marked "Partial record"
                compose.waitUntil(5_000) { compose.onAllNodesWithText("Partial record").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(usage, substring = true).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
                compose.onNodeWithText("Save this trace").assertExists()
                val bytes = ByteArrayOutputStream().also { app.detailedTraces.store.archive(run.id)!!.save(it, false) }.toByteArray()
                assertTrue(bytes.isNotEmpty() && "TRACE_FIXTURE" !in bytes.decodeToString())
            } finally {
                app.detailedTraces.setEnabled(previous)
                app.detailedTraces.setLimitMiB(previousLimit)
                testTasks.modelFactory = TaskEnvironment.defaultModelFactory
                testTasks.lightModelFactory = TaskEnvironment.defaultLightModelFactory
                testTasks.visionModelFactory = TaskEnvironment.defaultVisionModelFactory
            }
        }
    }
}

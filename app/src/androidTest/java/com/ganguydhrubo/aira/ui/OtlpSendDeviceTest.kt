package com.ganguydhrubo.aira.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.record.RunStore
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import com.ganguydhrubo.aira.settings.ui.models.use
import com.ganguydhrubo.aira.task.ui.RunTimelineScreen
import com.ganguydhrubo.aira.task.ui.RunTimelineViewModel

@RunWith(AndroidJUnit4::class)
class OtlpSendDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun confirmedSendSurvivesCollapseAndActivityRecreation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(context.cacheDir.toPath(), "test-otlp").toFile()
        val runs = RunStore(dir, { null }, keep = 1, clock = System::currentTimeMillis) { it }
        val runId = runs.open("OTLP test").use { it.runId }
        val store = (context.applicationContext as AiraApp).detailedTraces.store
        try {
            val trace = store.start(runId)!!
            trace.event(RunEvent.TaskEnded(0, "succeeded", ""))
            store.finish(trace)
            val archive = store.archive(runId)!!
            val bytes = ByteArrayOutputStream().also { archive.save(it, false) }.toByteArray()
            MockWebServer().use { receiver ->
                val vm = RunTimelineViewModel(runs, runId)
                fun showTimeline() {
                    compose.activityRule.scenario.onActivity { it.setContent { RunTimelineScreen(vm, onBack = {}) } }
                    compose.waitUntil(5_000) { compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNode(hasScrollToIndexAction()).performScrollToKey("trace")
                    compose.awaitOne("Detailed trace")
                    if (compose.onAllNodesWithText("Send via OTLP/HTTP").fetchSemanticsNodes().isEmpty())
                        compose.onNodeWithText("Detailed trace").performScrollTo().performClick()
                }
                fun toggle() = compose.awaitOne("Detailed trace").performScrollTo().performClick()
                showTimeline()
                fun confirm() = compose.onNode(hasText("Send via OTLP/HTTP") and hasClickAction() and hasAnyAncestor(isDialog()))
                compose.onNodeWithText("Send via OTLP/HTTP").performScrollTo().performClick()
                compose.onNodeWithTag("trace-endpoint").performTextReplacement("http://8.8.8.8/v1/traces")
                confirm().assertIsNotEnabled()
                compose.onNodeWithTag("trace-endpoint").performTextReplacement(receiver.url("/v1/traces").toString())
                val auth = compose.onNodeWithTag("trace-auth-value").performScrollTo().assertIsDisplayed()
                auth.performTouchInput { click() }
                auth.performTextInput("Bearer test-only")
                assertEquals(0, receiver.requestCount)
                confirm().performClick()
                val request = receiver.takeRequest(12, TimeUnit.SECONDS)!!
                assertEquals("Bearer test-only", request.getHeader("Authorization"))
                assertArrayEquals(bytes, request.body.readByteArray())
                // Hold the acknowledgement until the controls have left and re-entered composition.
                toggle()
                toggle()
                compose.onNodeWithText("Send via OTLP/HTTP").assertExists()
                compose.onNode(hasText("Send via OTLP/HTTP") and hasClickAction()).assertDoesNotExist()
                compose.activityRule.scenario.recreate()
                showTimeline()
                compose.onNodeWithText("Send via OTLP/HTTP").assertExists()
                compose.onNode(hasText("Send via OTLP/HTTP") and hasClickAction()).assertDoesNotExist()
                receiver.enqueue(MockResponse().setHeader("Content-Type", "application/x-protobuf"))
                compose.awaitOne("Trace accepted").assertExists()
                assertEquals(1, receiver.requestCount)
                compose.onNodeWithText("Send via OTLP/HTTP").performScrollTo().performClick()
                compose.onNodeWithTag("trace-auth-value").assert(hasText(""))
            }
        } finally {
            File(context.noBackupFilesDir, "harness-traces/$runId").deleteRecursively()
            dir.deleteRecursively()
        }
    }
}

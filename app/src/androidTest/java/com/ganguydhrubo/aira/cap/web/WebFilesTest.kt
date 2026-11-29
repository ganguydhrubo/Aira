package com.ganguydhrubo.aira.cap.web

import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewAssetLoader
import com.ganguydhrubo.aira.cap.phone.a11y.DeviceSupport
import com.ganguydhrubo.aira.core.screen.uistate.ActionResult
import com.ganguydhrubo.aira.core.cap.web.DownloadInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.coroutines.resume
import com.ganguydhrubo.aira.core.workspace.SandboxTree

/**
 * On-device test: web downloads land in downloads/ of the workspace, and uploads hand over only workspace files. Uses blob: downloads from the local fixtures (not depending on the external network);
 * the cookies, limits and status of http(s) downloads are covered by the JVM's WebDownloadsTest with MockWebServer (on a real device plain local services are blocked by the system).
 */
@RunWith(AndroidJUnit4::class)
class WebFilesTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx = instr.targetContext
    private lateinit var stack: WebStack
    private lateinit var ws: File

    @Before
    fun setUp() {
        // Placed under the sandbox's work/ like the real thing; what an upload hands the page is the copy in the staging area in the cache
        ws = File(ctx.filesDir, "sandbox/work/c-webfiles-test").apply { deleteRecursively(); mkdirs() }
        val bounds = ctx.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        instr.runOnMainSync {
            val loader = WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(instr.context)).build()
            stack = WebStack.create(
                ctx, "run-files", bounds.width(), bounds.height(), ctx.resources.displayMetrics.densityDpi, listOf(loader),
                workspace = WebStack.Workspace(ws, com.ganguydhrubo.aira.cap.sandbox.AndroidFdSys.gate, SandboxTree()),
            )
        }
        runBlocking { stack.screen.navigate("https://appassets.androidplatform.net/assets/web-fixtures/files.html", newTab = false) }
    }

    @After
    fun tearDown() {
        instr.runOnMainSync { stack.close() }
        ws.deleteRecursively()
    }

    private suspend fun js(script: String): String = withContext(Dispatchers.Main) {
        val tab = stack.pool.current("run-files")!!
        suspendCancellableCoroutine { c -> tab.view.evaluateJavascript(script) { c.resume(it) } }
    }

    private suspend fun tap(id: String): ActionResult {
        val s = stack.screen.snapshot()
        return stack.screen.tapRef(s.elements.first { it.resourceId == "#$id" }.ref, s.snapshotId)
    }

    private fun awaitDone(file: String): DownloadInfo? = DeviceSupport.pollUntil(10_000) {
        runBlocking { stack.screen.downloads() }.firstOrNull { it.file == file && it.status != "running" }
    }

    private fun topResumed() = DeviceSupport.sh("dumpsys activity activities").lines().map { it.trim() }
        .firstOrNull { it.startsWith("topResumedActivity") || it.startsWith("mTopResumedActivity") }

    @Test
    fun blobDownloadWorks() = runBlocking<Unit> {
        val r = tap("blobcsv") as ActionResult.Ok
        assertTrue("${r.hint}", r.hint!!.contains("A download started: \"/workspace/downloads/report.csv\""))
        assertEquals("done", awaitDone("/workspace/downloads/report.csv")!!.status)
        assertEquals("a,b\n1,2\n", File(ws, "downloads/report.csv").readText())
    }

    @Test
    fun maliciousFilenameSanitized() = runBlocking<Unit> {
        tap("evilname")
        val d = DeviceSupport.pollUntil(10_000) { runBlocking { stack.screen.downloads() }.firstOrNull { it.status == "done" } }
        assertNotNull(d)
        assertTrue(d!!.file, d.file.startsWith("/workspace/downloads/") && ".." !in d.file && d.file.count { it == '/' } == 3)
        // Apart from downloads/ nothing extra appeared in the workspace, and certainly none outside it
        assertEquals(listOf("downloads"), ws.list()!!.toList())
        assertFalse(File(ws.parentFile, "x.sh").exists())
    }

    @Test
    fun apkSavedNeverOpened() = runBlocking<Unit> {
        val before = topResumed()
        assertNotNull(before)
        tap("blobapk")
        assertEquals("done", awaitDone("/workspace/downloads/app.apk")!!.status)
        Thread.sleep(1_000)
        assertEquals(before, topResumed())
        assertEquals(6L, File(ws, "downloads/app.apk").length())
    }

    @Test
    fun uploadGivesWorkspaceFile() = runBlocking<Unit> {
        File(ws, "inbox").mkdirs()
        File(ws, "inbox/photo.txt").writeText("12345")
        val s = stack.screen.snapshot()
        val picker = s.elements.first { it.resourceId == "#picker" }
        assertEquals("file", picker.role)
        val r = stack.screen.upload(picker.ref, s.snapshotId, listOf("/workspace/inbox/photo.txt"))
        assertTrue("$r", r is ActionResult.Ok)
        assertTrue((r as ActionResult.Ok).hint!!.contains("photo.txt"))
        assertNotNull(DeviceSupport.pollUntil(5_000) { runBlocking { js("window.picked") }.takeIf { it == "\"photo.txt:5\"" } })
        // What the page gets is a copy in the staging area; it is deleted at task end
        val staging = File(ctx.cacheDir, UploadStaging.DIR)
        assertEquals(1, staging.list().orEmpty().size)
        instr.runOnMainSync { stack.close() }
        assertTrue(staging.list().orEmpty().isEmpty())
    }

    /** A hard link in the workspace (which may link to Aira's private file) is not handed to the page and no copy is kept. */
    @Test
    fun uploadRefusesHardLinkedFiles() = runBlocking<Unit> {
        val secret = File(ctx.filesDir, "webfiles-secret.txt").apply { writeText("secret") }
        try {
            val made = runCatching { android.system.Os.link(secret.path, File(ws, "linked.txt").path) }.isSuccess
            org.junit.Assume.assumeTrue("hard links not allowed here", made)
            val s = stack.screen.snapshot()
            val picker = s.elements.first { it.resourceId == "#picker" }
            assertEquals(ActionResult.Failed("linked_file"), stack.screen.upload(picker.ref, s.snapshotId, listOf("/workspace/linked.txt")))
            assertTrue(File(ctx.cacheDir, UploadStaging.DIR).list().orEmpty().isEmpty())
        } finally {
            secret.delete()
        }
    }

    @Test
    fun uploadRefusesFilesOutsideTheWorkspace() = runBlocking<Unit> {
        val s = stack.screen.snapshot()
        val picker = s.elements.first { it.resourceId == "#picker" }
        assertEquals(ActionResult.Failed("file_not_found"), stack.screen.upload(picker.ref, s.snapshotId, listOf("/workspace/missing.txt")))
        assertEquals("null", js("window.picked"))
    }

    @Test
    fun chooserWithoutPendingUploadIsCancelled() = runBlocking<Unit> {
        tap("picker")
        Thread.sleep(500)
        assertEquals("null", js("window.picked"))
        assertEquals(1, withContext(Dispatchers.Main) { stack.pool.current("run-files")!!.choosersRefused })
        // The page can be operated as usual
        assertTrue(tap("blobcsv") is ActionResult.Ok)
    }
}

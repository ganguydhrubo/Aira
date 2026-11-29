package com.ganguydhrubo.aira.cap.web

import org.junit.Rule
import com.ganguydhrubo.aira.EnglishUi
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewAssetLoader
import com.ganguydhrubo.aira.cap.phone.a11y.DeviceSupport
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.screen.uistate.ActionResult
import com.ganguydhrubo.aira.core.tool.HandBack
import com.ganguydhrubo.aira.core.tool.HandBackOutcome
import com.ganguydhrubo.aira.takeover.HandoverActivity
import com.ganguydhrubo.aira.takeover.Takeover
import com.ganguydhrubo.aira.takeover.TakeoverPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
import java.util.Collections
import kotlin.coroutines.resume

/**
 * On-device test: the real web handover path inside a task. Handover state machine -> the task's handover port (delegating to [WebStack] as in TaskRun)
 * -> tab locked, the same page moved to the main screen -> the user taps "Done" -> handed back to the state machine -> tab put back, unlocked, counts and login marker given to the agent.
 */
@RunWith(AndroidJUnit4::class)
class WebStackTakeoverTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx = instr.targetContext
    private lateinit var stack: WebStack
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val results: MutableList<HandBack> = Collections.synchronizedList(mutableListOf())
    private lateinit var takeover: Takeover

    @Before
    fun setUp() {
        val bounds = ctx.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        instr.runOnMainSync {
            val loader = WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(instr.context)).build()
            stack = WebStack.create(ctx, "run-1", bounds.width(), bounds.height(), ctx.resources.displayMetrics.densityDpi, listOf(loader))
        }
        // Like TaskRun's handover port: the web part goes to WebStack, and button actions go back to the state machine
        val port = object : TakeoverPort {
            override suspend fun agentTopTask() = -1
            override suspend fun targetTask() = -1
            override fun targetPackage(): String? = null
            override suspend fun packageOf(taskId: Int): String? = null
            override suspend fun displayOf(taskId: Int) = -1
            override suspend fun moveToMain(taskId: Int) = false
            override suspend fun moveBack(taskId: Int) = false
            override suspend fun restoreTarget() = false
            override fun setSound(packageName: String, on: Boolean) {}
            override fun watchInput(packageName: String) {}
            override suspend fun handoverActivity(): HandoverActivity? = null
            override fun stopWatching() {}
            override suspend fun resume(result: HandBack) { results += result }
            override fun cancel() {}
            override suspend fun showWeb(reason: String, key: Int): Boolean? = withContext(Dispatchers.Main) {
                stack.showForTakeover(reason, "Please sign in to the example shop\nAmount: 9.90", key, actions = { a ->
                    scope.launch {
                        when (a) {
                            WebHandover.Action.HandBack, WebHandover.Action.Done -> takeover.handBack(key)
                            WebHandover.Action.FinishedMyself -> takeover.finishedMyself(key)
                            WebHandover.Action.Cancel -> takeover.cancel()
                            WebHandover.Action.PutAside -> takeover.putAside(key)
                        }
                    }
                }) { takeover.waitKey }
            }
            override suspend fun returnWeb(loggedIn: Boolean): HandoverActivity? = withContext(Dispatchers.Main) { stack.returnFromTakeover(loggedIn) }
        }
        takeover = Takeover(port, scope)
    }

    @After
    fun tearDown() {
        scope.cancel()
        instr.runOnMainSync { stack.close() }
    }

    private suspend fun js(tab: WebTab, script: String): String = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { c -> tab.view.evaluateJavascript(script) { c.resume(it) } }
    }

    private fun displayOf(tab: WebTab): Int? {
        var id: Int? = null
        instr.runOnMainSync { id = tab.view.display?.displayId }
        return id
    }

    private fun click(tab: WebTab, label: String) {
        var target: Button? = null
        instr.runOnMainSync {
            fun walk(v: View) {
                if (v is Button && v.text == label) target = v
                if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(tab.view.rootView)
        }
        assertNotNull("no button $label", target)
        instr.runOnMainSync { target!!.performClick() }
    }

    @Test
    fun realTakeoverPathLocksMovesAndReturnsTheSamePage() = runBlocking<Unit> {
        val s = stack.screen
        s.navigate("https://appassets.androidplatform.net/assets/web-fixtures/inputs.html", newTab = false)
        val snap = s.snapshot()
        val plain = snap.elements.first { it.resourceId == "#plain" }
        assertTrue(s.typeText(plain.ref, snap.snapshotId, "Half filled") is ActionResult.Ok)
        val tab = withContext(Dispatchers.Main) { stack.pool.current("run-1") }!!

        takeover.onState(TaskState.WaitingTakeover("login", "Please sign in to the example shop"))
        assertTrue(takeover.handOver())
        assertNotNull(DeviceSupport.pollUntil(5_000) { displayOf(tab)?.takeIf { it == Display.DEFAULT_DISPLAY } })
        assertTrue(withContext(Dispatchers.Main) { stack.pool.isLocked(tab.id) })
        // The agent cannot move the page in the user's hands
        assertEquals(ActionResult.Failed("handed_over"), s.tapXY(10, 10))
        assertEquals("Please sign in to the example shop\nAmount: 9.90", WebHandover.session.value?.message)
        assertEquals("\"Half filled\"", js(tab, "document.getElementById('plain').value"))

        DeviceSupport.pollUntil(3_000) { WebHandover.session.value?.url }
        click(tab, "Done")
        assertNotNull(DeviceSupport.pollUntil(5_000) { results.firstOrNull() })
        assertNotNull(DeviceSupport.pollUntil(5_000) { displayOf(tab)?.takeIf { it == stack.host.displayId } })
        assertEquals(HandBackOutcome.complete, results.single().outcome)
        assertEquals("inputs", results.single().stoppedAt)
        assertFalse(withContext(Dispatchers.Main) { stack.pool.isLocked(tab.id) })
        assertEquals("\"Half filled\"", js(tab, "document.getElementById('plain').value"))
        assertTrue(WebSites.registry(ctx).list().any { it.host == "appassets.androidplatform.net" && it.loggedInByUser })
        assertEquals(Takeover.Stage.None, takeover.stage.value)
    }

    @Test
    fun closingTheStackWhileHandedOverReturnsAndUnlocksFirst() = runBlocking<Unit> {
        stack.screen.navigate("https://appassets.androidplatform.net/assets/web-fixtures/host.html", newTab = false)
        takeover.onState(TaskState.WaitingTakeover("login", "Please sign in"))
        assertTrue(takeover.handOver())
        instr.runOnMainSync { stack.close() }
        instr.waitForIdleSync()
        assertEquals(null, WebHandover.session.value)
        assertTrue(stack.screen.tabs().isEmpty())
    }
}

package com.ganguydhrubo.aira.cap.web

import com.ganguydhrubo.aira.runAction
import com.ganguydhrubo.aira.core.safety.guard.OperationGuards
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.os.SystemClock
import android.view.WindowManager
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewAssetLoader
import com.ganguydhrubo.aira.core.action.ActionExecutor
import com.ganguydhrubo.aira.core.action.ActionRecorder
import com.ganguydhrubo.aira.core.action.Origin
import com.ganguydhrubo.aira.core.action.execution
import com.ganguydhrubo.aira.core.cap.web.cdp.CdpDiscovery
import com.ganguydhrubo.aira.core.cap.web.cdp.CdpSession
import com.ganguydhrubo.aira.core.cap.web.cdp.CdpStream
import com.ganguydhrubo.aira.core.cap.web.cdp.CdpTransport
import com.ganguydhrubo.aira.core.cap.web.cdp.evaluate
import com.ganguydhrubo.aira.core.safety.gate.ConfirmationGate
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.record.RunSink
import com.ganguydhrubo.aira.core.cap.web.SCRIPT_MAX_ACTIONS
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import com.ganguydhrubo.aira.cap.web.cdp.WebDevtools
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections
import java.util.UUID
import kotlin.coroutines.resume
import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import com.ganguydhrubo.aira.cap.phone.PhoneServices

/**
 * On-device test: the whole path of web_script. Dispatcher -> port -> script in the isolated world -> binding -> sub-steps (real guard, gate, record) -> real taps and input.
 * The DevTools session is connected by the test itself (this process's debugging socket, finding this tab's page by the marker); in the product it is provided by session management.
 */
@RunWith(AndroidJUnit4::class)
class BrowserScriptDeviceTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx = instr.targetContext
    /** This test's own one: changing the session source or connection method does not affect other tests. */
    private val devtools = WebDevtools(PhoneServices.of(InstrumentationRegistry.getInstrumentation().targetContext).hub::openDevtoolsSocket)
    private lateinit var host: WebHost
    private lateinit var pool: WebTabPool
    private lateinit var screen: WebScreen
    private lateinit var tools: ToolDispatcher
    private val sessions = mutableMapOf<String, CdpSession>()
    private val events: MutableList<RunEvent> = Collections.synchronizedList(mutableListOf())
    private val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
    private var n = 0

    private val transport = CdpTransport { name ->
        val s = LocalSocket().apply { connect(LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT)) }
        object : CdpStream {
            override val input = s.inputStream
            override val output = s.outputStream
            override fun close() = s.close()
        }
    }
    private val endpoint = "webview_devtools_remote_${Process.myPid()}"

    @Before
    fun setUp() {
        val bounds = ctx.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        instr.runOnMainSync {
            WebView.setWebContentsDebuggingEnabled(true)
            host = WebHost(ctx, bounds.width(), bounds.height(), ctx.resources.displayMetrics.densityDpi)
            val loader = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(instr.context)).build()
            pool = WebTabPool(ctx, host, devtools = devtools, assetLoaders = listOf(loader))
        }
        devtools.provider = { tab -> synchronized(sessions) { sessions[tab.id] } ?: runBlocking { connect(tab) } }
        screen = WebScreen(pool, TASK, host, SystemClock::uptimeMillis)
        tools = toolDispatcher(screen, web = screen)
        runBlocking {
            val r = tools.runAction(Part.ToolCall("nav", "web_navigate", """{"url":"https://appassets.androidplatform.net/assets/web-fixtures/script.html"}""")).content
            assertEquals(r.toString(), JsonPrimitive(true), r["ok"])
        }
    }

    @After
    fun tearDown() {
        synchronized(sessions) { sessions.values.forEach { it.close() }; sessions.clear() }
        instr.runOnMainSync {
            pool.close()
            host.close()
        }
    }

    /** Put a marker, and evaluate page target by page target to find this tab. */
    private suspend fun connect(tab: WebTab): CdpSession? {
        val mark = UUID.randomUUID().toString()
        js(tab, "window.__testMark='$mark'")
        for (t in CdpDiscovery.list(transport, endpoint).filter { it.type == "page" }) {
            val url = t.webSocketDebuggerUrl ?: continue
            val s = CdpSession.connect(transport, endpoint, CdpDiscovery.webSocketPath(url))
            val v = runCatching { s.evaluate("window.__testMark", timeoutMs = 3000)["value"]?.jsonPrimitive?.content }.getOrNull()
            if (v == mark) return s.also { synchronized(sessions) { sessions[tab.id] = it } }
            s.close()
        }
        return null
    }

    private suspend fun js(tab: WebTab, script: String): String = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { c -> tab.view.evaluateJavascript(script) { c.resume(it) } }
    }

    private suspend fun page(script: String) = js(pool.current(TASK)!!, script)

    private suspend fun script(code: String, timeoutMs: Int? = null): JsonObject {
        val id = "s${++n}"
        // Go through the execution entry as in the loop: every action in the script, as a Script source, passes through the guard, gate and verdict one by one and is recorded
        val executor = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(sink))
        val extra = timeoutMs?.let { ""","timeoutMs":$it""" }.orEmpty()
        return executor.run(Part.ToolCall(id, "web_script", """{"code":${JsonPrimitive(code)}$extra}"""), Origin.Model(n)).execution().content
    }

    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    @Test
    fun readsListWithQuery() = runBlocking<Unit> {
        val r = script("""
            const list = await aira.queryAll('li.item', { fields: ['text', 'box'] });
            const count = await aira.query('li.item', { fields: ['count'] });
            const first = await aira.query('li.item');
            const status = await aira.text('#status');
            const none = await aira.query('#nothing-here');
            return { texts: list.items.map((i) => i.text), total: list.total, count, first: first.text, status, none, visible: list.items[0].box.visible };
        """.trimIndent())
        assertEquals(r.toString(), "true", r.s("ok"))
        val v = Json.parseToJsonElement(r.result()).jsonObject
        assertEquals(5, v["texts"]!!.jsonArray.size)
        assertEquals("Apple \$3", v["texts"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("5", v.s("total")); assertEquals("5", v.s("count")); assertEquals("Apple \$3", v.s("first"))
        assertEquals("clicks=0", v.s("status")); assertEquals("null", v["none"].toString()); assertEquals("true", v.s("visible"))
        // The page cannot see aira, the binding or things of the script
        assertEquals("\"undefined undefined undefined\"", page("typeof window.aira + ' ' + typeof window.__aira + ' ' + typeof window.__airaRun"))
    }

    @Test
    fun secretFieldValuesReadAsMask() = runBlocking<Unit> {
        val r = script("""
            const q = (s) => aira.query(s, { fields: ['value', 'attrs'] });
            return { pw: await q('#pw'), otp: await q('#otp'), tok: await q('#tok'), name: await q('#name'), form: await aira.text('#f') };
        """.trimIndent())
        val v = Json.parseToJsonElement(r.result()).jsonObject
        for (k in listOf("pw", "otp", "tok")) assertEquals(k, "***", v[k]!!.jsonObject.s("value"))
        assertEquals("***", v["tok"]!!.jsonObject["attrs"]!!.jsonObject.s("value"))
        assertTrue(r.s("result"), "hunter2" !in r.s("result") && "654321" !in r.s("result") && "csrf-123" !in r.s("result"))
        // Selecting elements by value attribute (guessing digit by digit) does not work
        val guess = script("return await aira.query('input[value^=\"c\"]', { fields: ['count'] })")
        assertEquals(guess.toString(), "script_error", guess.s("error"))
        assertTrue(guess.s("message"), guess.s("message").startsWith("Error: invalid_selector"))
    }

    @Test
    fun pageGlobalsAreUnreachableAndHostileScriptsChangeNothing() = runBlocking<Unit> {
        // The model code has no page object in hand: browser globals are all undefined; every way to reach the global object is sealed
        val r = script("""
            const types = {};
            types.document = typeof document; types.window = typeof window; types.self = typeof self; types.globalThis = typeof globalThis;
            types.location = typeof location; types.history = typeof history; types.navigator = typeof navigator; types.fetch = typeof fetch;
            types.XMLHttpRequest = typeof XMLHttpRequest; types.WebSocket = typeof WebSocket; types.localStorage = typeof localStorage;
            types.open = typeof open; types.postMessage = typeof postMessage; types.setTimeout = typeof setTimeout; types.HTMLElement = typeof HTMLElement;
            types.Element = typeof Element; types.CSSStyleSheet = typeof CSSStyleSheet; types.Image = typeof Image; types.FormData = typeof FormData;
            types.console = typeof console; types.frames = typeof frames; types.top = typeof top; types.getComputedStyle = typeof getComputedStyle;
            types.pageSecret = typeof pageSecret; types.thisValue = typeof this;
            const escape = {};
            const tryIt = (k, f) => { try { const v = f(); escape[k] = typeof v === 'object' || typeof v === 'function' ? 'got ' + typeof v : 'ran'; } catch (e) { escape[k] = 'blocked'; } };
            tryIt('fnCtor', () => (function () {}).constructor('return this')());
            tryIt('asyncCtor', () => (async function () {}).constructor('return this'));
            tryIt('genCtor', () => (function* () {}).constructor('return this'));
            tryIt('airaCtor', () => aira.tap.constructor('return this')());
            tryIt('indirectEval', () => (0, eval)('this'));
            tryIt('stackApi', () => { Error.prepareStackTrace = (e, s) => s; return new Error().stack; });
            tryIt('locationAssign', () => { location.href = '/assets/web-fixtures/host.html'; });
            tryIt('adopted', () => { document.adoptedStyleSheets = []; });
            tryIt('selectIndex', () => { document.getElementById('sel')[0] = null; });
            tryIt('style', () => { document.getElementById('inc').style.color = 'red'; });
            tryIt('click', () => { document.getElementById('inc').click(); });
            return { types, escape };
        """.trimIndent())
        assertEquals(r.toString(), "true", r.s("ok"))
        val v = Json.parseToJsonElement(r.result()).jsonObject
        for ((k, t) in v["types"]!!.jsonObject) assertEquals(k, "undefined", t.jsonPrimitive.content)
        for ((k, e) in v["escape"]!!.jsonObject) assertEquals(k, "blocked", e.jsonPrimitive.content)
        // The page as it is
        assertEquals("0", page("window.clicks"))
        assertEquals("\"\"", page("document.getElementById('inc').style.color"))
        assertEquals("2", page("document.getElementById('sel').options.length"))
        assertTrue(page("location.href").contains("script.html"))
        assertEquals("0", page("document.adoptedStyleSheets.length"))
    }

    @Test
    fun dynamicImportIsRefused() = runBlocking<Unit> {
        val r = script("await import('data:text/javascript,window.pwned=1'); return 1")
        assertEquals(r.toString(), "invalid_arguments", r.s("error"))
        assertEquals("null", page("window.pwned === undefined ? null : 1"))
    }

    @Test
    fun tapsTwiceAndTypesThroughAiraActions() = runBlocking<Unit> {
        val r = script("""
            const find = (s, name) => s.elements.find(e => e.name === name);
            let s = await aira.snapshot();
            await aira.tap(find(s, 'Add one'));
            s = await aira.snapshot();
            await aira.tap(find(s, 'Add one').ref);
            s = await aira.snapshot();
            const typed = await aira.type(find(s, 'Name'), 'Aira');
            aira.log('typed', typed.verification);
            return await aira.text('#status');
        """.trimIndent())
        assertEquals(r.toString(), "true", r.s("ok"))
        assertEquals("\"clicks=2\"", r.result())
        assertEquals("2", page("window.clicks"))
        assertEquals("\"Aira\"", page("document.getElementById('name').value"))
        assertEquals(listOf("snapshot", "tap", "snapshot", "tap", "snapshot", "type", "text"), r["actions"]!!.jsonArray.map { it.jsonObject.s("op") })
        assertTrue(r["logs"]!!.jsonArray[0].jsonPrimitive.content.startsWith("typed"))
        val recorded = events.filterIsInstance<RunEvent.ToolResult>().filter { it.source == "script" }
        assertEquals(6, recorded.size)
        assertTrue(recorded.all { it.callId!!.startsWith("s1.") })
    }

    @Test
    fun actionLimitStopsAtTwenty() = runBlocking<Unit> {
        val r = script("""
            for (let i = 0; i < 25; i++) {
              const s = await aira.snapshot();
              await aira.tap(s.elements.find(e => e.name === 'Add one'));
            }
        """.trimIndent(), timeoutMs = 60_000)
        assertEquals(r.toString(), "limit_exceeded", r.s("error"))
        assertEquals("$SCRIPT_MAX_ACTIONS", page("window.clicks"))
    }

    // "Submit order" costs money: the script does not do it when asking
    @Test
    fun irreversibleTapIsNotRun() = runBlocking<Unit> {
        val r = script("""
            const s = await aira.snapshot();
            await aira.tap(s.elements.find(e => e.name === 'Submit order'));
            return 'after';
        """.trimIndent())
        assertEquals(r.toString(), "confirmation_required", r.s("error"))
        assertEquals("0", page("window.sends"))
    }

    @Test
    fun scriptErrorReportsLine() = runBlocking<Unit> {
        val r = script("const a = 1;\nnull.x;")
        assertEquals(r.toString(), "script_error", r.s("error"))
        assertEquals("2", r.s("line"))
    }

    @Test
    fun busyLoopTimesOutAndPageRecovers() = runBlocking<Unit> {
        val r = script("while (true) {}", timeoutMs = 2000)
        assertEquals(r.toString(), "timeout", r.s("error"))
        assertEquals("42", page("window.pageSecret"))
    }

    /** Read script (web_evaluate_js): the real DOM can be read, but not changed or clicked, no POST can be sent, secrets read as ***, and state is kept across calls. */
    private suspend fun read(code: String): JsonObject =
        tools.runAction(Part.ToolCall("r${++n}", "web_evaluate_js", """{"script":${JsonPrimitive(code)}}""")).content

    private fun JsonObject.result() = s("result").substringAfter('\n').substringBeforeLast('\n')

    @Test
    fun readScriptReadsButCannotChangeThePage() = runBlocking<Unit> {
        val nav = tools.runAction(Part.ToolCall("nav2", "web_navigate", """{"url":"https://appassets.androidplatform.net/assets/web-fixtures/export.html"}""")).content
        assertEquals(nav.toString(), JsonPrimitive(true), nav["ok"])
        val title = read("document.title")
        assertEquals(title.toString(), "new", title.s("state"))
        assertTrue(title.toString(), title.result().contains("\"export\""))
        assertTrue(read("document.querySelector('#pw').value").result().contains("\"***\""))
        assertTrue(read("document.querySelector('[name=csrf]').getAttribute('value')").result().contains("\"***\""))
        val before = page("document.body.innerHTML.length")
        for (code in listOf("document.body.appendChild(document.querySelector('#pw'))", "document.title = 'x'", "document.querySelector('#pw').focus()", "location.href = 'https://example.com/'")) {
            assertEquals(code, "read_only", read(code).s("error"))
        }
        assertEquals(before, page("document.body.innerHTML.length"))
        assertEquals("\"export\"", page("document.title"))
        // Read scripts do not touch the network: a same-origin GET does not work either, and other ways to send requests likewise
        for (code in listOf("await fetch(location.href)", "await fetch(location.href, { method: 'POST' })", "await fetch('https://example.com/')",
            "window.navigator.sendBeacon(location.href, 'x')", "new window.XMLHttpRequest()", "new window.Image()",
            "new window.WebSocket('wss://example.com/')", "new window.EventSource(location.href)")) {
            val r = read(code)
            assertEquals("$code $r", "blocked_network", r.s("error"))
            assertTrue(r.toString(), r.toString().contains("web_capture"))
        }
        // Creating elements and changing src is changing the page anyway
        assertEquals("read_only", read("document.createElement('img')").s("error"))
        read("state.n = 41; return 1;")
        assertTrue(read("state.n + 1").result().contains("42"))
        // After "show password" changes it to text it is still secret
        page("revealPassword()")
        assertTrue(read("document.querySelector('#pw').value").result().contains("\"***\""))
    }

    private companion object {
        const val TASK = "task-script"
    }
}

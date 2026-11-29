package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.cap.sandbox.SandboxDirs
import android.util.Log
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.i18n.AppLanguage
import com.ganguydhrubo.aira.core.agent.SystemPrompt
import com.ganguydhrubo.aira.core.prompt.PersonaPrompt
import com.ganguydhrubo.aira.core.run.record.Redactor
import com.ganguydhrubo.aira.core.learn.memory.UserUtterances
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.run.RunId
import com.ganguydhrubo.aira.core.run.RunSpec
import com.ganguydhrubo.aira.core.run.RunOrigin
import com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeStore
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.run.record.RunSink
import com.ganguydhrubo.aira.record.RunStore
import com.ganguydhrubo.aira.settings.FeatureFlags
import kotlinx.coroutines.CancellationException
import androidx.webkit.WebViewCompat
import com.ganguydhrubo.aira.cap.web.LazyWebPort
import com.ganguydhrubo.aira.cap.web.WebStack
import com.ganguydhrubo.aira.cap.web.KeptOrigin
import com.ganguydhrubo.aira.cap.web.WebTab
import com.ganguydhrubo.aira.browser.PageLoans
import com.ganguydhrubo.aira.browser.UserBrowser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import com.ganguydhrubo.aira.core.assembly.legacyNames
import com.ganguydhrubo.aira.core.cap.web.WEB
import com.ganguydhrubo.aira.task.TaskRun.Companion.WEB_FRAME_MS
import com.ganguydhrubo.aira.task.TaskRun.Companion.TAG

// Run assembly: model, run record, memory and knowledge, web, prompt
internal suspend fun TaskRun.assembleModels(snapshot: TaskModelSnapshot): RunModels? {
    val model = snapshot.main ?: return null
    // The user asked about a page in the browser: that page is lent to this task as its current web tab (see PageLoans); it can be lent only if the page is still open when the run starts
    val pageLoan = if (provenance.origin == RunOrigin.Ui) withContext(Dispatchers.Main) { UserBrowser.existing()?.claim(conversationId, key) } else null
    val light = snapshot.light
    val decision = env.decisionModel(service)
    // Splitting the same model into two instances is neither cheaper nor faster; forbidding it for batch/wrap-up tools would only add reassignment and step-by-step operations.
    // This only skips the step-by-step division of labour; the light role can still be used for auxiliary calls such as intent judgement, titles and wrap-up.
    val routedLight = light?.takeIf { snapshot.routeLightSeparately }
    val vision = snapshot.vision
    val visionFallbacks = snapshot.visionFallbacks
    val lightFallbacks = snapshot.lightFallbacks

    val (knowledge, skills) = withContext(Dispatchers.IO) {
        // The user's additions for an app/site are kept in the private directory under personal/apps and personal/sites
        val userNotes = KnowledgeStore.loadNotes(File(service.filesDir, "personal"))
        // Tool names written before a rename in self-learned app knowledge are replaced with the current ones
        val learnedNotes = legacyNames().let { legacy -> memoryRuntime.appKnowledge().notes().mapValues { it.value.copy(text = legacy.rewrite(it.value.text)) } }
        KnowledgeStore(KnowledgeStore.loadBundled(), userNotes, learnedNotes) to GuideCatalog.loadBundled()
    }
    return RunModels(model, pageLoan, light, decision, routedLight, vision, visionFallbacks, lightFallbacks,
        snapshot.mainFallbacks, snapshot.mainProviderIds, knowledge, skills)
}

internal suspend fun TaskRun.assembleRecord(a: RunAssembly): RunRecord {
    var record by a::record
    var runStore by a::runStore
    val resources = a.resources
    val traces = a.traces
    val traceTicket = a.traceTicket
    // If the record cannot be opened it is not recorded, and the task runs as usual
    val sink: RunSink = withContext(Dispatchers.IO) {
        runCatching {
            val runs = RunStore(service).also { runStore = it }
            runs.open(goal).also { opened ->
                record = opened
                runState._runId.value = opened.runId
                service.rememberRecord(this@assembleRecord, opened.runId)
                mcpExternalId?.let { ext ->
                    (service.application as? com.ganguydhrubo.aira.AiraApp)?.remoteTasks?.rememberRun(ext, opened.runId)
                }
            }
        }.onFailure { Log.w(TAG, "run record unavailable, running without it", it) }.getOrNull()
    } ?: RunSink.NONE
    val trace = record?.takeIf { traceTicket != null }?.let { run ->
        resources.acquire(Dispatchers.IO, traces.store::finish) { traces.start(traceTicket, run.runId) }
    }
    return RunRecord(sink, trace)
}

internal suspend fun TaskRun.assembleMemory(m: RunModels, ph: RunPhone): RunMemory {
    val skills = m.skills
    val phoneScreen = ph.phoneScreen
    // Which apps are installed: read once per task; if it cannot be read, treat as none; used for reference material
    val apps = try { phoneScreen.listApps() } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
    val speed = FeatureFlags.get(service).speedFlags()
    // Memory and personal skills: one shared copy in the process; when the master switch is off no memory is given (no retrieval, no injection, no extraction, no memory tools)
    val switches = memoryRuntime.settings().switches.value.let { sw ->
        sw.copy(learnSkills = env.evalHooks.learnSkills ?: sw.learnSkills, autoRemember = env.evalHooks.rememberMemory ?: sw.autoRemember)
    }
    val memory = if (switches.useMemory) withContext(Dispatchers.IO) { memoryRuntime.store() } else null
    val taskMemory = if (switches.taskMemoryEnabled) withContext(Dispatchers.IO) { memoryRuntime.taskMemory() } else null
    val profileSnapshot = if (switches.useMemory) withContext(Dispatchers.IO) {
        runCatching { memoryRuntime.profile().snapshot() }.onFailure { Log.w(TAG, "profile unavailable", it) }.getOrDefault(emptyList())
    } else emptyList()
    // What the user said this time: memory quotes and quotes for skills written at the user's request are checked against it (in memory only, cleared when the task starts)
    val utterances = UserUtterances()
    // Personal skills saved before the rename: old tool names inside are replaced with the current ones when loaded
    // Plugin skills take a snapshot at task start: enabling or disabling a plugin midway takes effect for the next task
    val catalog = GuideCatalog.withPersonal(
        skills, memoryRuntime.skills(), legacyNames()::rewrite,
        plugins = (service.application as AiraApp).plugins.skillsSnapshot(),
    )
    return RunMemory(apps, speed, switches, memory, taskMemory, profileSnapshot, utterances, catalog)
}

internal suspend fun TaskRun.assembleWeb(a: RunAssembly, ph: RunPhone): LazyWebPort? {
    var webStack by a::webStack
    var dispatcher by a::dispatcher
    val resources = a.resources
    val side = a.side
    val metrics = ph.metrics
    // Built-in browser: each task has its own background web display, tab pool and script engine, built only when a URL is first opened (not built for tasks that use only the phone);
    // when the system has no WebView, no web tools are provided
    val webInstalled = runCatching { WebViewCompat.getCurrentWebViewPackage(service) != null }.getOrDefault(false)
    val web = if (!webInstalled) null else LazyWebPort {
        val stack = resources.acquire(Dispatchers.Main, WebStack::close) { WebStack.create(
                service, key, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi,
                // Downloads and uploads use the workspace resolved for the current task: it is only a folder in the app's private directory and does not require the sandbox to be installed
                workspace = SandboxDirs(service).let { d -> WebStack.Workspace(d.workspace(workspaceKey), d.gate, d.tree) },
            ) }
        webStack = stack
        // The page the model marked with web_keep_open stays in the background when the task ends, recorded under this turn (shown below that turn in the conversation, with a line added when it is closed)
        stack.keepOrigin = { KeptOrigin(conversationId, runState._runId.value, goal) }
        side.launch {
            // On the web surface, picture-in-picture shows the picture of the web display; when switching surface, clear the previous side's picture first; see WebPreview for how it is shown
            var last: String? = null
            while (true) {
                delay(WEB_FRAME_MS)
                val surface = dispatcher?.surface
                if (surface == WEB) runState._phoneFrames.value = null
                if (surface != last) {
                    runState._frames.value = null
                    last = surface
                }
                // When the current tab is the borrowed page it is right in front of the user, so, as during takeover, no picture is shown
                val show = WebPreview.of(onWeb = surface == WEB, hasTab = stack.hasVisibleTab, handedOver = stack.handedOver || stack.onBorrowedTab)
                when (show) {
                    WebPreview.Frames -> withContext(Dispatchers.IO) { stack.host.latestFrame() }?.let { runState._frames.value = it }
                    WebPreview.Hidden, WebPreview.NoPage -> runState._frames.value = null
                    WebPreview.Off -> Unit
                }
                runState._webOpen.value = show.open
            }
        }
        stack.screen
    }
    return web
}

internal suspend fun TaskRun.lendPage(a: RunAssembly, m: RunModels, ph: RunPhone, web: LazyWebPort?) {
    var webStack by a::webStack
    var dispatcher by a::dispatcher
    val pageLoan = m.pageLoan
    val phoneScreen = ph.phoneScreen
    // Borrowed page: build the web set right at the start and lend it in as the current tab; when the user touches it, pause (does not count while operating on the phone screen right now)
    if (pageLoan != null && web != null && web.prepare()) webStack?.let { stack ->
        withContext(Dispatchers.Main) {
            stack.borrowedTouches = { pageLoan.touches }
            UserBrowser.existing()?.loans?.bind(pageLoan, object : PageLoans.Borrower<WebTab> {
                override fun take(tab: WebTab) = stack.borrow(tab)
                override fun giveBack(tab: WebTab) = stack.giveBack(tab)
                override fun swap(prev: WebTab, next: WebTab) = stack.swapBorrowed(prev, next)
                override fun adopt(tab: WebTab) = stack.adopt(tab)
                override fun touched() {
                    if (stack.onBorrowedTab && !(phoneScreen.acquired && dispatcher?.surface != WEB)) phoneRuntime.userOnPage()
                }
            })
        }
    }
}

internal suspend fun TaskRun.assemblePrompt(a: RunAssembly, priorTurns: List<Turn>): RunPrompt {
    val tokenBudget = a.tokenBudget
    // The screens the user sent in this conversation (stored in the workspace along with the conversation)
    val userScreens = (service.application as AiraApp).userScreens.source(conversationId)
    // The persona is the one in use chosen in settings, the same for all conversations; a condition check is an internal read-only JSON check and does not inherit the persona.
    // When evaluation swaps the model source it is not brought along either (same as the fallback chain): which persona is chosen on this device should not change the evaluation result.
    // Bindings stored earlier in the file beside the conversation are no longer read.
    val persona = if (conditionCheck || !FeatureFlags.get(service).persona() ||
        env.modelFactory !== TaskEnvironment.defaultModelFactory) null
    else (service.application as AiraApp).personas.active()
    // The name is the assistant's name for itself (default Aira): the identity sentence and the fixed header of the persona layer both use it.
    val assistant = PersonaPrompt.nickname(persona?.nickname)
    // The persona is put after the identity, guidelines and general rules; subtasks and the main task use the same one.
    // When all options are default and the body is empty there is no layer to add.
    val personaLayer = persona?.let { PersonaPrompt.layer(it.name, it.prompt, it.style, assistant) }
    val appLang = AppLanguage.current(service)
    val promptWithPersona = SystemPrompt.withPersona(SystemPrompt.identity(assistant), personaLayer)
    val basePrompt = SystemPrompt.withLanguage(promptWithPersona, appLang.tag)
    // This turn used a persona: a persona layer was built, or only the name was changed; if neither, do not record
    val personaLabel = if (persona != null && (personaLayer != null || assistant != PersonaPrompt.DEFAULT_NICKNAME)) {
        Redactor.text("${persona.name} · v${persona.revision}")
    } else null
    val stepLimit = if (conditionCheck) null else FeatureFlags.get(service).taskStepLimit()
    val runSpec = RunSpec(RunId(key), goal, conversationId,
        priorTurns,
        provenance, if (conditionCheck) setOf("web", "sandbox") else null, readOnly = conditionCheck,
        stepBudget = stepLimit, tokenBudget = tokenBudget)
    return RunPrompt(userScreens, basePrompt, personaLabel, runSpec)
}

package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.core.screen.uistate.IdleScroll
import com.ganguydhrubo.aira.core.cap.web.PagePacing
import com.ganguydhrubo.aira.core.screen.uistate.PlacePace
import kotlin.random.Random
import com.ganguydhrubo.aira.core.action.OutwardPacing
import com.ganguydhrubo.aira.settings.ui.StatusCopy
import com.ganguydhrubo.aira.cap.sandbox.GrantedFolderFiles
import com.ganguydhrubo.aira.cap.sandbox.SandboxDirs
import com.ganguydhrubo.aira.cap.phone.setup.RootShell
import com.ganguydhrubo.aira.cap.root.RootCommands
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.core.agent.AgentLoop
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.run.RunOrigin
import com.ganguydhrubo.aira.core.run.Attendance
import com.ganguydhrubo.aira.core.cap.sandbox.FolderFileImporter
import com.ganguydhrubo.aira.core.run.ChildAgentRunner
import com.ganguydhrubo.aira.core.screen.vision.VisionService
import com.ganguydhrubo.aira.record.RunStore
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.media.BitmapImageOps
import com.ganguydhrubo.aira.cap.web.LazyWebPort
import com.ganguydhrubo.aira.cap.web.WebStack
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import com.ganguydhrubo.aira.core.cap.web.WEB

// Run assembly: tool dispatcher
internal suspend fun TaskRun.assembleTools(a: RunAssembly, m: RunModels, ph: RunPhone, mem: RunMemory, rec: RunRecord, pr: RunPrompt, web: LazyWebPort?): RunTools {
    var smsLogin by a::smsLogin
    var webStack by a::webStack
    var dispatcher by a::dispatcher
    var approval by a::approval
    val resources = a.resources
    val approvalControl = a.approvalControl
    val side = a.side
    val model = m.model
    val vision = m.vision
    val visionFallbacks = m.visionFallbacks
    val appAccess = ph.appAccess
    val metrics = ph.metrics
    val pace = ph.pace
    val accessedPhone = ph.accessedPhone
    val privatePhone = ph.privatePhone
    val speed = mem.speed
    val memory = mem.memory
    val taskMemory = mem.taskMemory
    val utterances = mem.utterances
    val catalog = mem.catalog
    val sink = rec.sink
    val userScreens = pr.userScreens
    val basePrompt = pr.basePrompt
    val personaLabel = pr.personaLabel
    val runSpec = pr.runSpec
    // External MCP servers are connected only for the main task; subtasks/condition checks/evaluation do not connect, to avoid bypassing the parent task's approval and to keep evaluation reproducible
    if (!conditionCheck) {
        // Owned by resources the moment it connects: at the end (including cancel, failure, or being stopped halfway through connecting) the scope closes everything together, and the stdio server's process and the sandbox lease are released with it
        mcpConnections = (service.application as AiraApp).mcpServers.connectionsFor(
            resources,
            com.ganguydhrubo.aira.mcp.ConversationMcpResultStore(SandboxDirs(service), workspaceKey),
            workspaceKey.wire,
        )
        // A connection failure or not connecting within the total time limit is only noted on the task card, without interrupting the task; the details are in the health status on the settings page
        mcpConnections?.failures?.takeIf { it.isNotEmpty() }?.let { failures ->
            val store = (service.application as AiraApp).mcpServers
            val names = store.servers.value.associate { it.id to it.name }
            (runState._state.value as? TaskState.Running)?.let {
                publish(it.copy(note = tr(R.string.mcp_servers_run_failed, failures.joinToString(", ") { f -> names[f.first] ?: f.first })))
            }
        }
    }
    // When the conversation has a notice reminder (third-party text), as with tasks from the computer: whether or not "autonomous mode" is on, payment is still asked first
    val runApproval = approvalControl.start(alwaysAsk = provenance.origin == RunOrigin.Mcp || noticeTainted).also { approval = it }
    // Plugins: environment variables, tool specs and prompt hooks share the same script entry
    val pluginRunner = com.ganguydhrubo.aira.plugin.PluginScriptRunner(
        envProvider = { com.ganguydhrubo.aira.settings.EnvVarStore.get(service).all() })
    val pluginTools = (service.application as AiraApp).plugins.toolSpecs()
    val promptHook = com.ganguydhrubo.aira.plugin.PluginPromptHook(
        (service.application as AiraApp).plugins, pluginRunner, { model.name },
        { com.ganguydhrubo.aira.settings.EnvVarStore.get(service).all() })
    // Upper limit on the total duration of sandbox commands in one task (Settings > While working, default 30 minutes); the main task and the subtasks it sends use the same tier, each counted independently
    val sandboxBudgetMs = FeatureFlags.get(service).sandboxBudgetMinutes() * 60_000L
    val childRunner = if (provenance.origin == RunOrigin.Ui && web != null) ChildAgentRunner(
        create = { childSpec, childResources ->
            val childWeb = if (childSpec.parallelChild) {
                WebStack.childPort(service, childSpec.id.value, metrics.widthPixels, metrics.heightPixels,
                    metrics.densityDpi, childResources)
            } else web
            val childTools = toolDispatcher(privatePhone, model.capabilities.vision,
                web = childWeb, webPacing = { PagePacing.human() }, webPlacePace = { PlacePace.of(catalog.sitePace(it)) },
                webIdleScroll = { IdleScroll(Random.Default) },
                appPacing = { pace.appPacing() }, appTempo = { pace.of(it).tempo }, appCapped = { pace.capped(it) }, appIdleScroll = { IdleScroll(Random.Default) },
                sandbox = sandbox, workspace = { workspaceKey.wire }, runSpec = childSpec,
                conversationId = conversationId, inlineScreen = speed.inlineScreen,
                sandboxBudgetMs = sandboxBudgetMs,
                adaptiveVision = speed.adaptiveVision)
            childTools.manualControl = manualControl
            AgentLoop(model, childTools, basePrompt, maxSteps = childSpec.stepBudget ?: AgentLoop.UNLIMITED_STEPS,
                // Subtasks follow ask / autonomous; when asking, it also goes through the gate, and a subtask never does a step that spends money
                confirmations = runApproval.gate(), approvals = runApproval, autonomous = runApproval.startedAutonomous,
                promptTransform = { promptHook.transform(it) },
                reviewFinalAnswer = false, flags = speed, outwardPacing = OutwardPacing.human(), personaLabel = personaLabel)
        },
        store = (service.application as AiraApp).childRuns,
        ownerAlive = { job?.isActive == true },
    ).also { children = it } else null
    // Own port: only for the main UI task on the phone that has a user; subtasks, condition checks, schedules, channels and MCP have none.
    // Read-only status tools are always given; action tools wait until the user turns on "Allow Aira to operate its own interface".
    val selfPort = if (provenance.origin == RunOrigin.Ui && !conditionCheck) {
        (service.application as? AiraApp)?.let { app -> com.ganguydhrubo.aira.self.AndroidSelfPort(app, conversationId, key) }
    } else null
    val deviceImports = if (provenance.origin == RunOrigin.Ui &&
        provenance.attendance != Attendance.Unattended && !runSpec.readOnly) {
        DeviceWorkspaceImports(SandboxDirs(service), sandbox::freeBytes, DeviceImportStore.get(service),
            resolveWorkspace = { workspaceKey }, conversationIdFor = { conversationId },
            limits = { FeatureFlags.get(service).attachmentLimits() }) // take the tier fresh on each import, the same as chat attachments
    } else null
    val folders = sandbox.folderFiles as? GrantedFolderFiles
    val tools = toolDispatcher(privatePhone, model.capabilities.vision, catalog, recordFrames = true,
        vision = vision?.let {
            VisionService(it, BitmapImageOps, fallbacks = visionFallbacks, onModelSwitch = { from, to, _ ->
                sink.event(RunEvent.State(System.currentTimeMillis(), "vision_fallback", "${from.name} -> ${to.name}"))
            })
        },
        smsLogin = if (provenance.origin == RunOrigin.Ui && !conditionCheck && !runSpec.readOnly) {
            com.ganguydhrubo.aira.cap.phone.sms.AndroidSmsLogin(service, phoneServices.smsLogin, appAccess,
                accessedPhone, privatePhone) { phone?.screen }.also { smsLogin = it }
        } else null,
        phoneCalls = (service.application as AiraApp).callPort.takeIf {
            !conditionCheck && (service.application as AiraApp).calls.settings.state.value.enabled
        },
        // Only when settings allow Aira to change itself are settings_list and settings_set sent to the model
        selfConfig = if (FeatureFlags.get(service).selfConfig()) {
            com.ganguydhrubo.aira.settings.SelfConfigImpl(FeatureFlags.get(service))
        } else null,
        stableRefs = speed.inlineScreen, inlineScreen = speed.inlineScreen,
        adaptiveVision = speed.adaptiveVision,
        deepLinks = speed.deepLinks, memory = memory, profile = if (memory != null) memoryRuntime.profile() else null,
        taskMemory = taskMemory,
        utterances = utterances, conversationId = conversationId,
        web = web,
        // View the same website page by page: top up the dwell time before changing page, so pages do not open instantly one after another
        webPacing = { PagePacing.human() },
        // During the dwell, scroll the page gently a few times like a person
        webIdleScroll = { IdleScroll(Random.Default) },
        // Operate step by step in an app: pause between actions; apps that limit browsing speed pause longer and have a cap on screens
        // (global tier + per-app override in settings)
        appPacing = { pace.appPacing() },
        appTempo = { pace.of(it).tempo },
        appCapped = { pace.capped(it) },
        appIdleScroll = { IdleScroll(Random.Default) },
        // Uploads accept only ordinary files in the current workspace (same path rules as the sandbox); the skills directory and anything outside the workspace is out of bounds
        workspacePath = web?.let { { p: String -> sandbox.uploadCheck(workspaceKey, p) } },
        // Conversations in the same project share p:<projectId>; the others are isolated per conversation
        sandbox = sandbox, workspace = { workspaceKey.wire },
        sandboxBudgetMs = sandboxBudgetMs,
        deviceFiles = if (deviceImports != null && FeatureFlags.get(service).deviceFiles()) {
            AndroidDeviceFiles(phoneServices.hub, com.ganguydhrubo.aira.settings.DeviceDirectoryStore.get(service), deviceImports)
        } else null,
        folderFileImporter = if (deviceImports != null && folders != null) {
            FolderFileImporter { path, workspace -> deviceImports.fromFolder(path, workspace, folders::openForImport) }
        } else null,
        audio = audioPort,
        image = imagePort,
        imageSaveEnabled = imageSettings.state.value.saveEnabled,
        imageAskBeforeSave = imageSettings.state.value.askBeforeSave,
        imageMaxPerTask = imageSettings.state.value.maxPerTask,
        video = videoPort,
        videoGeneration = videoGenerationPort,
        videoMaxPerTask = videoSettings.state.value.maxPerTask,
        videoDurationSec = videoSettings.state.value.durationSec,
        videoAspect = videoSettings.state.value.aspect,
        videoResolution = videoSettings.state.value.resolution,
        transcribeProvider = ::transcribePort,
        audioSaveEnabled = audioSettings.state.value.saveEnabled,
        audioAskBeforeSave = audioSettings.state.value.askBeforeSave,
        audioSpeakTool = audioSettings.state.value.speakTool,
        onSandboxCommand = { phoneRuntime.sandboxNote(StatusCopy.sandboxCommand(it, phoneRuntime.sandboxOnline())) },
        onSandboxProgress = { phoneRuntime.sandboxNote(StatusCopy.sandboxProgress(it, phoneRuntime.sandboxOnline())) },
        onSandboxPreparing = { phoneRuntime.sandboxNote(StatusCopy.RUNTIME_PREPARING) },
        onSandboxScript = { phoneRuntime.sandboxNote(StatusCopy.sandboxScript(phoneRuntime.sandboxOnline())) },
        imageOps = BitmapImageOps, runSpec = runSpec,
        userScreens = userScreens,
        scheduleTrigger = if (provenance.origin == RunOrigin.Ui) { trigger -> TriggerRuntime.schedule(service, trigger) } else null,
        scheduleAdmin = if (provenance.origin == RunOrigin.Ui) LocalScheduleAdmin(service) else null,
        childHost = childRunner,
        // When the user asks, write or rewrite personal skills (kept in the same place as self-learned ones, visible at once in settings)
        personalSkills = memoryRuntime.skills(),
        // Run records of the previous turns of this conversation (read-only; history_read accepts only turns of this conversation in runSpec)
        runRecords = RunStore(service).reader(),
        // The original notifications of these two days and the stored summaries by day, week and month (gathered by proactive ability): only for tasks the user started on the phone; not touched when proactive ability is off
        notices = if (provenance.origin == RunOrigin.Ui && !conditionCheck && FeatureFlags.get(service).proactive()) {
            (service.application as AiraApp).proactive.noticeSource()
        } else null,
        mcpServers = mcpEndpoints(),
        // General search is provided only when the user has explicitly configured and enabled it; otherwise browser search keeps being used.
        webSearch = com.ganguydhrubo.aira.settings.WebSearchSettings.get(service).service(),
        // The root tool is registered only on a rooted phone where the user turned on "Allow Aira to run root commands" (not given to subtasks or condition checks)
        root = phoneServices.shellManager.root.takeIf { !conditionCheck && it.commandsAllowed() }
            ?.let { r -> RootCommands(RootShell::su, r::commandsAllowed) { a -> if (a == null) r.suGone() else r.commandsDenied(a) } },
        // View/operate Aira itself; when the switch is off only read-only status is given
        self = selfPort,
        selfOperate = selfPort?.takeIf { FeatureFlags.get(service).selfOperate() },
        pluginTools = pluginTools, pluginScriptRunner = pluginRunner,
        pluginArgsDir = java.io.File(service.cacheDir, "plugin-args"))
    dispatcher = tools
    tools.manualControl = manualControl
    manualTargetNow = target@{
        if (stopPressed || job?.isActive != true || takeover?.handedOver == true) return@target null
        val frame = runState._frames.value ?: return@target null
        if (dispatcher?.surface == WEB) {
            val stack = webStack ?: return@target null
            val tab = stack.pool.current(key) ?: return@target null
            if (!runState._webOpen.value || stack.handedOver || stack.onBorrowedTab) return@target null
            TaskRun.ManualTarget(stack.screen, "web:${tab.id}", frame.width, frame.height, stack.host.width, stack.host.height)
        } else {
            val p = phone ?: return@target null
            val display = p.display.current ?: return@target null
            if (runState._webOpen.value || !a.previewAllowed()) return@target null
            TaskRun.ManualTarget(accessedPhone, "phone:${display.displayId}", frame.width, frame.height, display.width, display.height)
        }
    }
    side.launch { manualControl.state.collect { loop?.state?.value?.let(::publish) } }
    return RunTools(runApproval, promptHook, tools)
}

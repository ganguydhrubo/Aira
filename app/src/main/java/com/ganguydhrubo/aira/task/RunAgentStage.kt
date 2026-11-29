package com.ganguydhrubo.aira.task

import android.os.Build
import android.util.Log
import android.view.Display
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.cap.web.LazyWebPort
import com.ganguydhrubo.aira.cap.web.WebHandover
import com.ganguydhrubo.aira.cap.web.WebSites
import com.ganguydhrubo.aira.core.action.OutwardPacing
import com.ganguydhrubo.aira.core.agent.AgentLoop
import com.ganguydhrubo.aira.core.agent.ModelRouter
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.cap.web.WEB
import com.ganguydhrubo.aira.core.learn.knowledge.ChannelFacts
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.learn.replay.RouteMatcher
import com.ganguydhrubo.aira.core.run.RunInput
import com.ganguydhrubo.aira.core.run.RunOrigin
import com.ganguydhrubo.aira.core.tool.HandBack
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.takeover.HandoverActivity
import com.ganguydhrubo.aira.takeover.HandoverActivityCounter
import com.ganguydhrubo.aira.takeover.Takeover
import com.ganguydhrubo.aira.takeover.TakeoverPort
import com.ganguydhrubo.aira.takeover.stoppedAt
import com.ganguydhrubo.aira.task.TaskRun.Companion.TAG
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Run assembly: Agent loop and takeover
internal suspend fun TaskRun.assembleAgent(a: RunAssembly, m: RunModels, ph: RunPhone, taskGate: TaskGate, mem: RunMemory, rec: RunRecord, pr: RunPrompt, web: LazyWebPort?, t: RunTools, priorTurns: List<Turn>): AgentLoop {
    var runStore by a::runStore
    var dispatcher by a::dispatcher
    var mcpEvents by a::mcpEvents
    var liveFeed by a::liveFeed
    val model = m.model
    val light = m.light
    val decision = m.decision
    val routedLight = m.routedLight
    val lightFallbacks = m.lightFallbacks
    val knowledge = m.knowledge
    val phoneScreen = ph.phoneScreen
    val apps = mem.apps
    val speed = mem.speed
    val switches = mem.switches
    val memory = mem.memory
    val profileSnapshot = mem.profileSnapshot
    val utterances = mem.utterances
    val catalog = mem.catalog
    val sink = rec.sink
    val trace = rec.trace
    val userScreens = pr.userScreens
    val basePrompt = pr.basePrompt
    val personaLabel = pr.personaLabel
    val runSpec = pr.runSpec
    val runApproval = t.runApproval
    val promptHook = t.promptHook
    val tools = t.tools
    // The part of proactive ability gathered from notifications and eligible to be brought into the task: only for tasks the user started on the phone (not for schedules, channels, ones from the computer, nor condition checks and subtasks);
    // when proactive ability is off it is not touched (the object is not even built)
    val observed = if (provenance.origin == RunOrigin.Ui && !conditionCheck && FeatureFlags.get(service).proactive()) {
        try {
            (service.application as AiraApp).proactive.observedForTasks()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not read what was gathered from notifications: ${e.javaClass.simpleName}")
            null
        }
    } else null

    // The main model and the fallback providers both come from the snapshot taken at the start; changing settings during a run only affects the next task.
    val chainModels = m.mainFallbacks
    val chainProviderIds = m.mainProviderIds
    val agent = AgentLoop(
        model, tools,
        basePrompt,
        promptTransform = { promptHook.transform(it) },
        // Helper disconnect or being moved is only checked when this step is using the phone
        gate = { w ->
            if (phoneScreen.acquired && dispatcher?.surface != WEB) phone?.screen?.let { phoneRuntime.awaitUserPick(it, taskGate, w) }
            // A lock-screen cycle happened while waiting at the gate: actions prepared for the old screen are void, and the execution entry is replaced by an explanation of the result fed back to the model
            if (taskGate.pass({ phoneScreen.acquired && dispatcher?.surface != WEB }, w))
                throw com.ganguydhrubo.aira.core.safety.gate.ScreenRecoveryRequired()
        }, knowledge = knowledge, screenMaps = memoryRuntime.screenMaps(), sink = sink, trace = trace, installedApps = { apps },
        // Facts used to choose a channel: which apps are installed, which websites are logged in within Aira, and whether there is a built-in browser
        channelFacts = {
            val registry = WebSites.registry(service)
            ChannelFacts(
                installed = apps.map { it.first }.toSet(),
                loggedInSites = withContext(Dispatchers.IO) { registry.list().filter { it.loggedInByUser }.map { it.host }.toSet() },
                webAvailable = web != null,
                challengedSites = withContext(Dispatchers.IO) { registry.challengedSites() },
            )
        },
        maxSteps = env.evalHooks.maxSteps ?: runSpec.stepBudget ?: AgentLoop.UNLIMITED_STEPS,
        reviewFinalAnswer = false,
        inputTimeoutMs = TaskService.INPUT_TIMEOUT_MS,
        // Ask / autonomous: in ask mode only a step that spends money asks first (there is a confirmation gate and request_confirmation); in autonomous mode even payment is not asked.
        // If it started in ask mode and was switched to autonomous midway, it no longer asks from the next step; if it started autonomous, switching to ask is left for the next task
        confirmations = runApproval.gate(),
        approvals = runApproval,
        autonomous = runApproval.startedAutonomous,
        observed = observed,
        deskNote = brief,
        confirmTimeoutMs = TaskService.CONFIRM_TIMEOUT_MS,
        selfPackage = service.packageName,
        flags = speed,
        // Takes effect only when lightSteps is on, the light model can call tools, and it is not the same configuration or the same model group as the main model
        modelFallbacks = chainModels, modelChainProviderIds = chainProviderIds,
        router = routedLight?.let { ModelRouter(model, it, fallbacks = lightFallbacks) },
        intentJudge = if (provenance.origin == RunOrigin.Ui) light ?: model else null,
        intentDecision = if (provenance.origin == RunOrigin.Ui) decision else null,
        // Choosing a route is an auxiliary judgement: use the light model, and the main model if none is set
        routes = if (speed.replay) RouteMatcher(light ?: model, routeStore, knowledge, decision) { detail ->
            sink.event(RunEvent.State(System.currentTimeMillis(), "jev_route", detail))
        } else null,
        skills = catalog,
        memory = memory,
        interaction = service.interaction(conversationId, channelPeer),
        profileSnapshot = profileSnapshot,
        streamReplies = true,
        stages = chipStages.takeIf { Build.VERSION.SDK_INT >= 36 && provenance.origin == RunOrigin.Ui },
        userScreens = userScreens,
        // Contacting people or submitting within the same website or app in a row: a random time gap between the two
        outwardPacing = OutwardPacing.human(),
        personaLabel = personaLabel,
    )
    loop = agent
    liveFeed = agent.events.subscribe(liveEvents)
    mcpExternalId?.let { mcpEvents = (service.application as AiraApp).remoteTasks.attach(it, agent.events) }
    kit = LearnKit(switches, memory, utterances, tools, agent, catalog, knowledge, model, light, runStore, agent.flags.replay, priorTurns)
    return agent
}

internal suspend fun TaskRun.assembleTakeover(a: RunAssembly, agent: AgentLoop, ph: RunPhone, t: RunTools) {
    var webStack by a::webStack
    val side = a.side
    val tools = t.tools
    suspend fun <T> io(fallback: T, call: () -> T): T =
        withContext(Dispatchers.IO) { runCatching(call).getOrDefault(fallback) }
    // Subscribe to the home screen's accessibility events only during takeover: normally nobody subscribes, and the service does not copy events
    var counter: HandoverActivityCounter? = null
    var counting: Job? = null
    val handover = Takeover(object : TakeoverPort {
        override suspend fun agentTopTask() = phone?.let { p -> p.display.current?.let { d -> io(-1) { p.shell.topTaskId(d.displayId) } } } ?: -1
        override suspend fun targetTask() = phone?.screen?.target?.value?.taskId ?: -1
        override fun targetPackage() = phone?.screen?.target?.value?.packageName
        override suspend fun packageOf(taskId: Int) = phone?.let { p -> io(null) { p.shell.packageOfTask(taskId) } }
        override suspend fun displayOf(taskId: Int) = phone?.let { p -> io(-1) { p.shell.displayOfTask(taskId) } } ?: -1
        override suspend fun moveToMain(taskId: Int) = moveTask(taskId, Display.DEFAULT_DISPLAY)
        override suspend fun moveBack(taskId: Int) = moveBackToAgent(taskId)
        override suspend fun restoreTarget() = moveBackTarget(ph, fromMainOnly = true)
        override fun setSound(packageName: String, on: Boolean) {
            val p = phone ?: return
            // If what is handed over is the target app, count it by the copy the target belongs to; others by the original copy
            val user = p.screen.target.value?.takeIf { it.packageName == packageName }?.let { phoneRuntime.copyUser(it.userId) }
            if (on) {
                if (!p.audio.release(packageName, user)) Log.w(TAG, "could not restore sound of $packageName for takeover")
            } else {
                p.audio.opened(packageName, user)
            }
        }
        override fun unmute(packageName: String) {
            val p = phone ?: return
            val user = p.screen.target.value?.takeIf { it.packageName == packageName }?.let { phoneRuntime.copyUser(it.userId) }
            if (!p.audio.unmute(packageName, user)) Log.w(TAG, "could not restore sound of $packageName from pip takeover")
        }
        override fun muteAgain(packageName: String) {
            val p = phone ?: return
            val user = p.screen.target.value?.takeIf { it.packageName == packageName }?.let { phoneRuntime.copyUser(it.userId) }
            if (!p.audio.muteAgain(packageName, user)) Log.w(TAG, "could not mute again $packageName from pip takeover")
        }
        override fun watchInput(packageName: String) {
            counting?.cancel()
            val c = HandoverActivityCounter(packageName).also { counter = it }
            // Subscribe immediately: the first action that follows must not be missed
            val a11y = phone?.a11y ?: return
            counting = side.launch(start = CoroutineStart.UNDISPATCHED) {
                a11y.eventsFor(Display.DEFAULT_DISPLAY).collect { e ->
                    c.onEvent(Display.DEFAULT_DISPLAY, e.packageName, e.eventType, e.className, e.eventTime, e.windowId to e.source?.hashCode())
                }
            }
        }
        override suspend fun handoverActivity(): HandoverActivity? {
            val c = counter ?: return null
            val pm = service.packageManager
            val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(c.packageName, 0)).toString() }.getOrNull()
            return HandoverActivity(c.inputCount, stoppedAt(phone?.a11y?.let { phoneRuntime.mainWindowTitle(it, c.packageName) }, label, c.lastActivity))
        }
        override fun stopWatching() {
            counting?.cancel()
            counting = null
            counter = null
        }
        override suspend fun resume(result: HandBack) { inbox.send(RunInput.HandBack(result)) }
        override fun cancel() { inbox.cancel() }

        // Web UI: bring the current tab (the same page) to the home screen's takeover UI; the phone UI returns null and goes through moving the task
        override suspend fun showWeb(reason: String, key: Int): Boolean? {
            // If no web page was ever opened, it is not on the web UI
            val w = webStack ?: return null
            if (tools.surface != WEB) return null
            val message = takeoverMessage(runState._state.value)
            return withContext(Dispatchers.Main) {
                w.showForTakeover(reason, message, key, WebHandover.taskActions(service, key, this@assembleTakeover.key)) { takeover?.waitKey }
            }
        }

        override fun webBusy() = WebHandover.loginOpen

        override suspend fun returnWeb(loggedIn: Boolean): HandoverActivity? =
            webStack?.let { w -> withContext(Dispatchers.Main) { w.returnFromTakeover(loggedIn) } }
    }, side, queue = service.takeoverQueue, remind = { service.refreshNotifications(this@assembleTakeover) })
    takeover = handover
    handoverRef = handover

    side.launch {
        agent.state.collect {
            if (it == TaskState.Idle) return@collect
            if (it is TaskState.Running && it.preview != null && (gate?.movedAwayPending == true || gate?.userOnPagePending == true || manualControl.state.value != com.ganguydhrubo.aira.core.run.ManualControl.State.Automatic)) return@collect
            val previous = runState._state.value as? TaskState.Running
            if (it is TaskState.Running && previous != null && previous.preview != it.preview &&
                previous.copy(preview = it.preview) == it) {
                // Text increments only refresh the chat; notifications, takeover and device wake do not need to rerun for every token.
                synchronized(runState.publishLock) { if (!runState.ended) runState.setState(it) }
                return@collect
            }
            handover.onState(it)
            publish(it)
            env.evalHooks.answerFor(it)?.let { answer -> agent.answerInput(answer) }
            env.evalHooks.decisionFor(it)?.let { approved -> agent.answerConfirmation(approved) }
        }
    }
    // When another task's takeover enters or leaves the queue, this task's takeover notification must change with it (move to the front, or have one more behind it)
    if (parallel) side.launch { service.takeoverQueue.changes.collect { service.refreshNotifications(this@assembleTakeover) } }
    side.launch {
        combine(handover.stage, handover.problem) { stage, _ -> stage }.collect {
            runState._takeoverStage.value = it
            service.refreshNotifications(this@assembleTakeover)
        }
    }
}

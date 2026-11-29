package com.ganguydhrubo.aira

import android.app.Application
import android.content.ComponentCallbacks2
import android.net.Uri
import android.util.Log
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.voice.ondevice.OnDeviceEngines
import com.ganguydhrubo.aira.cap.phone.PhoneServices
import com.ganguydhrubo.aira.cap.sandbox.AndroidSandbox
import com.ganguydhrubo.aira.cap.sandbox.AttachmentLimits
import com.ganguydhrubo.aira.cap.sandbox.Attachments
import com.ganguydhrubo.aira.cap.sandbox.RuntimePreparer
import com.ganguydhrubo.aira.cap.sandbox.SandboxDirs
import com.ganguydhrubo.aira.cap.sandbox.SandboxOwner
import com.ganguydhrubo.aira.cap.sandbox.SandboxState
import com.ganguydhrubo.aira.cap.sandbox.ShareExporter
import com.ganguydhrubo.aira.cap.sandbox.SkillsSync
import com.ganguydhrubo.aira.cap.sandbox.WorkspaceKey
import com.ganguydhrubo.aira.cap.web.SiteRegistry
import com.ganguydhrubo.aira.cap.web.WebFiles
import com.ganguydhrubo.aira.cap.web.WebOwner
import com.ganguydhrubo.aira.cap.web.cdp.WebDevtools
import com.ganguydhrubo.aira.capsule.AppForeground
import com.ganguydhrubo.aira.capsule.CapsuleController
import com.ganguydhrubo.aira.chat.AndroidBranchWorkspace
import com.ganguydhrubo.aira.chat.AutoArchive
import com.ganguydhrubo.aira.chat.ConversationDeleter
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.chat.CurrentChat
import com.ganguydhrubo.aira.chat.ProjectDeleter
import com.ganguydhrubo.aira.chat.ProjectStore
import com.ganguydhrubo.aira.chat.SharedDraftStore
import com.ganguydhrubo.aira.chat.WorkspaceResolver
import com.ganguydhrubo.aira.frontdesk.DeskRegistry
import com.ganguydhrubo.aira.task.ConfirmationNotifier
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.cap.sandbox.SandboxStatus
import com.ganguydhrubo.aira.core.run.Outbox
import com.ganguydhrubo.aira.core.run.RunStore
import com.ganguydhrubo.aira.core.model.usage.UsageLedger
import com.ganguydhrubo.aira.core.workspace.SandboxTree
import com.ganguydhrubo.aira.i18n.AppLanguage
import com.ganguydhrubo.aira.i18n.ResourceTexts
import com.ganguydhrubo.aira.i18n.UiText
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.memory.AppLearningActions
import com.ganguydhrubo.aira.memory.MemoryRuntime
import com.ganguydhrubo.aira.record.DetailedTraces
import com.ganguydhrubo.aira.knowledge.FileRouteStore
import com.ganguydhrubo.aira.settings.ApprovalControl
import com.ganguydhrubo.aira.settings.ApprovalStore
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.settings.ProviderStore
import com.ganguydhrubo.aira.settings.proactiveTarget
import com.ganguydhrubo.aira.settings.proactiveTargeted
import com.ganguydhrubo.aira.settings.ttsModel
import com.ganguydhrubo.aira.task.FileChildRunStore
import com.ganguydhrubo.aira.task.FileOutboxStore
import com.ganguydhrubo.aira.task.FileRunStateStore
import com.ganguydhrubo.aira.task.LocalChannel
import com.ganguydhrubo.aira.task.RemoteTaskHub
import com.ganguydhrubo.aira.task.ResourceScheduler
import com.ganguydhrubo.aira.task.RunRecovery
import com.ganguydhrubo.aira.task.TaskCenterState
import com.ganguydhrubo.aira.task.TaskEnvironment
import com.ganguydhrubo.aira.task.TaskRecovery
import com.ganguydhrubo.aira.task.TaskService
import com.ganguydhrubo.aira.task.TriggerOutcomes
import com.ganguydhrubo.aira.task.TriggerRuntime
import com.ganguydhrubo.aira.teach.TeachRuntime
import com.ganguydhrubo.aira.chat.ui.AttachFiles
import com.ganguydhrubo.aira.chat.ui.ChatCopy
import com.ganguydhrubo.aira.chat.ui.ChatViewModel
import com.ganguydhrubo.aira.chat.ui.TaskActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * App container: every service shared across the process is built once here and handed to the Android entry points (UI, services, broadcasts, providers) through their own Owner interfaces;
 * other code gets them via constructor parameters. The helper processes (HelperMain, ShellService) have no such object and use none of these services.
 */
class AiraApp : Application(), WebOwner, SandboxOwner, TaskEnvironment.Owner, PhoneServices.Owner,
    MemoryRuntime.Owner, ProviderStore.Owner, FileRouteStore.Owner, TaskRecovery.Owner,
    com.ganguydhrubo.aira.settings.VoiceSettings.Owner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Scope that outlives the page: wrap-up work that must finish after the page is destroyed (e.g. writing a call transcript back) goes here. */
    val appScope: CoroutineScope get() = scope

    /** Phone capability services: the built-in helper, the shared shell connection, pairing, and the "go to settings" prompt. */
    override val phone: PhoneServices by lazy { PhoneServices(this) }

    /** Entry point for DevTools sessions of web tabs: one per process; when it cannot connect, the built-in helper connects on its behalf. */
    override val webDevtools: WebDevtools by lazy { WebDevtools(phone.hub::openDevtoolsSocket) }

    /** Upper limit on the total number of tabs shared by every task's tab pool. */
    val resources = ResourceScheduler()
    val detailedTraces by lazy { DetailedTraces(this) }

    val remoteTasks by lazy { RemoteTaskHub(this) }
    internal fun workflowInterrupted(attemptId: String) {
        scope.launch(Dispatchers.IO) { workflows.complete(attemptId, false, "", "interrupted") }
    }
    /** At this step the user had already paused Aira at the task service door: record a failure; the flow stops at pending confirmation and the user decides after resuming. */
    internal fun workflowPaused(attemptId: String) {
        scope.launch(Dispatchers.IO) { workflows.complete(attemptId, false, "", com.ganguydhrubo.aira.core.run.PauseFlag.REASON) }
    }
    val workflows by lazy {
        com.ganguydhrubo.aira.workflow.WorkflowRuntime(
            com.ganguydhrubo.aira.workflow.WorkflowStore(
                java.io.File(filesDir, com.ganguydhrubo.aira.workflow.WorkflowStore.FILE),
                com.ganguydhrubo.aira.settings.KeystoreKeyCipher("aira-workflows"),
            ),
            com.ganguydhrubo.aira.settings.AiraPause.get(this),
        ) { dispatch -> TaskService.startWorkflow(this, dispatch.attemptId) }
    }


    /** Calls: the settings page owns the switches and credentials; CallRuntime hosts local state and live voice, and AndroidPhoneCallPort is the tool entry handed to the model. */
    private val callRuntime = lazy { com.ganguydhrubo.aira.calls.CallRuntime(this) }
    val calls by callRuntime
    internal val runningCalls get() = if (callRuntime.isInitialized()) calls else null
    val callPort by lazy { com.ganguydhrubo.aira.calls.AndroidPhoneCallPort(calls) }

    /** Conversations and running tasks read by the web console; read-only, takes no part in task execution. */
    val remoteCompanion by lazy {
        com.ganguydhrubo.aira.chat.RemoteConversationReader(conversations) { taskState.runs.value }
    }

    /** Wake/unlock of the home screen authorised on this device; computer connection and unattended scheduled tasks share the same deterministic flow. */
    val deviceAccess by lazy { com.ganguydhrubo.aira.device.AndroidDeviceAccess(this) { phone.hub.shell.value } }

    /**
     * Computer connection (MCP): the switch, the access token (stored encrypted like a provider's key), and listening. The LAN kind is off by default;
     * the USB kind is opened by the computer through adb and lasts only until this shutdown (the boot number matches what `settings get global boot_count` reads in the shell).
     */
    val mcp by lazy {
        val settingsDir = java.io.File(filesDir, "settings")
        val settings = com.ganguydhrubo.aira.settings.McpSettings(settingsDir, com.ganguydhrubo.aira.settings.KeystoreKeyCipher("aira-mcp-token"))
        val history = com.ganguydhrubo.aira.task.PhoneHistory(conversations, com.ganguydhrubo.aira.record.RunStore(this), detailedTraces.store,
            allowed = { settings.historyEnabled.value }, live = { remoteTasks.list(100) })
        com.ganguydhrubo.aira.mcp.McpRuntime(this, settings,
            com.ganguydhrubo.aira.settings.McpUsbSettings(settingsDir,
                bootId = { android.provider.Settings.Global.getString(contentResolver, android.provider.Settings.Global.BOOT_COUNT) ?: "null" },
                infoFile = { getExternalFilesDir(null)?.let { java.io.File(it, com.ganguydhrubo.aira.core.mcp.McpUsb.INFO_FILE) } },
                migrateTaskOwner = remoteTasks::migrateUsbOwner),
            remoteTasks, deviceAccess,
            com.ganguydhrubo.aira.settings.RelaySettings(settingsDir, com.ganguydhrubo.aira.settings.KeystoreKeyCipher("aira-remote-relay")),
            history, callPort, remoteCompanion)
    }
    val childRuns by lazy { FileChildRunStore(java.io.File(filesDir, "children-v3.json")) }

    /** Settings for external MCP servers (separate from the inbound settings of "Connect computer"). */
    val mcpServers by lazy {
        com.ganguydhrubo.aira.settings.McpServerStore(
            java.io.File(filesDir, "settings"),
            com.ganguydhrubo.aira.settings.KeystoreKeyCipher("aira-mcp-servers"),
            stdio = com.ganguydhrubo.aira.core.cap.mcp.McpStdioLauncher { workspace, argv, environment ->
                val process = AndroidSandbox(this, SandboxState.get(this)).openProcess(workspace, argv, null, environment)
                object : com.ganguydhrubo.aira.core.cap.mcp.McpStdioProcess {
                    override val stdin get() = process.stdin
                    override val stdout get() = process.stdout
                    override val stderr get() = process.stderr
                    override fun close() = process.close()
                }
            },
            catalog = com.ganguydhrubo.aira.settings.McpCatalogAssets.load(this),
            packageProvisioner = com.ganguydhrubo.aira.mcp.McpPackageManager(AndroidSandbox(this, SandboxState.get(this))),
        )
    }
    /** Installed plugins: zip install, enable/disable and read-only skills; at task start the skill catalogue gets one fixed snapshot. */
    val plugins by lazy {
        com.ganguydhrubo.aira.plugin.PluginRegistry(filesDir, scope,
            log = { msg, e -> Log.w("AiraPlugin", msg, e) })
    }

    /** Personas: named custom prompt layers, stored in the settings directory; not encrypted, contain no keys. */
    val personas by lazy { com.ganguydhrubo.aira.settings.PersonaStore(java.io.File(filesDir, "settings")) }
    override val tabBudget get() = resources.tabBudget

    /** The page that stays running in the background after a task ends; when it is closed, the reason is noted on the source conversation's turn (the chat page shows "Background web page closed" under that turn). */
    override val pageKeeper: com.ganguydhrubo.aira.cap.web.PageKeeper by lazy {
        com.ganguydhrubo.aira.cap.web.PageKeeper(this, tabBudget).also { k ->
            k.onClosed = { p, reason ->
                p.runId?.let { runId ->
                    scope.launch(Dispatchers.IO) {
                        runCatching { conversations.updateTurn(p.conversationId, runId) { it.copy(keptPageClosed = reason.wire) } }
                            .onFailure { android.util.Log.w("AiraApp", "could not note the kept page closing", it) }
                    }
                }
            }
        }
    }

    /** Memory, personal skills, switches and result-card prompts. */
    override val memory: MemoryRuntime by lazy { MemoryRuntime(this) }

    /** This device's token usage ledger: every call of every model built from the model config is recorded here. */
    val usage: UsageLedger by lazy { UsageLedger(java.io.File(filesDir, "usage-v1.json")) }

    /** Model config and keys; every model built is wrapped with metering and recorded to [usage]. */
    override val providers: ProviderStore by lazy {
        ProviderStore.create(this, usage, "Aira/${BuildConfig.VERSION_NAME}", usage::providerTokensToday,
            proactiveUsage = usage::proactiveTokensToday, proactiveLimit = { FeatureFlags.get(this).proactiveDailyTokenBudget() },
            proactiveCalls = usage::proactiveCallsToday, externalConfigReferences = conversations::referencedModelConfigIds).also { store ->
            voiceSettings.reconcileTtsChoice(store)
            scope.launch(Dispatchers.Main.immediate) {
                store.providers.collect { voiceSettings.reconcileTtsChoice(store) }
            }
        }
    }

    /** Speech-to-text choice: one per process, so a change on the settings page shows in the input box immediately (two instances cannot see each other's set). */
    val speech: com.ganguydhrubo.aira.voice.SpeechSettings by lazy { com.ganguydhrubo.aira.voice.SpeechSettings.get(this) }

    /** Entry point for voice input, shared by the input box and the floating capsule. */
    val voice: com.ganguydhrubo.aira.voice.VoiceInput by lazy { com.ganguydhrubo.aira.voice.VoiceInput(this, speech, providers) }

    /** Sign in with ChatGPT: runs in the App's scope and keeps a foreground service up to hold the process meanwhile (see [com.ganguydhrubo.aira.settings.ChatGptSignIns]). */
    val chatGptSignIn by lazy {
        com.ganguydhrubo.aira.settings.ChatGptSignIns(scope,
            keepAlive = { com.ganguydhrubo.aira.settings.ChatGptSignInService.start(this) },
            log = { msg, e -> Log.w("AiraChatGpt", msg, e) })
    }

    /** Experience routes. */
    override val routes: FileRouteStore by lazy { FileRouteStore.create(this) }

    /** Restoring system changes left behind by an abnormal exit; running tasks are registered here. */
    override val taskRecovery: TaskRecovery by lazy { TaskRecovery(this, phone.sharedShell) }

    /** Run ledger and delivery ledger: one per process, shared by the task service and the recovery at start (the same file cannot have two instances). */
    val runStore: RunStore by lazy { FileRunStateStore(java.io.File(filesDir, "runs-v3.json")) }
    val outbox: Outbox by lazy { Outbox(FileOutboxStore(java.io.File(filesDir, "outbox-v3.json"))) }

    /** Persistent queue of the next task in the same conversation: both what the user queued explicitly and the guided fallback live here, shared by the task service and the UI. */
    val followUpQueue: com.ganguydhrubo.aira.task.FollowUpQueue by lazy {
        com.ganguydhrubo.aira.task.FollowUpQueue(
            com.ganguydhrubo.aira.task.FileFollowUpQueueStore(java.io.File(filesDir, "followups-v1.json")),
        )
    }

    /** Cleanup for unfinished runs (mark interrupted, re-deliver, notify): done once per process, called by both App start and task service start. */
    val runRecovery: RunRecovery by lazy {
        val app = this
        fun localChannel(scheduled: Boolean) = LocalChannel { _, delivery ->
            TaskService.ensureChannels(app)
            TaskService.notifyDelivery(app, delivery, TaskService.nextResultId(), scheduled)
        }
        val local = localChannel(scheduled = false)
        val labels = com.ganguydhrubo.aira.ui.ToolLabels(com.ganguydhrubo.aira.core.assembly.knownTools())
        RunRecovery(runStore, outbox, { id -> if (id == LocalChannel.ID) local else null }, object : TriggerOutcomes {
            override fun interrupted(key: String, reason: String) = TriggerRuntime.interrupted(app, key, reason)
            override fun delivered(key: String) = TriggerRuntime.delivered(app, key)
            override fun actionFailed(key: String, reason: String) = TriggerRuntime.actionFailed(app, key, reason)
        }, conversations, scope, records = com.ganguydhrubo.aira.record.RunStore(app).reader(), label = labels::label,
            appLabel = { com.ganguydhrubo.aira.task.ConfirmationNotifier.appLabel(app, it) },
            languageTag = { com.ganguydhrubo.aira.i18n.AppLanguage.resolved(app).tag },
            scheduledLocalChannel = localChannel(scheduled = true))
    }

    /** Site registry (logged-in sites and so on): shared by the settings page and the tab pool. */
    override val webSites: SiteRegistry by lazy { SiteRegistry(java.io.File(filesDir, "web")) }

    /** Tree lock for `files/sandbox/`: install, reset, commands, downloads and attachments all write under its permit. */
    override val sandboxTree = SandboxTree()

    /** Where a task gets its model source, the evaluation hook and the screen-picture switch from the App. */
    override val tasks = TaskEnvironment()

    /** Sandbox state: updated by the install service; the settings page and the Agent see the same copy. */
    override val sandboxState: SandboxState by lazy { SandboxState(this) }

    /** Conversation records: one per process, shared by the task service, the chat UI and the result-card buttons. */
    val conversations: ConversationStore by lazy { ConversationStore(this) }

    /**
     * Questions during a phone call that have not been answered: the question is written into its conversation, the owner answers in the conversation or in the notification, and whichever comes first counts.
     * Writing the conversation runs on a separate IO lane, so questions and answers reach disk in order.
     */
    val ownerQuestions: com.ganguydhrubo.aira.calls.OwnerQuestions by lazy {
        val io = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1)
        com.ganguydhrubo.aira.calls.OwnerQuestions(
            write = { id, turn -> scope.launch(io) { runCatching { conversations.append(id, turn) } } },
            askedLine = { question, notified ->
                tr(R.string.calls_owner_ask_line, question) + if (notified) "" else "\n" + tr(R.string.calls_owner_ask_notify_off)
            },
            answeredLine = { tr(R.string.calls_owner_ask_answered) },
            withdrawnLine = { tr(R.string.calls_owner_ask_withdrawn) },
        )
    }

    /** Project definitions: one per process. */
    val projects: ProjectStore by lazy { ProjectStore(this) }

    /** Resolver from conversation id to workspace (does not depend on [chat], to avoid a circular lazy). */
    val workspaceResolver: WorkspaceResolver by lazy { WorkspaceResolver(conversations, projects) }

    /** Drafts from system share that have not been sent yet, and their private attachment copies. */
    val sharedDrafts: SharedDraftStore by lazy { SharedDraftStore(java.io.File(filesDir, "shared-drafts")) }

    /** Terminal the user opens themselves (per workspace): entered only from the UI, never handed to any task, and writes no run record. */
    val terminals: com.ganguydhrubo.aira.terminal.TerminalHub by lazy {
        com.ganguydhrubo.aira.terminal.TerminalHub(this, conversations, projects)
    }

    /** Delete a project: stop the current tasks of its conversations, delete the conversations and project definition inside it, and clear the shared workspace `p-<id>`. */
    val projectDeleter: ProjectDeleter by lazy {
        val app = this
        ProjectDeleter(
            projects, conversations, taskState.activeConversations,
            cancelTasks = { id -> taskState.runs.value.filter { it.conversationId == id }.forEach { TaskService.cancel(app, it.key) } },
            schedulesOf = { id -> TriggerRuntime.list(app).filter { it.threadId == id }.map { it.id } },
            deleteProjectWorkspace = { pid -> SandboxDirs(app).deleteWorkspace(WorkspaceKey.Project(pid)) },
            forgetRemoteTasks = { id ->
                if (com.ganguydhrubo.aira.core.remote.RemoteTaskService.isConversation(id)) remoteTasks.forget(id)
            },
            onDeleted = { pid, ids ->
                val imports = com.ganguydhrubo.aira.task.DeviceImportStore.get(app)
                imports.removeWorkspace(WorkspaceKey.Project(pid).wire)
                ids.forEach(imports::removeConversation)
            },
        )
    }

    private val deskRegistry = lazy { DeskRegistry(this) }

    /** One resident foreground per conversation: the chat page, voice calls and other entries get the same foreground, its tool executor and its background from here. */
    val desks: DeskRegistry by deskRegistry

    /**
     * Asked by the task service: when run runKey ends with end, is a foreground following this run that will state the outcome itself (see [DeskRegistry.reportsEnding]);
     * if so, the task no longer sends "Task complete" itself. If no foreground has been built yet, none is built for this question.
     */
    val deskReportsEnding: (runKey: String, end: TaskState) -> Boolean =
        { runKey, end -> deskRegistry.isInitialized() && desks.reportsEnding(runKey, end) }

    /** Delete a conversation (long press in the sidebar): stop its current task and delete the workspace (a conversation in a project keeps the shared workspace), keep scheduled tasks. */
    val conversationDeleter: ConversationDeleter by lazy {
        val app = this
        ConversationDeleter(
            conversations, taskState.activeConversations,
            forgetRemoteTasks = { id ->
                if (com.ganguydhrubo.aira.core.remote.RemoteTaskService.isConversation(id)) remoteTasks.forget(id)
            },
            cancelTasks = { id -> taskState.runs.value.filter { it.conversationId == id }.forEach { TaskService.cancel(app, it.key) } },
            schedulesOf = { id -> TriggerRuntime.list(app).filter { it.threadId == id }.map { it.id } },
            deleteWorkspace = { id ->
                // The workspace holds attachments, screens sent by the user and files written by tasks; commands in the sandbox can reach it, so deleting it is mutually exclusive with commands, import and reset
                SandboxDirs(app).deleteWorkspace(WorkspaceKey.Conversation(id))
            },
            isSharedWorkspace = { id -> workspaceResolver.isShared(id) },
            onDeleted = { id -> com.ganguydhrubo.aira.task.DeviceImportStore.get(app).removeConversation(id) },
        )
    }

    /** Screens sent by the user (stored in the workspace along with their own conversation). */
    val userScreens: com.ganguydhrubo.aira.chat.UserScreenFiles by lazy { com.ganguydhrubo.aira.chat.UserScreenFiles(this) }

    /** Global ask / autonomous setting: one per process, shared by the settings page and every task. */
    val approvals: ApprovalStore by lazy { ApprovalStore(java.io.File(filesDir, "approvals.json")) }

    val appAccess: com.ganguydhrubo.aira.settings.AppAccessStore by lazy {
        com.ganguydhrubo.aira.settings.AppAccessStore(java.io.File(filesDir, "app-access.json"))
    }

    /** Proactive capability: notification allowlist, listening and the local inbox. */
    val proactive by lazy {
        com.ganguydhrubo.aira.proactive.ProactiveRuntime.create(this,
            { com.ganguydhrubo.aira.proactive.AppGate.of(appAccess.current()) },
            appAccess.state.map { com.ganguydhrubo.aira.proactive.AppGate.of(it) }.distinctUntilChanged(),
            com.ganguydhrubo.aira.proactive.TriageHooks(
            target = { providers.proactiveTarget() }, model = { call -> providers.proactiveTargeted(call) },
            tokensToday = { usage.proactiveTokensToday() }, callsToday = { usage.proactiveCallsToday() },
            usageVersion = { usage.version }, busy = taskState.busy,
        )) { phone.shellManager.commandRunner }
    }

    /** Home recommended tasks. When the file does not exist yet, the UI initialises it once with the built-in examples in the current language. */
    val recommendedTasks: com.ganguydhrubo.aira.settings.RecommendedTaskStore by lazy {
        com.ganguydhrubo.aira.settings.RecommendedTaskStore(java.io.File(filesDir, com.ganguydhrubo.aira.settings.RecommendedTaskStore.FILE))
    }

    val savedChecklists by lazy {
        com.ganguydhrubo.aira.chat.SavedChecklistStore(
            java.io.File(filesDir, com.ganguydhrubo.aira.chat.SavedChecklistStore.FILE),
            com.ganguydhrubo.aira.settings.KeystoreKeyCipher("aira-saved-checklists"),
        )
    }

    /** The global ask / autonomous setting and each task's own copy; "Autonomous mode" in developer options changes it through this. */
    val approvalControl: ApprovalControl by lazy { ApprovalControl(approvals) }

    /** The queue and display state of each Run follow the App process, so the same copy keeps being used when the Service is rebuilt. */
    val taskState = TaskCenterState()

    /** The long-lived personal main conversation and its independent tasks, held by the process. */
    val personal by lazy { com.ganguydhrubo.aira.personal.PersonalRuntime(this) }

    /** Whether Aira's own UI is visible right now. */
    val foreground = AppForeground()

    /** In-process UI requests for self actions (open an Aira page/file); sent by the task service, handled by MainActivity. */
    val selfUi = com.ganguydhrubo.aira.self.SelfUi()

    /** Update mirrors: the user can add, delete, edit and reorder them; checking for updates and downloading both follow it, and the official GitHub is always the fallback. */
    val updateMirrors: com.ganguydhrubo.aira.about.UpdateMirrorStore by lazy {
        com.ganguydhrubo.aira.about.UpdateMirrorStore(java.io.File(filesDir, com.ganguydhrubo.aira.about.UpdateMirrorStore.FILE))
    }

    /** Update check: the new version found follows the process, so the red dots in the sidebar, settings home and About page look at the same copy. */
    val updates: com.ganguydhrubo.aira.about.UpdateChecker by lazy {
        com.ganguydhrubo.aira.about.UpdateChecker(java.io.File(filesDir, "update-v1.json"), BuildConfig.VERSION_NAME,
            mirrorSettings = updateMirrors::snapshot,
            deviceAbis = android.os.Build.SUPPORTED_ABIS.toList())
    }

    internal val apkUpdater by lazy {
        com.ganguydhrubo.aira.about.ApkUpdater(this, mirrorSettings = updateMirrors::snapshot)
    }
    internal val automaticUpdates by lazy { com.ganguydhrubo.aira.about.AutomaticUpdates(this, apkUpdater) }

    /** The floating capsule over other Apps. */
    val capsule: CapsuleController by lazy { CapsuleController(this, taskState, foreground, resources.takeoverQueue) }

    /** Aira's own read-aloud player: one per process, shared by "Read aloud" in chat and the test on the settings page. */
    val voicePlayer by lazy { com.ganguydhrubo.aira.voice.VoicePlayer(this) }
    override val voiceSettings by lazy {
        com.ganguydhrubo.aira.settings.VoiceSettings(getSharedPreferences(FeatureFlags.PREFS, MODE_PRIVATE))
    }

    /** Play a piece of audio in the workspace (a generated result); does nothing when it cannot be read. */
    private suspend fun playWorkspaceAudio(conversationId: String, path: String) {
        val prefix = com.ganguydhrubo.aira.core.workspace.SandboxPaths.WORKSPACE + "/"
        if (!path.startsWith(prefix)) return
        val rel = path.removePrefix(prefix)
        if (rel.isEmpty() || rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return
        val dirs = com.ganguydhrubo.aira.cap.sandbox.SandboxDirs(this)
        val key = workspaceResolver.resolve(conversationId)
        val bytes = dirs.tree.shared {
            dirs.gate.openRead(dirs.workspace(key), rel).use { g ->
                if (g.size > 20L * 1024 * 1024) null else g.read(0, g.size.toInt())
            }
        } ?: return
        val mime = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(path.substringAfterLast('.', "").lowercase())
            ?.takeIf { it.startsWith("audio/") } ?: "audio/wav"
        voicePlayer.play(bytes, mime)
    }

    /** Synthesise one sentence and play it on this device; skipped when turned off or not configured, and failures are left to the chat page to show. */
    internal suspend fun speak(
        text: String,
        synthesize: suspend (String) -> Unit = { words ->
            val voiceModels = com.ganguydhrubo.aira.voice.model.VoiceModelEnvironment.get(this)
            if (voiceModels.tts.migrated) {
                com.ganguydhrubo.aira.media.readAloudMigrated(
                    words,
                    voiceSettings,
                    this,
                    voiceModels.tts,
                    play = { model, requests, streaming -> voicePlayer.playRequests(model, requests, streaming) },
                )
            } else {
                com.ganguydhrubo.aira.media.readAloud(
                    words,
                    voiceSettings,
                    model = { choice, caps -> ProviderStore.get(this).ttsModel(choice, caps) },
                    play = { model, requests, streaming -> voicePlayer.playRequests(model, requests, streaming) },
                )
            }
        },
    ) = synthesize(text)

    /**
     * Open a video from the workspace in the system player: copy it through the gate to the cache relay area and then hand it over; the workspace itself is not exposed.
     * The relay area keeps only the latest copy (the previous one is deleted when another is played), and the rest are cleared at start.
     */
    private suspend fun playWorkspaceVideo(conversationId: String, path: String) {
        val dirs = com.ganguydhrubo.aira.cap.sandbox.SandboxDirs(this)
        val root = java.io.File(cacheDir, VIDEO_PLAY_DIR)
        val staging = com.ganguydhrubo.aira.cap.web.UploadStaging(
            root,
            dirs.gate,
            maxFileBytes = com.ganguydhrubo.aira.media.AndroidVideoPort.MAX_BYTES,
            maxTotalBytes = com.ganguydhrubo.aira.media.AndroidVideoPort.MAX_BYTES,
        )
        val staged = dirs.tree.shared {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                root.listFiles()?.forEach { it.deleteRecursively() }
                staging.stage(dirs.workspace(workspaceResolver.resolve(conversationId)), listOf(path))
            }
        }
        val file = (staged as? com.ganguydhrubo.aira.cap.web.UploadStaging.Result.Ok)?.staged?.files?.firstOrNull() ?: return
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.videoplay", file)
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW)
            .setDataAndType(uri, "video/*")
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(intent) }
    }

    /** Take the first frame of a workspace video as the chat card cover (decoded directly on the gate handle, no copy of the video); returns null when it cannot be read. */
    private suspend fun videoPoster(conversationId: String, path: String): android.graphics.Bitmap? =
        com.ganguydhrubo.aira.media.AndroidVideoPort(this, conversationId).poster(path, maxSide = 320)

    /** Manual demonstration. Built in onCreate; accessibility events before that are not collected. */
    lateinit var teach: TeachRuntime
        private set
    val teachReady: Boolean get() = ::teach.isInitialized

    /** The chat page state follows the process: when the UI is closed and reopened, the steps of the running task are still there. */
    val chat: ChatViewModel by lazy {
        val app = this
        ChatViewModel(
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            taskState.state,
            taskState.takeoverStage,
            object : TaskActions {
                override fun start(goal: String, conversationId: String) = TaskService.start(app, goal, conversationId)
                override fun steer(conversationId: String, messageId: String, text: String) = TaskService.start(app, text, conversationId, messageId)
                override fun enqueueFollowUp(conversationId: String, messageId: String, text: String, startIfIdle: Boolean) =
                    TaskService.enqueueFollowUp(app, conversationId, messageId, text, startIfIdle = startIfIdle)
                override fun cancelFollowUp(conversationId: String, messageId: String): Boolean =
                    app.followUpQueue.cancel(messageId) != null
                override fun drainFollowUps(conversationId: String) = TaskService.drainFollowUps(app, conversationId)
                override fun withdrawSteer(conversationId: String, messageId: String) = taskState.run(conversationId)?.withdrawSteer(messageId) ?: false
                override fun cancel() = TaskService.cancel(app)
                override fun resume() = TaskService.resume(app)
                override fun takeOver() = TaskService.takeOver(app)
                override fun handBack() = TaskService.handBack(app)
                override fun finishedMyself() = TaskService.finishedMyself(app)
                override fun skip() = TaskService.skip(app)
                override fun answer(text: String) = TaskService.answer(app, text)
                override fun approve(key: Int) = TaskService.approve(app, key)
                override fun decline(key: Int) = TaskService.decline(app, key)
                override fun show(conversationId: String) = taskState.show(conversationId)

                // At the moment of the press, switch to that conversation's task id: later, even if the conversation is switched or that task changes, the action will not land on another task
                private fun key(conversationId: String) = taskState.run(conversationId)?.key
                override fun cancelIn(conversationId: String) { key(conversationId)?.let { TaskService.cancel(app, it) } }
                override fun resumeIn(conversationId: String) { key(conversationId)?.let { TaskService.resume(app, it) } }
                override fun takeOverIn(conversationId: String) { key(conversationId)?.let { TaskService.takeOver(app, runKey = it) } }
                override fun handBackIn(conversationId: String) { key(conversationId)?.let { TaskService.handBack(app, runKey = it) } }
                override fun finishedMyselfIn(conversationId: String) { key(conversationId)?.let { TaskService.finishedMyself(app, runKey = it) } }
                override fun skipIn(conversationId: String) { key(conversationId)?.let { TaskService.skip(app, runKey = it) } }
                override fun answerIn(conversationId: String, text: String) { key(conversationId)?.let { TaskService.answer(app, text, it) } }
                override fun approveIn(conversationId: String, key: Int) { key(conversationId)?.let { TaskService.approve(app, key, it) } }
                override fun declineIn(conversationId: String, key: Int) { key(conversationId)?.let { TaskService.decline(app, key, it) } }
                override fun togglePipSoundIn(conversationId: String) { taskState.run(conversationId)?.togglePipSound() }
            },
            conversations,
            mainModels = com.ganguydhrubo.aira.chat.ui.ProviderMainModelCatalog(providers),
            // While waiting for the owner's reply during a call, the next sentence in this conversation is the reply
            ownerAnswer = { id, text -> ownerQuestions.answerIn(id, text) },
            followUps = followUpQueue.changes,
            serviceBusy = taskState.busy,
            appLabel = { ConfirmationNotifier.appLabel(app, it) },
            // An App was opened on the virtual screen, or the built-in browser is in use: picture-in-picture has something to show (an empty screen alone does not count)
            screenOpen = tasks.previewOpen
                .stateIn(scope, SharingStarted.Eagerly, tasks.agentAppShown.value || tasks.webScreenOpen.value),
            endedRunId = taskState.endedRunId,
            // Take each conversation's own task, not the one the service exposes (in parallel that is a different task being shown)
            liveRunId = { taskState.run(it)?.runId?.value },
            endedRunIds = taskState.endedRunIds,
            parallelFlag = { FeatureFlags.get(app).speedFlags().parallelTasks },
            shownTask = taskState.shownTask,
            activeConversations = taskState.activeConversations,
            runGoal = { taskState.run(it)?.goal },
            runState = { taskState.run(it)?.state },
            runStage = { taskState.run(it)?.takeoverStage },
            runNotes = memory.notes,
            learning = AppLearningActions(app, memory),
            memoryItems = memory.items(),
            // Attachments go into the conversation's workspace and do not need the runtime to be ready: if the device supports it, show the attachment button
            sandboxReady = SandboxState.get(app).status.map { it !is SandboxStatus.Unsupported }
                .stateIn(scope, SharingStarted.Eagerly, SandboxState.get(app).status.value !is SandboxStatus.Unsupported),
            sharedFiles = taskState.sharedFiles,
            generatedAudios = taskState.audios,
            generatedVideos = taskState.videos,
            playAudio = { id, path -> playWorkspaceAudio(id, path) },
            generatedPhotos = taskState.photos,
            playVideo = { id, path -> playWorkspaceVideo(id, path) },
            videoPosterLoader = { id, path -> videoPoster(id, path) },
            activities = taskState.activities,
            steers = taskState.steers,
            summarizing = taskState.summarizing,
            importAttachments = { id, uris ->
                val sandbox = AndroidSandbox(app, SandboxState.get(app))
                val dirs = SandboxDirs(app)
                val key = workspaceResolver.resolve(id)
                val flags = FeatureFlags.get(app)
                Attachments.importInto(app, uris.map(Uri::parse), dirs.workspace(key), dirs.gate, dirs.tree,
                    freeBytes = sandbox::freeBytes, workspaceBytes = { sandbox.workspaceBytes(key) },
                    limits = AttachmentLimits(flags.attachmentMaxBytes(), flags.workspaceMaxBytes()))
            },
            describeAttachments = { uris -> AttachFiles.describe(app, uris) },
            deletionImpact = conversationDeleter::impact,
            removeConversation = { id -> followUpQueue.dropConversation(id); conversationDeleter.delete(id) },
            keptPage = pageKeeper.page,
            closeKept = { pageKeeper.close(com.ganguydhrubo.aira.core.cap.web.KeptPageClose.User) },
            branchWorkspace = AndroidBranchWorkspace(app),
            // Append the "branch" suffix in the current UI language after the title; when the source title is too long, shorten it first and keep the suffix
            branchTitle = { base -> ChatCopy.branchTitle(base, tr(R.string.chat_branch_title_suffix)) },
            sharedDrafts = sharedDrafts,
            sharedDraftUri = { attachment ->
                sharedDrafts.attachmentFile(attachment.fileName)?.let { file ->
                    androidx.core.content.FileProvider.getUriForFile(
                        app, com.ganguydhrubo.aira.chat.AttachFilesProvider.authority(app.packageName), file, attachment.name,
                    ).toString()
                }.orEmpty()
            },
            paused = com.ganguydhrubo.aira.settings.AiraPause.get(app)::paused,
            onPausedBlocked = {
                android.widget.Toast.makeText(app, tr(R.string.pause_blocked_task), android.widget.Toast.LENGTH_LONG).show()
            },
            teaching = { teach.blocksTasks() },
            onTeachingBlocked = {
                android.widget.Toast.makeText(app, tr(R.string.teach_blocked_task), android.widget.Toast.LENGTH_LONG).show()
            },
            voiceReady = voiceSettings.state.map { it.enabled && it.choice != null }
                .stateIn(scope, SharingStarted.Eagerly, voiceSettings.state.value.enabled && voiceSettings.state.value.choice != null),
            autoRead = voiceSettings.state.map { it.enabled && it.autoRead }
                .stateIn(scope, SharingStarted.Eagerly, voiceSettings.state.value.let { it.enabled && it.autoRead }),
            voicePlayback = voicePlayer.state,
            speakText = { text -> speak(text) },
            stopVoice = { voicePlayer.stop() },
            voiceFailed = voicePlayer::fail,
            projectStore = projects,
            projectDeletionImpact = projectDeleter::impact,
            removeProject = { pid ->
                projectDeleter.memberConversationIds(pid).forEach(followUpQueue::dropConversation)
                projectDeleter.delete(pid)
            },
            workspaceResolver = workspaceResolver,
            // Chat goes through the foreground: shares this conversation's foreground and ledger with calls; null when no thinking model is configured, and sending guides the user to settings
            desk = com.ganguydhrubo.aira.chat.ui.DeskChatDeps(
                desk = { id -> desks.desk(id) },
                executor = { id, words -> desks.executor(id, words) },
                brain = { id, mainOverride ->
                    com.ganguydhrubo.aira.frontdesk.deskModel(app,
                        com.ganguydhrubo.aira.core.model.ModelSession.of(id), mainOverride)?.let { model ->
                        com.ganguydhrubo.aira.core.frontdesk.LlmBrain(
                            model,
                            com.ganguydhrubo.aira.core.frontdesk.DeskPrompt.user(
                                spoken = false, persona = com.ganguydhrubo.aira.frontdesk.deskPersona(app),
                            ),
                            com.ganguydhrubo.aira.core.frontdesk.DeskTools.specs(com.ganguydhrubo.aira.core.frontdesk.DeskToolSet.User)
                                .map(com.ganguydhrubo.aira.core.frontdesk.LlmBrain::toolSpec),
                            background = desks.background(id),
                            log = { Log.w("AiraDesk", it) },
                        )
                    }
                },
                // A new conversation taken by the foreground does not get a title from the task side, so give it one here from the first sentence; the light model first, the main model as a fallback, usage recorded on this conversation
                title = { id, first ->
                    kotlinx.coroutines.withContext(conversations.meter(id)) {
                        com.ganguydhrubo.aira.chat.ConversationTitler.ensure(conversations, id, first, {
                            val session = com.ganguydhrubo.aira.core.model.ModelSession.of(id)
                            val models = tasks.modelSnapshot(session = session, context = this@AiraApp,
                                mainOverride = conversations.settings(id).main)
                            listOfNotNull(models.light, models.main)
                        }, language = AppLanguage.resolved(this@AiraApp).tag)
                    }
                },
            ),
        )
    }

    /**
     * Release the local recognition model (a few hundred MB) when system memory is tight, and load it again on next use. The UI just moving to the background (UI_HIDDEN) does not count as tight:
     * voice input in the floating capsule is still using it.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            OnDeviceEngines.shared.release()
        }
    }

    override fun onCreate() {
        super.onCreate()
        // One-time legacy voice migration before any migrated consumer is initialized; a failure retains legacy behavior.
        runCatching { migrateLegacyVoice() }
        // Temp files left when the last process exited while copying or binding a share draft; the directory keeps at most one valid draft.
        runCatching { sharedDrafts.cleanup() }
        scope.launch(Dispatchers.IO) {
            runCatching { updateMirrors.ensureLoaded() }
            runCatching { com.ganguydhrubo.aira.task.AndroidDeviceFiles.cleanupStaging(SandboxDirs(this@AiraApp)) }
                .onFailure { Log.w("AiraImport", "Could not clean device import staging", it) }
            // Offline voice packs: staging that did not finish last time, old versions, packs no longer in the manifest
            runCatching {
                // Uses the same storage and manifest as the voice directory (see VoiceModelEnvironment)
                val voice = com.ganguydhrubo.aira.voice.model.VoiceModelEnvironment.get(this@AiraApp)
                val packs = voice.voicePacks
                if (packs != null) {
                    val catalog = voice.voicePackCatalog!!()
                    packs.cleanup(catalog)
                    // Killed between commit and writing into the voice directory last time: the file is there but the directory has no model, so add it
                    com.ganguydhrubo.aira.voice.ondevice.VoicePackInstaller.restoreInstalled(catalog, packs, voice.catalog)
                }
            }.onFailure { Log.w("AiraVoice", "Could not clean voice packs", it) }
        }
        // Text outside the UI (notifications, services, floating capsule) follows the App language
        AppLanguage.applyDefaultLocale(this)
        UiText.source = ResourceTexts { AppLanguage.resources(this) }
        teach = TeachRuntime(this, taskState)
        teach.recover()
        registerActivityLifecycleCallbacks(foreground)
        val flags = FeatureFlags.get(this)
        // The user tapped "Quit completely": the process may be restarted by the accessibility service. The capsule is still wired (the switch counts as off while quitting, see CapsuleController),
        // but runtime preparation and cleanup of unfinished runs are skipped for now, so no notification pops up right after quitting; they are caught up the next time the user opens Aira (see [resumeAfterQuit])
        val quit = flags.quitRequested()
        // Settings > Network proxy: Aira's own connections follow it from the first request; SOCKS proxy credentials are given through a process-wide authenticator
        com.ganguydhrubo.aira.settings.NetProxyStore.get(this)
        com.ganguydhrubo.aira.core.net.NetProxy.shared.installSocksAuth()
        // Built-in browser: set the proxy on the WebView only when one is configured (reading settings needs decryption, so it goes to the background; no WebView is loaded when no proxy is set)
        scope.launch(Dispatchers.IO) { runCatching { com.ganguydhrubo.aira.cap.web.WebProxy.apply(this@AiraApp) } }
        capsule.start()
        // The built-in helper's real implementation, and start watching the helper (after the Aira process starts, a still-living helper hands over its Binder by itself)
        phone.shellManager.start()
        // Once the connection is available, add the capabilities that are on by default
        phone.recovery.start()
        // Tell the built-in helper whether to restart Aira after Aira is killed (only needed while the capsule is always shown or a task is running; never during quit)
        com.ganguydhrubo.aira.cap.phone.setup.RestoreWishSync(
            phone.hub, flags.capsuleModeChanges(), taskState.busy, phone.recoverySettings.consent,
            phone.recovery.accessibility,
            // Quit completely or Aira paused: do not let the helper restart Aira
            kotlinx.coroutines.flow.combine(flags.quitChanges(), com.ganguydhrubo.aira.settings.AiraPause.get(this).state) { q, p -> q || p },
        ).start()
        // Restore changes left by the last abnormal exit (the App was muted) here
        scope.launch { taskRecovery.recover() }
        // Runs left unfinished when the last process was killed: mark them interrupted and notify now, without waiting for the task service to start
        if (!quit) runRecovery.recover().let { if (it.isNotEmpty()) Log.w("AiraTask", "${it.size} runs interrupted by process restart") }
        if (flags.proactive()) proactive.start(paused = quit)
        // First check the device time zone; no alarms are scheduled while quitting, they are added again on reopening
        if (!quit) scope.launch(Dispatchers.IO) { runCatching { TriggerRuntime.syncTimeZone(this@AiraApp); TriggerRuntime.rearm(this@AiraApp) } }
        // Auto-archive: conversations with no new messages for too long go into the archive (runs only if enabled in settings); while quitting, wait until the next open to catch up
        if (!quit) autoArchiveNow()
        // The "connect over USB" script for the computer; also clears the USB connection info left from the last boot
        scope.launch(Dispatchers.IO) { runCatching { mcp.writeUsbScript() }.onFailure { Log.w("AiraMcp", "cannot write USB script", it) } }
        // Empty shell entries left when the last export was killed half-way through writing
        scope.launch { runCatching { ShareExporter(this@AiraApp).cleanPending() } }
        // Empty shell entries left when the last save to the music library was killed half-way through writing
        scope.launch { runCatching { com.ganguydhrubo.aira.cap.audio.AudioExporter(this@AiraApp).cleanPending() } }
        scope.launch { runCatching { com.ganguydhrubo.aira.media.AudioShareExporter(this@AiraApp).cleanPending() } }
        // Empty shell entries left when the last save to the gallery was killed half-way through writing
        scope.launch { runCatching { com.ganguydhrubo.aira.cap.image.ImageExporter(this@AiraApp).cleanPending() } }
        // Empty shell entries left when the last copy of a shared image or video was killed half-way through
        scope.launch { runCatching { com.ganguydhrubo.aira.media.ShareFileExporter(this@AiraApp).cleanPending() } }
        // Empty shell entries left when the last save to the video library was killed half-way through writing
        scope.launch { runCatching { com.ganguydhrubo.aira.media.VideoExporter(this@AiraApp).cleanPending() } }
        // Web upload copies left by the last process
        scope.launch { runCatching { WebFiles.clearStale(this@AiraApp, SandboxDirs(this@AiraApp).gate) } }
        // Video playback copies left by the last process
        scope.launch(Dispatchers.IO) { runCatching { java.io.File(cacheDir, VIDEO_PLAY_DIR).deleteRecursively() } }
        // Generated videos left half-downloaded by the last process
        scope.launch(Dispatchers.IO) { runCatching { java.io.File(cacheDir, com.ganguydhrubo.aira.media.AndroidVideoGenerationPort.CACHE_DIR).deleteRecursively() } }
        // Installation packages downloaded by the About page after the update was already installed
        scope.launch(Dispatchers.IO) { runCatching { apkUpdater.dropInstalled() } }
        // If the runtime is not ready (first launch, after an Aira upgrade), prepare it in the background, offline and invisible to the user
        if (!quit) RuntimePreparer.ensure(this)
        // Once the sandbox is ready (already ready at start, or just installed), check the skill catalogue once: scripts that came with an App update can be used at once
        scope.launch {
            SandboxState.get(this@AiraApp).status.first { it is SandboxStatus.Ready }
            val state = SandboxState.get(this@AiraApp)
            runCatching { SkillsSync.sync(SandboxDirs(this@AiraApp)) { state.status.value is SandboxStatus.Ready } }
        }
    }

    /**
     * Move conversations with no new messages for too long into the archive according to settings: runs once at start, and once more when the number of days is changed in settings.
     * Conversations with a running task and the conversation the user is looking at right now are left alone; a new turn written in later cancels the archive automatically.
     */
    fun autoArchiveNow() {
        val days = FeatureFlags.get(this).autoArchiveDays()
        if (days <= 0) return
        scope.launch(Dispatchers.IO) {
            runCatching {
                AutoArchive.run(
                    conversations, days,
                    running = taskState.activeConversations.value,
                    currentId = (conversations.currentChat() as? CurrentChat.Open)?.id,
                    isRunning = { it in taskState.activeConversations.value },
                )
            }.onFailure { Log.w("AiraChat", "could not auto archive conversations", it) }
        }
    }

    /** One-time legacy voice migration; builds the read-only snapshot without initializing [calls]. */
    private fun migrateLegacyVoice() {
        val environment = com.ganguydhrubo.aira.voice.model.VoiceModelEnvironment.get(this)
        val source = com.ganguydhrubo.aira.voice.model.LegacyVoiceSnapshotSource {
            val profileStore = com.ganguydhrubo.aira.calls.CallVoiceProfileStore.create(this)
            val activeProfileId = com.ganguydhrubo.aira.calls.CallSettings.create(this).state.value.activeVoiceProfileId
            com.ganguydhrubo.aira.voice.model.LegacyVoiceSnapshot(
                speech = speech.legacySnapshot(),
                tts = voiceSettings.legacySnapshot(),
                realtime = profileStore.legacySnapshot(activeProfileId),
            )
        }
        environment.migrateLegacy(source)
    }

    /** The user reopens Aira: catch up the startup work skipped during quit (see [com.ganguydhrubo.aira.AiraQuit]). */
    fun resumeAfterQuit() {
        runRecovery.recover()
        RuntimePreparer.ensure(this)
        autoArchiveNow()
        mcp.ensureRunning()
        if (FeatureFlags.get(this).proactive()) proactive.start(paused = false)
        scope.launch(Dispatchers.IO) {
            runCatching {
                TriggerRuntime.syncTimeZone(this@AiraApp)
                TriggerRuntime.rearm(this@AiraApp)
            }.onFailure { Log.w("AiraTrigger", "could not restore schedules after quit", it) }
        }
    }
}

/** Directory of playback copies when a chat video card is opened (under cacheDir); matches res/xml/video_playback_files.xml. */
private const val VIDEO_PLAY_DIR = "videoplay"

package com.ganguydhrubo.aira.core.assembly

import com.ganguydhrubo.aira.core.agent.CoreSections
import com.ganguydhrubo.aira.core.agent.DO_STEPS_TOOL
import com.ganguydhrubo.aira.core.cap.phone.AppPacing
import com.ganguydhrubo.aira.core.cap.phone.AppTempo
import com.ganguydhrubo.aira.core.cap.phone.PHONE
import com.ganguydhrubo.aira.core.cap.phone.PhoneCapability
import com.ganguydhrubo.aira.core.cap.root.RootCapability
import com.ganguydhrubo.aira.core.cap.root.RootGroup
import com.ganguydhrubo.aira.core.cap.root.RootPort
import com.ganguydhrubo.aira.core.cap.sandbox.SandboxCapability
import com.ganguydhrubo.aira.core.cap.sandbox.SANDBOX
import com.ganguydhrubo.aira.core.cap.sandbox.SANDBOX_BUDGET_MS
import com.ganguydhrubo.aira.core.cap.sandbox.SandboxGroup
import com.ganguydhrubo.aira.core.cap.sandbox.SandboxPort
import com.ganguydhrubo.aira.core.cap.sandbox.FolderFileImporter
import com.ganguydhrubo.aira.core.cap.devicefiles.DEVICE_FILES
import com.ganguydhrubo.aira.core.cap.devicefiles.DeviceFilesCapability
import com.ganguydhrubo.aira.core.cap.devicefiles.DeviceFilesGroup
import com.ganguydhrubo.aira.core.cap.web.WEB
import com.ganguydhrubo.aira.core.cap.web.WebCapability
import com.ganguydhrubo.aira.core.cap.web.WebGroup
import com.ganguydhrubo.aira.core.cap.web.WebPort
import com.ganguydhrubo.aira.core.screen.uistate.IdleScroll
import com.ganguydhrubo.aira.core.cap.web.PagePacing
import com.ganguydhrubo.aira.core.screen.uistate.PlacePace
import com.ganguydhrubo.aira.core.cap.mcp.McpConnection
import com.ganguydhrubo.aira.core.tool.PluginCapability
import com.ganguydhrubo.aira.core.tool.PluginScriptTool
import com.ganguydhrubo.aira.core.tool.PluginToolSpec
import com.ganguydhrubo.aira.core.tool.ScriptRunner
import com.ganguydhrubo.aira.core.general.GeneralGroup
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.learn.memory.MemoryStore
import com.ganguydhrubo.aira.core.run.record.RunRecords
import com.ganguydhrubo.aira.core.learn.memory.ProfileStore
import com.ganguydhrubo.aira.core.learn.memory.UserUtterances
import com.ganguydhrubo.aira.core.learn.skills.PersonalSkills
import com.ganguydhrubo.aira.core.screen.uistate.ScreenPort
import com.ganguydhrubo.aira.core.tool.AgentTool
import com.ganguydhrubo.aira.core.tool.LegacyNames
import com.ganguydhrubo.aira.core.tool.ToolConfig
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import com.ganguydhrubo.aira.core.tool.ToolIndex
import com.ganguydhrubo.aira.core.screen.vision.ImageOps
import com.ganguydhrubo.aira.core.screen.vision.VisionService
import com.ganguydhrubo.aira.core.workspace.WorkspacePathCheck
import com.ganguydhrubo.aira.core.run.RunId
import com.ganguydhrubo.aira.core.run.RunSpec
import com.ganguydhrubo.aira.core.run.Attendance
import com.ganguydhrubo.aira.core.run.RunOrigin
import com.ganguydhrubo.aira.core.trigger.Scheduled
import com.ganguydhrubo.aira.core.trigger.TriggerDefinition
import com.ganguydhrubo.aira.core.trigger.ScheduleAdmin
import com.ganguydhrubo.aira.core.run.ChildRunHost
import com.ganguydhrubo.aira.core.screen.user.UserScreenSource
import java.io.File

private val helperFileTools = DeviceFilesGroup.withSearchAndCopy(searchAndCopyTools(DEVICE_FILES))

/**
 * The tools of one task: installs the three capabilities phone, web and sandbox plus the core tools. This is the only place that knows several capabilities at once.
 * A capability without a port is still installed (none of its tools are offered), and they can still be looked up when declarations are searched by name. The root command is an exception: with no port it is not installed at all.
 */
fun toolDispatcher(
    screen: ScreenPort,
    visionEnabled: Boolean = false,
    /** Read-only knowledge and skill catalogue; when empty, knowledge_search / knowledge_read / skill_search / skill_read are not offered. */
    skills: GuideCatalog? = null,
    /** When reading the screen, also capture one picture for the run record (kept even for models that cannot view images). */
    recordFrames: Boolean = false,
    /** The vision model; when empty (no image-capable model in settings) vision tools are not offered. */
    vision: VisionService? = null,
    /** The built-in browser; when empty no web tools are offered, only the phone UI. */
    web: WebPort? = null,
    /** Path check for web uploads from the workspace (normalisation and symlink resolution are done on the app side). */
    workspacePath: ((String) -> WorkspacePathCheck)? = null,
    /** Pace of viewing web pages one by one (top up the dwell before a page change, see [PagePacing]); by default no waiting. */
    webPacing: () -> PagePacing = { PagePacing.Off },
    /** A site's requirements for browsing speed (by host name); by default follows the pace of the site knowledge in [skills]. */
    webPlacePace: (String) -> PlacePace = { host -> PlacePace.of(skills?.sitePace(host)) },
    /** A few gentle scrolls during a web dwell (see [IdleScroll]); by default no scrolling. */
    webIdleScroll: () -> IdleScroll? = { null },
    /** Pace of operating step by step in an App (top up the dwell before an action that changes the screen, see [AppPacing]); by default no waiting. */
    appPacing: () -> AppPacing = { AppPacing.Off },
    /** The actual operating pace of an App (by package name, see [AppTempo]); by default follows the pace of the App knowledge in [skills]. */
    appTempo: (String) -> AppTempo = { pkg -> AppTempo.of(skills?.appPace(pkg)) },
    /** Which Apps limit browsing speed (by package name, counting screens, subject to a cap); by default the same as [appTempo], taking those marked careful in App knowledge. */
    appCapped: (String) -> Boolean = { pkg -> PlacePace.of(skills?.appPace(pkg)) == PlacePace.CAREFUL },
    /** A few gentle scrolls during a dwell on a new screen in an App (see [IdleScroll]); by default no scrolling. */
    appIdleScroll: () -> IdleScroll? = { null },
    /** Stable ids across screen reads: a screen read gives the model ids and s<N>, translated back to port ids before an action. */
    stableRefs: Boolean = false,
    /** After a successful write, wait for the UI to settle and read one more screen, putting the difference from the previous screen into the screen field of the result; implies [stableRefs]. */
    inlineScreen: Boolean = false,
    /** Give the model the element table first; attach a picture automatically only when the element information is clearly insufficient. An action still brings back element changes. */
    adaptiveVision: Boolean = false,
    /** Speed switch deepLinks: offers the tool that opens links. */
    deepLinks: Boolean = false,
    /** Memory; memory_search / memory_save / memory_edit are offered only when this and [utterances] are both given. */
    memory: MemoryStore? = null,
    profile: ProfileStore? = null,
    /** What the user said in this task; the quotes in memory_save / memory_edit are checked against it; AgentLoop adds to it. */
    utterances: UserUtterances? = null,
    /** The conversation this task belongs to; recorded as the source of memories. */
    conversationId: String? = null,
    /** Linux sandbox; sandbox tools are offered when the device supports it (a tool call waits for it when it is not ready). */
    sandbox: SandboxPort? = null,
    /** This task's workspace (conversation ID). */
    workspace: () -> String = { "default" },
    /** When the sandbox starts running a command or script (the task card shows "Sandbox: ..."). */
    onSandboxCommand: (String) -> Unit = {},
    /** Progress reported by `aira progress` in the sandbox. */
    onSandboxProgress: (String) -> Unit = {},
    /** The sandbox tool is waiting for the runtime to be ready (the task card shows "Preparing"). */
    onSandboxPreparing: () -> Unit = {},
    /** When a skill script starts running; if not given, reported through [onSandboxCommand]. */
    onSandboxScript: ((String) -> Unit)? = null,
    /** The most the sandbox commands may run in total in this task (the tier in Settings > while working); default [SANDBOX_BUDGET_MS]. */
    sandboxBudgetMs: Long = SANDBOX_BUDGET_MS,
    /** Used to encode images sent to the main model uniformly; sent as they are when empty. */
    imageOps: ImageOps? = vision?.ops,
    /** Capabilities allowed by the opening constraints; old callers that do not pass it still get today's tools. */
    runSpec: RunSpec = RunSpec(RunId("legacy"), "legacy", "legacy"),
    /** All external MCP endpoints connected for this task (regardless of source, put together in one place by the caller); each becomes a capability, told apart by serverId. */
    mcpServers: List<McpConnection> = emptyList(),
    /** Save a scheduled task, and say whether it can run on time (see [Scheduled]). */
    scheduleTrigger: ((TriggerDefinition) -> Scheduled)? = null,
    scheduleAdmin: ScheduleAdmin? = null,
    childHost: ChildRunHost? = null,
    /** The screen the user sent in this conversation; view_user_screen is offered when this is given and this message or earlier turns carry a screen. */
    userScreens: UserScreenSource? = null,
    /** The user's personal skills; skill_save (write or change a personal skill when the user asks) is offered only when this, [skills] and [utterances] are all given. */
    personalSkills: PersonalSkills? = null,
    /** Whitelisted entry for changing Aira's own settings; when empty settings_list and settings_set are not offered (see [SelfConfig]). */
    selfConfig: com.ganguydhrubo.aira.core.self.SelfConfig? = null,
    /** Saved run records; history_read (look up what earlier turns read) is offered when given and this conversation has earlier turns with recorded runs. */
    runRecords: RunRecords? = null,
    /** Sound generation/saving; when empty the audio capability is not installed (no sound model configured or the user did not turn it on). */
    audio: com.ganguydhrubo.aira.core.cap.audio.AudioPort? = null,
    /** The user allows saving audio into the music library; off by default. */
    audioSaveEnabled: Boolean = false,
    /** Whether to ask the user before each save; asks by default. */
    audioAskBeforeSave: Boolean = true,
    /** The user allows the model to speak proactively; off by default. */
    audioSpeakTool: Boolean = false,
    /** Video viewing/saving; when empty the video capability is not installed. */
    video: com.ganguydhrubo.aira.core.cap.video.VideoPort? = null,
    /** Video generation; when empty video_generate is not offered. */
    videoGeneration: com.ganguydhrubo.aira.core.cap.video.VideoGenerationPort? = null,
    /** The most videos that may be generated per task. */
    videoMaxPerTask: Int = 1,
    /** Default duration/aspect ratio/definition when video generation does not specify (from user settings). */
    videoDurationSec: Int = 5,
    videoAspect: String = "16:9",
    videoResolution: String = "720p",
    /** Fixed audio transcription port; when empty and [transcribeProvider] is not given, the transcription capability is not installed. */
    transcribe: com.ganguydhrubo.aira.core.cap.transcribe.TranscribePort? = null,
    /** Resolves the transcription port dynamically with the current STT choice; the catalogue and execution both recheck, and other state within the task is not rebuilt. */
    transcribeProvider: (() -> com.ganguydhrubo.aira.core.cap.transcribe.TranscribePort?)? = null,
    /** Image generation / editing / saving to the album; when empty the image capability is not installed (no image model configured or the user did not turn it on). */
    image: com.ganguydhrubo.aira.core.cap.image.ImagePort? = null,
    /** The user allows saving images to the album; off by default. */
    imageSaveEnabled: Boolean = false,
    /** Whether to ask the user before each save; asks by default. */
    imageAskBeforeSave: Boolean = true,
    /** The most images that may be generated per task; beyond that the tool refuses and does not spend the provider's money. */
    imageMaxPerTask: Int = 8,
    /** Run commands as root (given only when, on a rooted phone, the user turned on "Allow Aira to run root commands"); when empty the root tool is not registered. */
    root: RootPort? = null,
    /** General web search configured and enabled by the user; when empty the original browser search path is kept. */
    webSearch: com.ganguydhrubo.aira.core.search.WebSearch? = null,
    /** Read Aira's own state; given only to the main UI task on the phone that has a user. */
    self: com.ganguydhrubo.aira.core.self.SelfPort? = null,
    /** Operate Aira's own UI/files/notifications/clipboard; given only when the user turns on "Allow Aira to operate its own UI". */
    selfOperate: com.ganguydhrubo.aira.core.self.SelfPort? = null,
    phoneCalls: com.ganguydhrubo.aira.core.calls.PhoneCallPort? = null,
    smsLogin: com.ganguydhrubo.aira.core.cap.phone.sms.SmsLoginPort? = null,
    /** Cross-session task summaries; task_memory_search / task_memory_timeline / task_memory_step are offered only when given. */
    taskMemory: com.ganguydhrubo.aira.core.learn.memory.TaskMemoryStore? = null,
    /** The original text of the last two days of notifications, and the stored daily, weekly and monthly digests (collected by proactive capabilities, good enough to bring into a task); notices_read is offered only when given. */
    notices: com.ganguydhrubo.aira.core.proactive.NoticeSource? = null,
    /** Device files the user can access when starting a task from the UI. */
    deviceFiles: com.ganguydhrubo.aira.core.cap.devicefiles.DeviceFilesPort? = null,
    /** Enabled plugin tools (names already joined as plugin_<id>_<name>); put into the task only when [pluginScriptRunner] is given. */
    pluginTools: List<PluginToolSpec> = emptyList(),
    /** Entry for running plugin scripts inside the App process; when empty plugin tools are not registered. */
    pluginScriptRunner: ScriptRunner? = null,
    /** Where to put temporary files for plugin script arguments; the App uses cacheDir, JVM tests use java.io.tmpdir. */
    pluginArgsDir: File = File(System.getProperty("java.io.tmpdir"), "aira-plugin-args"),
    /** Streams a document from a system-granted folder to this task's workspace. */
    folderFileImporter: FolderFileImporter? = null,
): ToolDispatcher {
    val attendedUi = runSpec.provenance.origin == RunOrigin.Ui && runSpec.provenance.attendance != Attendance.Unattended
    val helper = deviceFiles?.takeIf { attendedUi && (runSpec.capabilities == null || DEVICE_FILES in runSpec.capabilities) }
    val screenshotStore = sandbox?.takeIf {
        it.status() !is com.ganguydhrubo.aira.core.cap.sandbox.SandboxStatus.Unsupported &&
            !runSpec.readOnly && runSpec.provenance.origin != com.ganguydhrubo.aira.core.run.RunOrigin.Child &&
            (runSpec.capabilities == null || "sandbox" in runSpec.capabilities)
    }?.let { com.ganguydhrubo.aira.core.cap.sandbox.WorkspaceScreenshots(it, workspace) }
    val config = ToolConfig(visionEnabled, skills, recordFrames, vision, inlineScreen, adaptiveVision, memory, profile, utterances, conversationId,
        imageOps, scheduleTrigger, scheduleAdmin, runSpec, childHost, userScreens, personalSkills, selfConfig, runRecords, webSearch, self, selfOperate,
        screenshotStore?.let { store -> { path, png -> store.save(path, png) } }, taskMemory = taskMemory, notices = notices)
    val providers: List<CapabilityProvider> = listOf(
        object : CapabilityProvider {
            override val id = PHONE
            override fun open(spec: RunSpec) = PhoneCapability(screen, deepLinks, appPacing(), appTempo, appCapped, appIdleScroll(), smsLogin)
        },
        object : CapabilityProvider {
            override val id = WEB
            override fun open(spec: RunSpec) = WebCapability(web, workspacePath, webPacing(), webPlacePace, webIdleScroll())
        },
        object : CapabilityProvider {
            override val id = SANDBOX
            override fun open(spec: RunSpec) = SandboxCapability(sandbox, workspace, visionEnabled,
                onSandboxCommand, onSandboxProgress, onSandboxPreparing, onSandboxScript,
                folderAccess = attendedUi && !spec.readOnly,
                folderFileImporter = folderFileImporter,
                // When both sources are available, the helper group already registers the shared tools.
                folderTools = if (helper == null) searchAndCopyTools(SANDBOX) else emptyList(),
                budgetMs = sandboxBudgetMs)
        },
    ) + listOfNotNull(video?.let { port ->
        object : CapabilityProvider {
            override val id = com.ganguydhrubo.aira.core.cap.video.VIDEO
            override fun open(spec: RunSpec) = com.ganguydhrubo.aira.core.cap.video.VideoCapability(port, videoGeneration, videoMaxPerTask, videoDurationSec, videoAspect, videoResolution)
        }
    }) + listOfNotNull(if (transcribe != null || transcribeProvider != null) {
        object : CapabilityProvider {
            override val id = com.ganguydhrubo.aira.core.cap.transcribe.TRANSCRIBE
            override fun open(spec: RunSpec) = com.ganguydhrubo.aira.core.cap.transcribe.TranscribeCapability(transcribe, transcribeProvider)
        }
    } else null) + listOfNotNull(audio?.let { port ->
        object : CapabilityProvider {
            override val id = com.ganguydhrubo.aira.core.cap.audio.AUDIO
            override fun open(spec: RunSpec) = com.ganguydhrubo.aira.core.cap.audio.AudioCapability(port, audioSaveEnabled, audioAskBeforeSave, audioSpeakTool)
        }
    }) + listOfNotNull(image?.let { port ->
        object : CapabilityProvider {
            override val id = com.ganguydhrubo.aira.core.cap.image.IMAGE
            override fun open(spec: RunSpec) = com.ganguydhrubo.aira.core.cap.image.ImageCapability(
                port, imageSaveEnabled, imageAskBeforeSave, imageMaxPerTask,
            )
        }
    }) + listOfNotNull(root?.let { port ->
        object : CapabilityProvider {
            override val id = RootCapability.KEY.name
            override fun open(spec: RunSpec) = RootCapability(port)
        }
    }, phoneCalls?.let { port ->
        object : CapabilityProvider {
            override val id = "calls"
            override fun open(spec: RunSpec) = com.ganguydhrubo.aira.core.calls.PhoneCallsCapability(port, spec.threadId)
        }
    }, helper?.let { port ->
        object : CapabilityProvider {
            override val id = DEVICE_FILES
            override fun open(spec: RunSpec) = DeviceFilesCapability(port, workspace, helperFileTools)
        }
    }, pluginScriptRunner?.takeIf { pluginTools.isNotEmpty() }?.let { runner ->
        object : CapabilityProvider {
            override val id = "plugin"
            override fun open(spec: RunSpec) = PluginCapability(pluginTools.map { PluginScriptTool(it, runner, pluginArgsDir) })
        }
    }) + mcpServers.map(::McpClientProvider)
    return RunAssembler(providers).assemble(runSpec, config, stableRefs, FORMER_PREFIX, RENAMED, RETIRED, MOVED)
}

/** Prefix of each capability's tool names before renaming: the phone has no prefix, the web one is browser_. */
private val FORMER_PREFIX = mapOf(PHONE to "", WEB to "browser_")
/** How the verb part changed in the screen tools' second renaming (before -> now), the same for phone and web. */
private val SCREEN_VERBS_MOVED = mapOf(
    "dump_elements" to "list_elements", "locate_on_screen" to "find_visually",
    "screen_description" to "describe", "check_screen" to "diagnose",
)

/** Ones where the rest besides the prefix also changed (now name -> earliest name; for the screen tools renamed a second time, the earliest is the one name shared by several screens). */
private val RENAMED = mapOf("web_wait_for" to "browser_wait") +
    SCREEN_VERBS_MOVED.flatMap { (old, now) -> listOf(PHONE, WEB).map { "${it}_$now" to old } }

/**
 * Names that changed entirely (old name -> new name). One that was split into knowledge and skill is listed as two: when the model calls the old name, one is picked by the arguments (see [LegacyNames.replacements]),
 * and both are written for the old name in text.
 */
private val MOVED: Map<String, List<String>> = mapOf(
    "find_skills" to listOf("knowledge_search", "skill_search"),
    "skill_view" to listOf("knowledge_read", "skill_read"),
    "run_script" to listOf("run_bundled_script"),
    "report_barrier" to listOf("handle_obstacle"),
    "report_failure" to listOf("end_not_done"),
    "request_input" to listOf("ask_user"),
    "user_takeover" to listOf("hand_to_user"),
    "recall_screenshot" to listOf("view_past_screens"),
) + SCREEN_VERBS_MOVED.flatMap { (old, now) -> listOf(PHONE, WEB).map { "${it}_$old" to listOf("${it}_$now") } }

/** Removed with no replacement tool (old name -> how to do it now): a tool used to hand in results, now a reply without calls is the answer. */
private val RETIRED = mapOf(
    "finish" to "reply to the user with your answer as text, without calling any tool",
    "phone_ask_app_ai" to "read the app's own screens yourself (asking an app's built-in AI assistant is no longer available)",
)

/** Old tool name -> current name (used when reading old routes, run records and personal skills). */
fun legacyNames(): LegacyNames =
    LegacyNames(knownTools(), FORMER_PREFIX, RENAMED, retired = RETIRED, moved = MOVED)

/** Tool declarations for reading run records: old names recorded before renaming are also recognised as the current tools (same action, same capability), so old records score the same as new ones. */
fun recordedTools(): ToolIndex = legacyNames().let { legacy -> ToolIndex(allTools()) { legacy.resolve(it) } }

/** All tools Aira may offer, in the order sent to the model. */
internal fun allTools(): List<AgentTool> =
    GeneralGroup.tools + PhoneCapability.tools() + WebGroup.tools + SandboxGroup.tools + com.ganguydhrubo.aira.core.cap.audio.AudioGroup.tools + com.ganguydhrubo.aira.core.cap.transcribe.TranscribeGroup.tools + com.ganguydhrubo.aira.core.cap.image.ImageGroup.tools + com.ganguydhrubo.aira.core.cap.video.VideoGroup.tools + RootGroup.tools + com.ganguydhrubo.aira.core.calls.callAgentTools + helperFileTools

/** Declarations of all tools Aira may offer. */
fun knownTools(): ToolIndex = ToolIndex(allTools())

/** Names of all tool names Aira may offer (tool names mentioned in skill documents are validated against it). */
fun knownToolNames(): Set<String> = knownTools().names + DO_STEPS_TOOL

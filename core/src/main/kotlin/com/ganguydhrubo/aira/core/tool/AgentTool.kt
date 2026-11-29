package com.ganguydhrubo.aira.core.tool

import com.ganguydhrubo.aira.core.screen.observation.Observation
import com.ganguydhrubo.aira.core.safety.gate.GateTarget
import com.ganguydhrubo.aira.core.action.Risk as ApprovalRisk
import kotlinx.serialization.json.JsonObject

/**
 * The tool itself declares what it does to the outside world.
 * Read: read-only (reading the screen, reading web pages, looking up memory, reporting failure and the like); a read-only call can be made directly;
 * Write: changes the screen, a page or the sandbox, and can only go through the execution entry;
 * External: besides changing the UI, it may send, pay or submit according to the target element (the irreversibility judgement looks at its target).
 */
enum class Risk { Read, Write, External }

/** Entry tool: after a call, [Opens] expands its group; [Alone] is enough by itself (list Apps, read the text of a URL), and a call does not expand anything. */
enum class Entry { Opens, Alone }

/** Whether it can run at the same time as other calls; by default one at a time. */
enum class Concurrency { Serial, ParallelSafe }

/**
 * What action a tool performs. Places that judge by action (guards, clipping, routes, batches, model split...) look at it, not at the tool name;
 * screen actions and screen reads each have one tool with the same verb on several kinds of screen.
 */
enum class Verb {
    Observe, ListElements, Query, Collect, PhoneRun, DoEach, PhoneFind, PhoneExtract, PhoneDialog, PhoneEvent, PhoneGesture, PhoneCommand, Screenshot, ViewPastScreens, ViewUserScreen, Describe, FindVisually, Diagnose,
    Tap, TypeText, ClearText, Scroll, Swipe, Back, PressKey,
    ListApps, LaunchApp, OpenLink, ShareText, ShareAudio, ShareImage, ShareVideo, AppAfterTask, SmsLogin,
    SetAlarm, SetTimer, ShowAlarms, AddCalendarEvent, BulkAddCalendarEvents, SetWheel,
    Navigate, ReadPage, EvaluateJs, SiteCommand, Tabs, Downloads, Upload, SiteMode, Script, Interact, Capture, WaitFor, KeepOpen,
    RunCommand, RunBundledScript, PluginScript, ReadFile, WriteFile, SearchFiles, ShareFile, ViewImage, ListFolderFiles,
    ListDeviceFiles, CopyDeviceFile, SearchDeviceFiles, ListDeviceDirectoryHints, UpdateDeviceDirectoryDescription,
    AudioGenerate, AudioSave, AudioTranscribe, Speak,
    ImageGenerate, ImageEdit, ImageSave,
    VideoFrames, VideoInfo, VideoSave, VideoGenerate,
    RootCommand,
    CallState, CallDial, CallAnswer, CallHangup, CallTakeover,
    Wait, AskUser, RequestConfirmation, HandToUser, HandleObstacle, EndNotDone,
    KnowledgeSearch, KnowledgeRead, SkillSearch, SkillRead, SkillSave, MemorySearch, MemorySave, MemoryEdit, ProfileEdit, HistoryRead, NoticesRead, WebSearch,
    TaskMemorySearch, TaskMemoryTimeline, TaskMemoryStep,
    ScheduleTask,
    SpawnAgent, SettingsList, SettingsSet,
    SelfStatus, SelfOpenScreen, SelfOpenFile, SelfNotify, SelfCopy,
    SelfOpenBrowser, SelfSearch, SelfSites, SelfLogin, SelfConfirmLogin, SelfFavorites, SelfUserPage,
}

/** The tool declaration that can be looked up by name. */
interface ToolInfo {
    val name: String
    val verb: Verb
    /** The id of the capability it belongs to; null for the core's own tools. */
    val capability: String?
    /** Can be put into one multi-step call (do_steps). */
    val batchable: Boolean
    /** Experience routes record it and replay it. */
    val routable: Boolean
    /** How it is described in the UI; the tool name is shown when there is none. */
    val label: String?
    /** `aira phone <action>` in the sandbox can call it (phone capability, text result); everything else is refused. */
    val sandboxCallable: Boolean get() = false
}

/**
 * Look up a tool declaration by name; null for an unknown name. [former] recognises names from before renaming as the current ones (used when reading old run records, see LegacyNames);
 * [names] has only the names registered now.
 */
class ToolIndex(tools: Collection<ToolInfo>, private val former: (String) -> String? = { null }) {
    private val byName: Map<String, ToolInfo> = tools.associateBy { it.name }

    val names: Set<String> get() = byName.keys

    operator fun get(name: String?): ToolInfo? = name?.let { byName[it] ?: former(it)?.let(byName::get) }

    fun verb(name: String?): Verb? = get(name)?.verb

    /** The tool name that does this action: when [capability] is given, only that capability's (the group with null for core tools), otherwise the one registered first. */
    fun nameOf(verb: Verb, capability: String? = null): String? =
        byName.values.firstOrNull { it.verb == verb && (capability == null || it.capability == capability) }?.name

    /** What the tool doing the same action in the set of screen capability [from] is called in the set of [to]; null if none. */
    fun counterpart(name: String, to: String): String? = get(name)?.let { nameOf(it.verb, to) }
}

/**
 * One tool: definition (name, description, parameters) + declared risk + execution. A new tool = add an implementation and register it in its capability; the dispatcher knows no specific tool.
 * All state is in [ToolContext]; the tool itself is stateless.
 */
internal interface AgentTool : ToolInfo {
    val def: ToolDef
    override val capability: String? get() = null
    override val batchable: Boolean get() = false
    override val routable: Boolean get() = false
    override val label: String? get() = null
    /** Does not touch the screen (sandbox and the like): skips the lock-screen gate and the screen guard, and images in the result are files, not screen pictures. */
    val offScreen: Boolean get() = false
    val risk: Risk
    /** A read tool may have an optional write mode; that invocation must use the execution entry point. */
    fun readOnly(args: JsonObject): Boolean = readOnly
    /** A non-UI capability can declare its approval risk directly; UI tools are still judged by target and the current observation. */
    val approvalRisk: ApprovalRisk? get() = null
    /** The approval risk declared by this call's arguments (the same tool may need asking for some calls and not others, such as a root command); by default the same as [approvalRisk]. */
    fun approvalRisk(args: JsonObject): ApprovalRisk? = approvalRisk
    val concurrency: Concurrency get() = Concurrency.Serial
    /** What the irreversibility judgement looks at for this call's target; External tools must give it, the rest are null (not judged). */
    val gateTarget: GateTarget? get() = null
    /** Does not touch the UI itself, and the actions inside come back one by one through the execution entry (page script): skips the lock-screen gate and cannot be a read-only call. */
    val composite: Boolean get() = false
    /**
     * An entry also offered when its capability group is collapsed (see [ToolGroups]): while collapsed it uses the short description (prompts/entries/<tool name>.md), and after expanding it switches back to the full text.
     * null if it is not an entry.
     */
    val entry: Entry? get() = null
    /** A general tool that belongs to no capability and is offered only when groups with a screen are expanded (takeover, report an obstacle, look back at a screen). */
    val withScreens: Boolean get() = false
    /**
     * A call that loses nothing when cancelled (only waiting, or only asking the vision model without touching the UI): cancelled as soon as a user interjection arrives,
     * the result reports [com.ganguydhrubo.aira.core.run.SKIPPED_FOR_NEW_MESSAGE], the model reads that message first and calls again if it still wants it.
     */
    val yieldsToSteer: Boolean get() = false

    override val name: String get() = def.name
    /** The definition sent to the model; replaced by tools that add parameters depending on how many screens this task has (surface). */
    fun def(ctx: ToolContext): ToolDef = def
    /** Which file the description comes from (prompts/tools/<file>.md); by default the same name, written separately when several tools share one template. */
    val promptFile: String get() = name
    val description: String get() = def.description
    /** The JSON schema of the parameters (the copy sent to the model). */
    val params: String get() = def.spec().parametersJsonSchema

    /**
     * Which screen this call acts on (the screen capability's id): a screen tool is its own screen; a general tool whose screen is set by a parameter looks at the parameter; the rest are null (unchanged).
     * The dispatcher uses it to record which screen is being operated before the call.
     */
    fun aimAt(o: JsonObject): String? = capability

    /** Whether this task can call it (depends on configuration: whether there is a vision model, skill catalogue, web port...). */
    fun available(ctx: ToolContext): Boolean = true

    /** Whether it is put into the tool list sent to the model right now; by default the same as [available]. */
    fun offered(ctx: ToolContext): Boolean = available(ctx)

    suspend fun execute(a: Args, ctx: ToolContext): ToolExecution

    /** After success the result carries the screen after the action (when the action's own screen is on), and a main model that can see images gets one more frame. */
    val showsScreenAfter: Boolean get() = false

    /**
     * Actions that change the UI (tap, type, clear, key, back, swipe...): the dispatcher looks at the screen once before and once after the action (element table + picture),
     * and writes the actual effect into the result's effect field (see ActionEffect on the UI state side). It only reads the screen and does no action of its own.
     */
    val reportsEffect: Boolean get() = false

    /** Goes into the action list (actions in the phone, web and sandbox that change something or go somewhere); with [wideTarget] the target is kept a little longer. */
    val logged: Boolean get() = false
    val wideTarget: Boolean get() = false
    /** The target written in the action list; when an element's name has to be written by reference, take this screen's latest screen read from [ctx]. */
    fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? = null
    /** The typed text written in the action list (only when it is certain not to be a password field). */
    fun logTyped(o: JsonObject, r: ToolExecution): String? = null

    /**
     * Observations in a result that the model may quote in its final answer but that were not given separately at execution (which web page was opened, command output...); the dispatcher records them
     * into the check material together with the [ToolExecution.observations] in the result. [log] holds a little cross-tool state (App names listed, files written).
     */
    fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> = emptyList()
}

/** A tool that changes the screen or page state: it must pass the lock-screen / pause gate. Derived from the declared risk; tools that do not touch the screen and page scripts are not included. */
internal val AgentTool.writesScreen: Boolean get() = risk != Risk.Read && !offScreen && !composite

/** Whether a read-only call may be made: read-only, moves the screen (tools that do not touch the screen have their own guards), and is not a page script. */
internal val AgentTool.readOnly: Boolean get() = risk == Risk.Read && !offScreen && !composite

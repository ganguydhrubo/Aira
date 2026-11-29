package com.ganguydhrubo.aira.core.tool

import com.ganguydhrubo.aira.core.safety.gate.ConfirmationRequest
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.learn.memory.Change
import com.ganguydhrubo.aira.core.learn.memory.MemoryStore
import com.ganguydhrubo.aira.core.learn.memory.ProfileStore
import com.ganguydhrubo.aira.core.learn.memory.UserUtterances
import com.ganguydhrubo.aira.core.screen.vision.ImageOps
import com.ganguydhrubo.aira.core.screen.vision.VisionService
import com.ganguydhrubo.aira.core.screen.visual.Shots
import com.ganguydhrubo.aira.core.capability.CapabilityKey
import com.ganguydhrubo.aira.core.learn.knowledge.BundledScripts
import com.ganguydhrubo.aira.core.trigger.Scheduled
import com.ganguydhrubo.aira.core.trigger.TriggerDefinition
import com.ganguydhrubo.aira.core.trigger.ScheduleAdmin
import com.ganguydhrubo.aira.core.run.ChildRunHost
import com.ganguydhrubo.aira.core.run.RunSpec

/** The configuration of this task (model, skills, memory, switches); each capability's own ports and switches are in the capability. */
internal class ToolConfig(
    val visionEnabled: Boolean,
    val skills: GuideCatalog?,
    val recordFrames: Boolean,
    val vision: VisionService?,
    val inlineScreen: Boolean,
    /** Elements first: a readable page does not send a screenshot to the main model, and a picture is added automatically when it cannot be read. */
    val adaptiveVision: Boolean,
    val memory: MemoryStore?,
    val profile: ProfileStore?,
    val utterances: UserUtterances?,
    val conversationId: String?,
    val imageOps: ImageOps?,
    /** Save a scheduled task, and say whether it can run on time (see [Scheduled]). */
    val scheduleTrigger: ((TriggerDefinition) -> Scheduled)? = null,
    val scheduleAdmin: ScheduleAdmin? = null,
    val runSpec: RunSpec? = null,
    val childHost: ChildRunHost? = null,
    /** The screen the user sent in this conversation; view_user_screen is not offered when there is none. */
    val userScreens: com.ganguydhrubo.aira.core.screen.user.UserScreenSource? = null,
    /** The user's personal skills; skill_save is offered only when given (and there is a skill catalogue and what the user said this time). */
    val personalSkills: com.ganguydhrubo.aira.core.learn.skills.PersonalSkills? = null,
    /** Whitelisted entry for changing Aira's own settings; when empty (the user did not allow it) settings_list and settings_set are not offered. */
    val selfConfig: com.ganguydhrubo.aira.core.self.SelfConfig? = null,
    /** Saved run records; history_read is offered when given and this conversation has earlier turns with recorded runs. */
    val runRecords: com.ganguydhrubo.aira.core.run.record.RunRecords? = null,
    /** Web search configured and enabled by the user; when empty web_search is not offered. */
    val webSearch: com.ganguydhrubo.aira.core.search.WebSearch? = null,
    /** Read Aira's own state; given only to the main UI task on the phone that has a user. */
    val self: com.ganguydhrubo.aira.core.self.SelfPort? = null,
    /** Operate Aira's own UI/files/notifications/clipboard; given only when the user turns on "Allow Aira to operate its own UI". */
    val selfOperate: com.ganguydhrubo.aira.core.self.SelfPort? = null,
    /** Save a captured PNG in this task's workspace; screen tools do not depend on the sandbox capability. */
    val saveScreenshot: (suspend (String, ByteArray) -> String)? = null,
    /** Cross-session task summaries; task_memory_search / task_memory_timeline / task_memory_step are offered only when given. */
    val taskMemory: com.ganguydhrubo.aira.core.learn.memory.TaskMemoryStore? = null,
    /** The original text of the last two days of notifications and the stored daily, weekly and monthly digests (collected by proactive capabilities); notices_read is offered only when given. */
    val notices: com.ganguydhrubo.aira.core.proactive.NoticeSource? = null,
)

/** Memory writes in a task that are refused by the rules are not counted as consecutive failures up to this many; beyond that they count as usual (see [ToolContext.noteMemoryRefusal]). */
internal const val MAX_QUIET_MEMORY_REFUSALS = 12

/**
 * What tools share when executing: configuration, check material, things capabilities put in ([get]), and a little cross-tool state (a rejected payment declaration, links allowed to open...).
 * Tools themselves are stateless and take everything from here. The screen-read state of a capability with a UI is also a copy put in here, used by the UI state side.
 */
internal class ToolContext(
    val config: ToolConfig,
    val evidence: EvidenceLog,
    /** The declarations of all tools this task may offer (page scripts look up a tool by action). */
    val tools: ToolIndex,
    /** The capability that can run skill scripts; null if none. */
    val scripts: BundledScripts?,
    val shots: Shots,
) {
    private val parts = HashMap<CapabilityKey<*>, Any>()

    /** What a capability put in at task start; null if not put in. */
    @Suppress("UNCHECKED_CAST")
    operator fun <T : Any> get(key: CapabilityKey<T>): T? = parts[key] as T?

    operator fun <T : Any> set(key: CapabilityKey<T>, value: T) { parts[key] = value }

    /** The latest rejected payment declaration; on a payment takeover it fills in the item and amount the model did not write. */
    var refusedPay: ConfirmationRequest? = null
    /** Whether an App was opened successfully in this task; when not, the checker knows there is no screen to compare against. */
    var appOpened = false
    /** The id of this call; actions inside a page script are numbered by it. */
    var callId = ""
    /** Which external MCP connector this call went through (the name in config); non-empty only while the dispatch is in an MCP operation, and goes into the run record. */
    var mcpConnector: String? = null
    /** Notified once when an MCP call starts (the UI marks the task as "calling X MCP"); the closure returned takes it back when the call ends. */
    var onMcpCallStarted: ((String) -> (() -> Unit))? = null
    /** The path by which actions inside a tool that does not touch the UI (page script) return to the execution entry; for read-only calls, and when not given in tests, actions inside are all not done. */
    var sub: SubActions? = null
    /** The consent of its own tool for this call; the AgentLoop connects in the path that waits for the user's answer, and tests swap in a fake. */
    var ask: AskPort? = null
    /** How many notifications of its own this task has sent (limit 3 per task). */
    var selfNotifies = 0
    /** How many user-browser actions this task has done (open/search/auto-login, limit 5 per task). */
    var selfBrowserOps = 0
    /** The round this call is in (the loop's "step N"). */
    var currentStep: Int
        get() = shots.step
        set(v) { shots.step = v }

    /** Links in reference material that were given to the model; an open_link without an action can open only these (both uri and package name must match). */
    val allowedLinks = mutableSetOf<Pair<String, String?>>()

    private val saved = mutableListOf<Change>()
    val savedChanges: List<Change> get() = synchronized(saved) { saved.toList() }
    fun noteSaved(c: Change) = synchronized(saved) { saved += c }

    /** The stable ids returned by the latest memory_search; null means this task has not searched yet, an empty list means the latest found nothing. */
    @Volatile private var memoryCandidates: List<String>? = null
    fun noteMemorySearch(ids: List<String>) { memoryCandidates = ids }
    fun memorySearchCandidates(): List<String>? = memoryCandidates

    private val memoryRefusals = mutableSetOf<String>()
    /**
     * Record one memory write refused by the rules; returns whether this one still counts as "just a reply, not counted into consecutive failures": the first time this one is refused,
     * and this task's refusals have not exceeded [MAX_QUIET_MEMORY_REFUSALS]. The same one proposed again as it was (the reply said not to retry), or too many refusals piling up,
     * counts as a failure as usual and is left to the consecutive-failure guard to stop it: on the phone there is no step limit by default, so the step cap cannot be relied on as a backstop.
     */
    fun noteMemoryRefusal(key: String): Boolean =
        synchronized(memoryRefusals) { memoryRefusals.add(key) && memoryRefusals.size <= MAX_QUIET_MEMORY_REFUSALS }

    /** The tool of this call will have the actual effect (effect) reported by the dispatcher: "no change" is said by the effect, with no extra hint here. */
    var reportsEffect = false

    /** Time a capability deliberately stopped for pacing in this call (see [ToolExecution.waitMs]); the capability adds to it when it pauses, and the dispatcher hands it into the result after clearing it on each call. */
    var pacedWaitMs = 0L

    /** How many gentle scrolls were made during the dwell in this call (see [com.ganguydhrubo.aira.core.screen.uistate.IdleScroll]); like [pacedWaitMs] cleared on each call, and goes only into the run record. */
    var idleScrolls = 0
}

/** The declaration fields written by the model are shortened to fit what the UI shows as they are. */
internal fun capField(s: String): String = s.trim().let { if (it.length <= CONFIRM_FIELD_MAX) it else it.take(CONFIRM_FIELD_MAX - 1) + "…" }

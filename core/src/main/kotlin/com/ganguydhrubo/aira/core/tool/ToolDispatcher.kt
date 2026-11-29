package com.ganguydhrubo.aira.core.tool

import com.ganguydhrubo.aira.core.learn.knowledge.Link
import com.ganguydhrubo.aira.core.screen.observation.CORE_SOURCE
import com.ganguydhrubo.aira.core.screen.observation.ObsKind
import com.ganguydhrubo.aira.core.screen.observation.Observation
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.learn.memory.Change
import com.ganguydhrubo.aira.core.learn.memory.UserUtterances
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.safety.gate.GateTarget
import com.ganguydhrubo.aira.core.run.SKIPPED_FOR_NEW_MESSAGE
import com.ganguydhrubo.aira.core.run.waitOrSteer
import com.ganguydhrubo.aira.core.safety.verify.Evidence
import com.ganguydhrubo.aira.core.screen.vision.ImageOps
import com.ganguydhrubo.aira.core.screen.vision.ModelImage
import com.ganguydhrubo.aira.core.screen.vision.VisionService
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.ganguydhrubo.aira.core.screen.visual.Shots
import com.ganguydhrubo.aira.core.capability.Capability
import com.ganguydhrubo.aira.core.capability.Paced
import com.ganguydhrubo.aira.core.capability.PromptEnv
import com.ganguydhrubo.aira.core.capability.PromptSections
import com.ganguydhrubo.aira.core.safety.guard.OffScreenGuard

/**
 * The entry for tool calls: parses arguments, finds the tool by name in [ToolRegistry] and executes it, then does the wrap-up shared by all tools
 * (attach the screen after an action, clear points obtained by sight, the action list, check material). Specific tools are all in their own capabilities, which this class does not know.
 * Built by the assembly layer from this task's capabilities: [tools] is all the tools (in the order sent to the model), [sections] are the system prompt's group paragraphs (in assembly order).
 *
 * The UI state of capabilities with a UI (phone, web) is not here: the assembly layer gives a [SurfaceLayer], and before and after each call the dispatcher does UI things only through it.
 * Before each call it records which screen is being operated by the screen the tool belongs to ([aim]); when an id from the wrong screen is used it is not handed to the port, and it directly says which set of tools to use.
 */
class ToolDispatcher internal constructor(
    private val capabilities: List<Capability>,
    tools: List<AgentTool>,
    private val sections: List<PromptSections>,
    config: ToolConfig,
    /** The layer shared by capabilities with a UI; built from this task's tool context (UI state is put into the context, and the capability's tools take it from there). */
    surfaceLayer: (ToolContext) -> SurfaceLayer,
    /** How to recognise tool names from before renaming (see [LegacyNames]). */
    formerPrefix: Map<String, String> = emptyMap(),
    renamed: Map<String, String> = emptyMap(),
    /** Old names removed with no replacement tool -> what to do now (see [LegacyNames]). */
    retired: Map<String, String> = emptyMap(),
    /** Old names changed entirely -> the current name (see [LegacyNames]). */
    moved: Map<String, List<String>> = emptyMap(),
    /** Capabilities whose availability can be changed by an external choice; only these tools are rechecked in the catalogue and before execution. */
    dynamicCapabilities: Set<String> = emptySet(),
) {
    private val evidenceLog = EvidenceLog()
    private val shots = Shots()
    internal val ctx = ToolContext(
        config, evidenceLog, ToolIndex(tools), capabilities.firstNotNullOfOrNull { it.scripts }, shots,
    )
    /** The layer shared by capabilities with a UI (phone, web); everything about the UI goes through it. */
    private val surfaces = surfaceLayer(ctx)

    init {
        capabilities.forEach { it.onTaskStart(ctx) }
    }

    /** Groups expanded on use: one group per collapsed capability, plus one group of general tools shared by capabilities with a screen ([ToolGroups.SCREENS]; when no screen is collapsed they are always present). */
    private val folding: List<String> = capabilities.filter { it.folds }.map { it.id }
    private val screenGroups: Set<String> = capabilities.filter { it.folds && it.family != null }.map { it.id }.toSet()

    private fun groupOf(t: AgentTool): String? = when {
        t.capability in folding -> t.capability
        t.withScreens && screenGroups.isNotEmpty() -> ToolGroups.SCREENS
        else -> null
    }

    private val registry = ToolRegistry(ctx, tools, ::groupOf, dynamicCapabilities)

    /** The capability groups expanded in this task (in order of expansion). */
    private val opened = linkedSetOf<String>()
    /** The capability groups really used in this task (a tool in the group was called; an entry that is enough alone does not count): the next round's start expands them in advance by this. */
    private val usedGroups = linkedSetOf<String>()

    /** Groups that this task gave tools to but gave no entry for (a read-only task running commands does not get it): not collapsed, expanded at the start, so the whole group is not invisible. */
    private val entryless: Set<String> by lazy { folding.filter { registry.members(it).isNotEmpty() && !registry.hasEntry(it) }.toSet() }

    /** Expanded capability groups (not including [ToolGroups.SCREENS]). */
    val expanded: Set<String> get() = entryless + opened

    /** The capability groups really used in this task. */
    val used: Set<String> get() = usedGroups.toSet()

    /** Expand [group] (only if this task offers tools of it); returns true for one newly expanded. */
    fun expand(group: String): Boolean = group in folding && group !in entryless && registry.members(group).isNotEmpty() && opened.add(group)

    /**
     * Expand in advance at the start: the groups used in the previous round ([previous]), and those the capabilities think will certainly be needed from this request (the sandbox when carrying files in the workspace, see [Capability.preload]).
     * Returns the groups expanded.
     */
    fun preload(task: String, previous: Collection<String>): List<String> =
        capabilities.filter { it.folds && (it.id in previous || it.preload(task)) }.map { it.id }.filter(::expand)

    /** The user's sentence with each capability's descriptions removed (see [Capability.userWords]); what he typed this time still has quotes and attachment lines removed, see [com.ganguydhrubo.aira.core.agent.UserWords.typed]. */
    fun userWords(text: String): String = capabilities.fold(text) { t, c -> c.userWords(t) }

    private fun openSet(): Set<String> = expanded.let { e -> if (e.any { it in screenGroups }) e + ToolGroups.SCREENS else e }

    /**
     * The tools sent to the model now: the always-present ones, the expanded groups (full text), and collapsed groups give only the entry (short description), in a fixed order (see [ToolGroups]).
     * [screenExtra] is a definition the loop gives itself, appearing together with the groups that have a screen (multi-step). With [all] every group is treated as expanded.
     */
    fun offeredNow(screenExtra: List<ToolSpec> = emptyList(), all: Boolean = false): List<ToolSpec> =
        registry.layered(if (all) folding.toSet() + ToolGroups.SCREENS else openSet(), if (screenGroups.isEmpty()) emptyMap() else mapOf(ToolGroups.SCREENS to screenExtra)).let {
            if (screenGroups.isEmpty()) it + screenExtra else it
        }

    /** Old tool name -> current name; used when reading old personal skills and procedures, and when an old name is called a hint of the new name is given. */
    val legacy = LegacyNames(ctx.tools, formerPrefix, renamed, retired, moved)

    /** The vision model; when empty (no image-capable model in settings) vision tools are not offered. */
    val vision: VisionService? get() = ctx.config.vision
    /** The main model can see images itself. */
    val seesImages: Boolean get() = ctx.config.visionEnabled
    /** After a successful write, wait for the UI to settle and read one more screen, putting the difference from the previous screen into the screen field of the result. */
    val inlineScreen: Boolean get() = ctx.config.inlineScreen
    /** What the user said in this task; the quotes in memory_save / memory_edit are checked against it; AgentLoop adds to it. */
    val utterances: UserUtterances? get() = ctx.config.utterances
    private val imageOps: ImageOps? get() = ctx.config.imageOps

    /** Used by the loop to assemble the "available channels" line (to see whether a skill has a web way). */
    internal val skillCatalog: GuideCatalog? get() = ctx.config.skills
    /** The id of the capability with a UI used most recently; at task start it is the first (the phone). */
    val surface: String get() = surfaces.current

    /** The version of that place written in the run state (mobile or desktop version of a web page); null if none or unreadable. */
    suspend fun placeMode(): String? = surfaces.mode()

    /** This task offers a tool that runs skill scripts (the note on reference material is written accordingly). */
    fun scriptsOffered(): Boolean = ctx.scripts?.offered() == true

    /**
     * Whether each capability and core paragraph in the system prompt is present, judged by the same tool list [specs] sent to the model; a collapsed capability group has its own paragraph only after expansion.
     * With [all] every group is treated as expanded (the prompt version is computed as if all are present).
     */
    fun promptSections(specs: List<ToolSpec>, all: Boolean = false): List<String> {
        val offered = specs.map { it.name }.toSet()
        val screens = capabilities.filter { it.family != null }.count { c -> offered.any { n -> ctx.tools[n]?.capability == c.id } }
        val open = if (all) null else capabilities.filter { !it.folds || it.id in expanded }.map { it.id }.toSet()
        val openScreens = capabilities.filter { it.family != null && (open == null || it.id in open) }
            .count { c -> offered.any { n -> ctx.tools[n]?.capability == c.id } }
        val env = PromptEnv(offered, inlineScreen, screens, open, openScreens)
        return sections.flatMap { it.sections(env) }
    }

    /** The guard for tools that do not touch the screen (one per task); null if none. */
    fun offScreenGuard(): OffScreenGuard? = capabilities.firstNotNullOfOrNull { it.guard() }

    fun definitions(): List<ToolSpec> = registry.definitions()

    /** Changes the screen or page state (must pass the lock-screen / pause gate): derived from the risk the tool declares. */
    fun writesScreen(name: String): Boolean = registry.declared(name)?.writesScreen == true

    /** A tool that does not touch the screen (sandbox and the like): it skips the screen guard and is managed by its own guard; images in the result are files. */
    fun offScreen(name: String): Boolean = registry.declared(name)?.offScreen == true

    /** The purpose the model wrote for this call (the added reason parameter); null if the tool has its own field called reason and it was not written or was left empty. */
    fun callReason(name: String, args: JsonObject): String? {
        if (registry.declared(name)?.def?.ownReason == true) return null
        return (args["reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.ifEmpty { null }
    }

    /** Look up a tool declaration by name (action, whether batchable, how it is described in the UI...). */
    val index: ToolIndex get() = ctx.tools

    /** Tool names that can go into do_steps, in the order listed in the definition. */
    fun batchable(): List<String> = registry.batchable()

    /** The action this tool does; null for an unknown name. */
    fun verb(name: String?): Verb? = ctx.tools.verb(name)

    /** Which screen this tool acts on (a screen tool's capability id); null if it is not a screen tool. */
    fun surfaceOf(name: String): String? = surfaces.surfaceOf(registry.declared(name))

    /** Does not touch the UI itself, and the actions inside come back one by one through the execution entry (page script). */
    fun composite(name: String): Boolean = registry.declared(name)?.composite == true

    /** What the irreversibility judgement looks at for this tool's target; only tools declared External have it. */
    fun gateTarget(name: String): GateTarget? = registry.declared(name)?.takeIf { it.risk == Risk.External }?.gateTarget

    /** After each clipping or compaction of history the loop tells the dispatcher which reads the model can still see (by id); when the diff's base is not among them the full copy is sent. */
    fun setVisibleObservations(readIds: Set<String>) = surfaces.setVisible(readIds)

    /**
     * A call begins: record which screen it operates (a screen tool is its own screen; a general tool with a surface parameter goes by the parameter; the rest keep the current screen),
     * until the matching [release]. The execution entry enters once before judgement, and once more at dispatch.
     */
    fun aim(name: String, args: JsonObject) {
        surfaces.enter(registry.declared(name)?.aimAt(args))
    }

    /** That call ends; only on success does its screen count as the most recently operated screen (a failed call does not change the default). */
    fun release(succeeded: Boolean) = surfaces.leave(succeeded)

    /**
     * A tool for this screen operated with another screen's id: not handed to the port, the result is wrong_surface, saying which screen the id belongs to and which tool to use.
     * null when the screen the id belongs to cannot be recognised (too old, mistyped): handed to the tool as usual (treated as stale).
     */
    fun misaimed(name: String, args: JsonObject): ToolExecution? = registry.declared(name)?.let { surfaces.misaimed(it, args, ctx.tools) }

    /** A read-only call (read the screen, report failure and the like): any tool declared as changing the screen, page or sandbox is refused, as those can only be done through the execution entry. */
    suspend fun executeRead(call: Part.ToolCall, step: Int? = null): ToolExecution {
        val tool = registry.declared(call.name)
        if (tool != null && (!tool.readOnly || !tool.readOnly(parseArgs(call.argsJson)))) {
            return fail("not_a_read", Feedback.format("not_a_read", "tool" to call.name), recoverable = false)
        }
        return dispatch(call, step, null)
    }

    /**
     * [pass] can only be given by the execution entry (guards, gates, the irreversibility judgement and the record are all there).
     * [step]: the loop's round number, consistent with the "step N" of the folded summary; when not given, by the number of calls executed.
     * [sub]: an action in web_script returns to the loop through it (guards, gates and records as usual); when not given, all actions in the script are not done.
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun execute(call: Part.ToolCall, pass: ActionPass, step: Int? = null, sub: SubActions? = null): ToolExecution = dispatch(call, step, sub)

    private var executed = 0

    /** The host may provide run-level manual control; core does not depend on the UI or device input implementation. */
    var manualControl: com.ganguydhrubo.aira.core.run.ManualControl? = null
    private val manualObserver = com.ganguydhrubo.aira.core.run.ManualControl.Observer()

    private suspend fun dispatch(call: Part.ToolCall, step: Int?, sub: SubActions?): ToolExecution {
        return try { withScreenControl(call.name, successful = { it: ToolExecution -> it.content["ok"] != JsonPrimitive(false) }) {
            dispatchAutomatic(call, step, sub)
        } } catch (e: com.ganguydhrubo.aira.core.run.ManualControl.Interrupted) {
            fail(com.ganguydhrubo.aira.core.run.ManualControl.CHANGED, e.message.orEmpty(), recoverable = true)
        }
    }

    /** Locks only a single screen operation; the sub-steps of a combined script each pass through this entry, and tools that are not on a screen do not take the touch right. */
    internal suspend fun <T> withScreenControl(name: String, successful: (T) -> Boolean, block: suspend () -> T): T {
        val control = manualControl ?: return block()
        if (offScreen(name) || composite(name)) return block()
        val verb = verb(name)
        val observation = verb in setOf(Verb.Observe, Verb.ListElements, Verb.Screenshot, Verb.ReadPage)
        // Background web page text cannot prove the current screen was seen; each dispatcher records its own observation generation separately.
        return control.automatic(observation, refresh = observation && verb != Verb.ReadPage,
            refreshed = successful, observer = manualObserver, block = block)
    }

    private suspend fun dispatchAutomatic(call: Part.ToolCall, step: Int?, sub: SubActions?): ToolExecution {
        surfaces.skip()
        val tool = registry[call.name] ?: return unknown(call.name, parseArgs(call.argsJson))
        // A tool in a collapsed group (an entry, or one the model called from memory without being shown it) executes as usual; its group is expanded from then on, the result says so in one sentence, and from the next call the whole group is visible
        val group = groupOf(tool)
        if (group != null && group != ToolGroups.SCREENS && tool.entry != Entry.Alone) usedGroups += group
        val opening = when {
            group == null || tool.entry == Entry.Alone -> null
            group == ToolGroups.SCREENS -> surfaces.current.takeIf { it in screenGroups }
            else -> group
        }?.takeIf(::expand)
        val result = dispatchTool(tool, call, step, sub)
        val nextGroups = result.followUpTools.mapNotNull { verb ->
            ctx.tools.nameOf(verb)?.let { registry[it] }?.let(::groupOf)
        }.distinct().filter(::expand)
        val openings = listOfNotNull(opening) + nextGroups
        return if (openings.isEmpty()) result else result.with(content = JsonObject(result.content + (MORE_TOOLS to JsonPrimitive(openings.joinToString("\n") { opened ->
            Feedback.format("group_opened", "group" to opened,
                "examples" to registry.members(opened).filter { registry[it]?.entry == null }.take(4).joinToString())
        }))))
    }

    private suspend fun dispatchTool(tool: AgentTool, call: Part.ToolCall, step: Int?, sub: SubActions?): ToolExecution {
        val args = try {
            val el = if (call.argsJson.isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(call.argsJson)
            Args(tool.def(ctx), el as? JsonObject ?: throw ArgError("arguments", "must be a JSON object"))
        } catch (e: ArgError) {
            return invalid(e)
        } catch (e: kotlinx.serialization.SerializationException) {
            return invalid(ArgError("arguments", "not valid JSON"))
        }
        shots.idAsSnapshot(args.o)?.let { return it }
        misaimed(call.name, args.o)?.let { return it }
        aim(call.name, args.o)
        var ok = false
        try {
            return run(tool, args, call, step, sub).also { ok = it.content["ok"] == JsonPrimitive(true) }
        } finally {
            release(ok)
        }
    }

    private suspend fun run(tool: AgentTool, args: Args, call: Part.ToolCall, step: Int?, sub: SubActions?): ToolExecution {
        executed++
        ctx.currentStep = step ?: executed
        evidenceLog.step = ctx.currentStep
        ctx.callId = call.id
        ctx.sub = sub
        // Actions inside a page script also come through here: each records its own dwell, and the outer one still includes the inner ones
        val outerWait = ctx.pacedWaitMs
        val outerIdle = ctx.idleScrolls
        ctx.pacedWaitMs = 0
        ctx.idleScrolls = 0
        var mcpConnector: String? = null
        // The UI preparation (the target the route needs, a look before an action that changes the UI) and the wrap-up are all on the UI side
        val result = surfaces.around(tool, args.o, inlineScreen) { reportsEffect ->
            // Nested call (an action inside a page script): connectors passed by the inner layer belong to the inner call, and the outer one restores its own copy
            val outerMcpConnector = ctx.mcpConnector
            ctx.mcpConnector = null
            ctx.reportsEffect = reportsEffect
            try {
                if (!tool.yieldsToSteer) tool.execute(args, ctx)
                else waitOrSteer { tool.execute(args, ctx) } ?: failCode(SKIPPED_FOR_NEW_MESSAGE)
            } catch (e: com.ganguydhrubo.aira.core.device.access.AppAccessDenied) {
                throw e
            } catch (e: ArgError) {
                invalid(e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("operation_failed", Feedback.format("operation_failed", "tool" to tool.name, "error" to (e.message ?: e::class.simpleName)))
            } finally {
                ctx.reportsEffect = false
                mcpConnector = ctx.mcpConnector
                ctx.mcpConnector = outerMcpConnector
            }
        }
        val waited = ctx.pacedWaitMs
        ctx.pacedWaitMs = outerWait + waited
        val idled = ctx.idleScrolls
        ctx.idleScrolls = outerIdle + idled
        val ok = result.content["ok"] == JsonPrimitive(true)
        if (tool.logged) evidenceLog.logAction(stepLabel(), tool.name, tool.logTarget(args.o, result, ctx), tool.logTyped(args.o, result), result, tool.wideTarget)
        // What was read (given by the capability in the result, and given separately by the tool from the result) is recorded into the ledger, and the result is replaced with those entries from the ledger
        val seen = remember(result.observations + tool.observations(args.o, result, evidenceLog), tool.capability)
        // Text typed into an input field (the port explicitly says it is not a password field): the echo of the input field in a later screen read does not vouch for the answer
        if (tool.verb == Verb.TypeText && ok && result.content["secret"] == JsonPrimitive(false)) args.o.argStr("text")?.let(evidenceLog::noteTyped)
        // Gentle scrolls during the dwell: recorded only into the run record and not given to the model; connectors passed through likewise go only into the record
        val record = if (idled == 0 && mcpConnector == null) result.record else JsonObject(buildMap {
            putAll(result.record)
            if (idled > 0) put("idleScrolls", JsonPrimitive(idled))
            mcpConnector?.let { put("mcpConnector", JsonPrimitive(it)) }
        })
        return result.with(observations = seen, place = placeAfter(tool.verb, result.content), waitMs = waited, record = record)
    }

    /** Record into the ledger; entries with no origin written use [capability] (core for core tools). Returns the entries recorded in the ledger, each also handed to [observer]. */
    private fun remember(observations: List<Observation>, capability: String?): List<Observation> =
        observations.mapNotNull { o -> evidenceLog.observe(if (o.source != null) o else o.copy(source = capability ?: CORE_SOURCE))?.also { observer?.invoke(it) } }

    /** Each observation recorded into the evidence ledger (the run record records them as they are, and evaluation can rebuild the ledger the same way); set by the loop. */
    var observer: ((Observation) -> Unit)? = null

    /** Notification when an MCP call starts/ends (the loop marks the task state as calling which connector). */
    fun observeMcpCalls(onStarted: (String) -> (() -> Unit)) {
        ctx.onMcpCallStarted = onStarted
    }

    /** An unknown tool; when it is a name from before renaming, say what it is now called (the model is not silently swapped to the new name). */
    private fun unknown(name: String, args: JsonObject) = ToolExecution(buildJsonObject {
        put("ok", false); put("error", "unknown_tool"); put("tool", name)
        val now = legacy.replacements(name, args).filter { registry[it] != null }
        val instead = legacy.retiredAs(name)
        put("message", if (instead != null) Feedback.format("unknown_tool_retired", "name" to name, "instead" to instead)
            else if (now.isNotEmpty()) Feedback.format("unknown_tool_renamed", "name" to name, "tools" to now.joinToString(" or "))
            else Feedback.format("unknown_tool", "name" to name, "tools" to (registry.listedNames().joinToString())))
        put("recoverable", true)
    })

    /** The position of the evidence ledger now (see [EvidenceLedger.lastId]); recorded before an action, and later [readSince] is used to see whether anything was re-read after the action. */
    fun ledgerMark(): Int = evidenceLog.ledger.lastId

    fun readSince(mark: Int): Boolean = evidenceLog.ledger.readSince(mark)

    /** Find a tool registered in this task by name; null if unknown. */
    internal fun declared(name: String): AgentTool? = registry.declared(name)

    /** The risk the tool declares; null for an unknown name. */
    fun declaredRisk(name: String): Risk? = registry.declared(name)?.risk
    /** The approval risk the tool declares by this call's arguments (only tools not on the screen have it); null if none declared. */
    fun approvalRisk(name: String, args: JsonObject = JsonObject(emptyMap())): com.ganguydhrubo.aira.core.action.Risk? =
        registry.declared(name)?.approvalRisk(args)

    /** The user's answer obtained by ask_user; the checker compares against facts the user gave. */
    /** A screen the user sent (text on the screen) is also grounds: what the answer says about on-screen content comes from here. */
    fun noteUserScreen(screen: com.ganguydhrubo.aira.core.screen.user.UserScreen) {
        if (screen.blocked || screen.lines.isEmpty()) return
        evidenceLog.observe(Observation(ObsKind.Read, screen.lines.joinToString("\n") { it.text }, source = CORE_SOURCE,
            place = screen.packageName?.let(com.ganguydhrubo.aira.core.screen.observation.Place::app),
            trust = com.ganguydhrubo.aira.core.screen.observation.Trust.Untrusted))
    }

    fun noteUserAnswer(prompt: String, answer: String) {
        evidenceLog.observe(Observation(ObsKind.UserSaid, "Asked the user \"${prompt.take(200)}\", the user answered: $answer", source = CORE_SOURCE))
        capabilities.forEach { it.onUserAnswered(ctx) }
    }

    /**
     * Evidence for the checker: the capability most recently in use takes another look ([Capability.freshLook], which does not affect what the model holds), plus this task's evidence ledger and action list.
     * [withImage] attaches one frame; pages protected against screenshots are not captured. When [fresh] is false there is no new look (only the ledger is wanted, for the literal check).
     */
    suspend fun evidence(withImage: Boolean = false, fresh: Boolean = true): Evidence {
        val e = evidenceLog
        // Even when how it looks now cannot be seen, what was read earlier is still handed over, and the checker judges
        val look = if (fresh) capabilities.firstOrNull { it.id == surface }?.freshLook(ctx, withImage) else null
        return Evidence(look?.observations.orEmpty(), look?.image, e.ledger.copy(), e.actionLog.toList(), look?.protected == true, ctx.appOpened,
            e.takeovers.toList(), userFacts = e.userFacts.toList())
    }

    /** When on, fetch the target element and anchors before a write action executes (set by the loop when the replay switch is on). */
    var captureTargets: Boolean
        get() = surfaces.captureTargets
        set(v) { surfaces.captureTargets = v }

    /** For the run record: the port id that the model id corresponds to now (given by the UI side; empty if none). */
    fun portRecord(tool: String, args: JsonObject): JsonObject = surfaces.portRecord(registry.declared(tool), args)

    /** Wait for the place now in use to settle, at most [timeoutMs]; returns as usual even when the state cannot be read. */
    suspend fun settle(timeoutMs: Long) = surfaces.settle(timeoutMs)

    /** The text the place now in use shows (one entry per element, no ids registered, and what the model holds is not changed); empty if it cannot be read. */
    suspend fun visibleText(): List<String> = surfaces.visibleText()

    /** Wait in the place now in use until [until] holds (or an unexpected event is seen, the time limit is reached, or [interrupted]); see [SurfaceLayer.waitUntil]. */
    suspend fun waitUntil(until: Until, clock: () -> Long, interrupted: () -> Boolean): UntilOutcome = surfaces.waitUntil(until, clock, interrupted)

    /** An outward action (send, submit) is about to be done on this screen: hand it to this screen's capability ([Capability.onOutwardStart]), and always follow with [outwardEnd] once done. */
    fun outwardStart(site: String) {
        capabilities.firstOrNull { it.id == surface }?.onOutwardStart(ctx, site)
    }

    /** The outward action is done ([done]: it succeeded). */
    fun outwardEnd(site: String, done: Boolean) {
        capabilities.firstOrNull { it.id == surface }?.onOutwardEnd(ctx, site, done)
    }

    /** An action that changes the screen is about to be done on this screen: pause for a while at the pace of this screen's capability ([Capability.beforeWrite]). */
    internal suspend fun beforeWrite(tool: String, outward: Boolean): Paced {
        suspend fun prepare() = capabilities.firstOrNull { it.id == surface }?.beforeWrite(ctx, verb(tool), outward) ?: Paced.NONE
        return manualControl?.automatic(observer = manualObserver) { prepare() } ?: prepare()
    }

    /** That action is done: handed to this screen's capability ([Capability.afterWrite]). */
    internal fun afterWrite(tool: String, result: JsonObject) {
        capabilities.firstOrNull { it.id == surface }?.afterWrite(ctx, verb(tool), result)
    }

    /** The outcome of a takeover is known only after it is handed back, and the loop adds it to the action list (the checker uses it to know whether the takeover really happened). */
    fun noteTakeover(reason: String, back: HandBack) {
        val effect = when (back.outcome) {
            HandBackOutcome.complete -> if (back.userFinished) "The user said they did it themselves (not verified)" else "The user handed back (not verified)"
            HandBackOutcome.skipped -> "Takeover was skipped"
            HandBackOutcome.timeout -> "Takeover timed out, nobody handled it"
            HandBackOutcome.aborted -> "The task was cancelled"
        }
        evidenceLog.noteTakeover("${stepLabel()} ${ctx.tools.nameOf(Verb.HandToUser)}($reason) $effect")
        if (back.outcome == HandBackOutcome.complete) capabilities.forEach { it.onUserAnswered(ctx) }
    }

    /** The "step N" in the action list is consistent with the loop's round (several steps in a batch belong to one round); replay has no round. */
    private fun stepLabel() = if (ctx.currentStep > 0) "step ${ctx.currentStep}" else "replay"

    /** One image sent to the main model, encoded uniformly by [ModelImage]; [screenshotId] is the id for looking back at the screen picture. */
    fun modelImage(img: ByteArray, screenshotId: Int?): Part.Image = ModelImage.part(img, imageOps, screenshotId)

    /**
     * A frame of the place now in use and its id (can be looked back at) when the main model can see images; not given for protected pages and payment pages; null when nothing is open or it cannot be obtained.
     * Used when replay hands back.
     */
    suspend fun imageNow(): Pair<ByteArray, Int>? = surfaces.imageNow()

    /** How it looks now: the content given to the model ([content], ids registered as with a read) together with the picture at the same moment ([image], null if none). */
    class Glance(val content: JsonObject, val image: ByteArray?, val imageId: Int, val observations: List<Observation> = emptyList())

    /** Look once more after an action when the main model can see images: content and picture are from the same moment; null when nothing is open. What is read goes into the ledger. */
    suspend fun lookNow(): Glance? = surfaces.viewNow()?.let { v -> Glance(v.content, v.image, v.imageId, remember(v.observations, surface)) }

    /** Whether the tool that opens links would let this set of arguments through right now (looking only at the link rules and reference material; nothing is executed). */
    fun linkAllowed(action: String?, uri: String?, pkg: String?): Boolean =
        LinkPolicy.check(action, uri, pkg) == null && (action != null || (uri to pkg) in ctx.allowedLinks)

    /** Registered when the loop hands reference material with links to the model; these links are recorded. */
    fun allowLinks(links: List<Link>) {
        links.forEach { ctx.allowedLinks += it.uri to it.packageName }
    }

    /** What memory_save / memory_edit wrote in this task (the result card shows the change and it can be undone). */
    val savedChanges: List<Change> get() = ctx.savedChanges

    private companion object {
    /** The field the result says when a group was expanded. */
        const val MORE_TOOLS = "moreTools"
    }

    /** For tests: whether the image is still kept in the look-back record. */
    internal fun keepsRecallImages(): Boolean = shots.recalls.any { it.png != null }
}

package com.ganguydhrubo.aira.core.screen.uistate

import com.ganguydhrubo.aira.core.net.UrlHost
import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.learn.replay.Anchors
import com.ganguydhrubo.aira.core.learn.replay.Selector
import com.ganguydhrubo.aira.core.tool.AgentTool
import com.ganguydhrubo.aira.core.tool.LOCATED_REF
import com.ganguydhrubo.aira.core.tool.SurfaceLayer
import com.ganguydhrubo.aira.core.tool.ToolContext
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import com.ganguydhrubo.aira.core.tool.ToolConfig
import com.ganguydhrubo.aira.core.tool.ToolExecution
import com.ganguydhrubo.aira.core.tool.ToolIndex
import com.ganguydhrubo.aira.core.tool.Until
import com.ganguydhrubo.aira.core.tool.UntilOutcome
import com.ganguydhrubo.aira.core.tool.Verb
import com.ganguydhrubo.aira.core.tool.argStr
import com.ganguydhrubo.aira.core.tool.fail
import com.ganguydhrubo.aira.core.tool.failCode
import com.ganguydhrubo.aira.core.tool.writesScreen
import com.ganguydhrubo.aira.core.screen.visual.Shots
import com.ganguydhrubo.aira.core.screen.vision.LocateResult
import com.ganguydhrubo.aira.core.screen.vision.Locator
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Where one action lands, given by the UI side; the irreversible check and approval at the execution entry read only this:
 * [args] are the arguments used for judging (when tapping an @vN found by looking at the image, replaced by the coordinates and the seen text it registered), [aimed] is the model's view (the read found by snapshotId,
 * or when no id was given, the screen the coordinate conversion would use), [bySight] means the tapped position came from looking at the image, [seen] is the seen text the vision model confirmed on a second look,
 * [readAgeMs] is how long ago that read was (null if unknown). [now] looks again right now (read only when an irreversible check is needed; refs are not registered).
 */
class ActionTarget internal constructor(
    val args: JsonObject,
    val aimed: ScreenSnapshot?,
    val bySight: Boolean,
    val seen: String?,
    val readAgeMs: Long?,
    private val look: suspend () -> ScreenSnapshot?,
) {
    suspend fun now(): ScreenSnapshot? = look()
}

/** Arguments that point at a target by description: the text the element shows, its name or the input hint; a role may be added. */
const val DESCRIBED_ELEMENT = "element"
const val DESCRIBED_ROLE = "role"
/** If given together with the description, it is unclear which to follow. */
private val DESCRIBED_CONFLICTS = listOf("ref", "snapshotId", "x", "y")
/** Error code when a page dialog is up (see DIALOG_OPEN in cap/web). */
private const val DIALOG_OPEN_CODE = "dialog_open"
/** The most to list when more than one matches. */
private const val DESCRIBED_LISTED = 6
/** Reasons for having looked at the image and found nothing or not confirmed (the rest are picture unavailable or cannot look). */
private val SIGHT_MISSED = setOf("not_found", "name_mismatch", "not_confirmed", "unverified_grounding", "vision_unavailable")

/** Result of finding a target by description: [Resolved] is the arguments with the ref substituted and the element found, [Failed] is the failure result for the model. */
sealed interface Described {
    /**
     * [note]: note attached to the action result when the match was by prefix or containment (what was described, what it actually matched); null when identical.
     * [element] null: not in the tree, a point found by looking at the image (arguments replaced with @vN).
     */
    class Resolved(val args: JsonObject, val element: UiElement?, val note: JsonObject? = null) : Described
    class Failed(val result: ToolExecution) : Described
}

/**
 * UI state shared by the capabilities that have a UI in one task (phone, web): one read state per screen, which screen is being operated, the action target shown to the execution entry, the target and anchor the route needs.
 * The dispatcher does the UI wrap-up through it before and after each call (look before the action, work out the actual effect, attach the UI after the action, clear points found by looking at the image);
 * the dispatcher and the core loop do not know it and use it only through [SurfaceLayer]. It is put into the tool context by [attach] at the start, and tools with a UI take it from the context.
 */
internal class Interfaces(
    surfaces: List<Surface>,
    stableRefs: Boolean,
    private val config: ToolConfig,
    val shots: Shots,
    /** The latest UI text read (shared by several screens); what is read after an action is not recorded again if it is the same. */
    lastRead: () -> String?,
) : SurfaceLayer {
    companion object {
        /**
         * UI state of this task: [surfaces] are the screens with a port attached, [stableRefs] when on uses stable refs across reads (always on when actions bring their own screen and elements come first).
         * Put into [ctx], and tools with a UI take it from there.
         */
        fun attach(ctx: ToolContext, surfaces: List<Surface>, stableRefs: Boolean): Interfaces =
            Interfaces(surfaces, stableRefs || ctx.config.inlineScreen || ctx.config.adaptiveVision, ctx.config, ctx.shots) {
                ctx.evidence.recentReads.lastOrNull()
            }.also { ctx[INTERFACES] = it }
    }

    val focus = SurfaceFocus(surfaces)
    val sessions: Map<String, ScreenSession> = focus.surfaces.associate { s ->
        s.id to ScreenSession(s, stableRefs, config.visionEnabled, config.recordFrames, lastRead, shots, config.vision, config.adaptiveVision)
    }
    private val gateView = GateView()

    suspend fun checkAppAccess(tool: AgentTool?, after: Boolean = false) {
        if (tool == null || tool.offScreen || tool.capability !in sessions || tool.verb == Verb.ListApps) return
        sessionFor(tool).checkAppAccess(current = after || tool.verb !in APP_TARGET_VERBS)
    }

    /** Read state of the screen being operated right now. */
    val session: ScreenSession get() = sessions.getValue(focus.current.id)

    override val current: String get() = focus.current.id

    override fun enter(id: String?) = focus.enter(id)

    override fun leave(succeeded: Boolean) = focus.leave(succeeded)

    /** When on, fetch the target element and anchor before a write runs (set by the loop when the replay switch is on). */
    override var captureTargets: Boolean = false

    /** Read state of the screen of tool [tool]; for a tool that is not a screen tool, the most recently operated screen. */
    private fun sessionFor(tool: AgentTool?): ScreenSession = tool?.capability?.let(sessions::get) ?: session

    /** Which screen this tool acts on; null if it is not a screen tool. */
    override fun surfaceOf(tool: AgentTool?): String? = tool?.capability?.takeIf { it in sessions }

    /**
     * A tool of this screen is operated with a ref of another screen: the result is wrong_surface, saying which screen the ref belongs to and which tool to use.
     * Null when the screen of the ref cannot be recognised (expired too long ago, misspelled), and the tool gets it as usual (treated as expired).
     */
    override fun misaimed(tool: AgentTool, args: JsonObject, tools: ToolIndex): ToolExecution? {
        val own = tool.capability?.let(sessions::get) ?: return null
        val sid = args.argStr("snapshotId") ?: return null
        if (own.owns(sid)) return null
        val owner = sessions.values.firstOrNull { it.owns(sid) }
            ?: sessions.values.firstOrNull { s -> sid.startsWith(s.surface.family.snapshotPrefix) && sid.drop(s.surface.family.snapshotPrefix.length).firstOrNull()?.isDigit() == true }
            ?: return null
        if (owner === own) return null
        val ownerId = owner.surface.id
        return fail("wrong_surface", Feedback.format("wrong_surface",
            "id" to sid, "owner" to ownerId, "tool" to tool.name, "surface" to own.surface.id,
            "instead" to (tools.counterpart(tool.name, ownerId) ?: tools.nameOf(Verb.Observe, ownerId) ?: ownerId),
            "observe" to (tools.nameOf(Verb.Observe, own.surface.id) ?: tool.name)))
    }

    /** What is done on the UI before a call: the target the route needs, and a look before an action that changes the UI. Wrapped up by [finish]. */
    private class Prep(
        val session: ScreenSession,
        val probe: ScreenSession.EffectProbe?,
        val aimed: Pair<UiElement?, List<Int>?>?,
        val playback: com.ganguydhrubo.aira.core.run.record.PlaybackCapture? = null,
    ) {
        /** For this call, the UI side reports the actual effect (effect). */
        val reportsEffect: Boolean get() = probe != null
    }

    override suspend fun around(tool: AgentTool, args: JsonObject, inlineScreen: Boolean, body: suspend (reportsEffect: Boolean) -> ToolExecution): ToolExecution {
        if (tool.offScreen || tool.verb == Verb.ListApps) return body(false)
        // Launching by target may leave a restricted app; the old page is not collected then, and only the allowed page is attached after launch.
        if (tool.verb in APP_TARGET_VERBS) {
            val raw = body(false)
            return finish(tool, args, Prep(session, null, null), raw, inlineScreen)
        }
        val prep = prepare(tool, args)
        return finish(tool, args, prep, body(prep.reportsEffect), inlineScreen)
    }

    private suspend fun prepare(tool: AgentTool, o: JsonObject): Prep {
        val session = this.session
        gateView.capture = if (captureTargets && tool.routable) gateView.captureTarget(session, tool.verb, o) else null
        // An action that changes the UI: look first before the action (element table + picture), and compare the actual effect after the action
        val probe = if (tool.reportsEffect) session.probe(o.argStr("snapshotId")) else null
        val aimed = probe?.let { effectTarget(session, tool.verb, o, it.before) }
        val playback = if (config.recordFrames && tool.writesScreen) {
            val frame = session.playbackFrame()
            val checked = gateView.gateArgs(session, tool.verb, o)
            val snap = gateView.snapshotFor(session, o) ?: probe?.before
            val element = aimed?.first ?: snap?.elements?.firstOrNull { it.ref == o.argStr("ref") }
            com.ganguydhrubo.aira.core.run.record.PlaybackCapture(frame, null,
                com.ganguydhrubo.aira.core.run.record.PlaybackMark.of(tool.verb, checked, element, snap))
        } else null
        return Prep(session, probe, aimed, playback)
    }

    /** The call is not a UI call (or did not reach [prepare]): the route target is not kept. */
    override fun skip() { gateView.capture = null }

    /**
     * After a call: a successful action gets the UI diff attached per [inlineScreen]; the picture is attached per the observation policy, and the actual effect is reported back;
     * after this screen was touched (a failed action also counts, one not executed because of wrong arguments does not), points found earlier on this screen by looking at the image are no longer trusted.
     */
    private suspend fun finish(tool: AgentTool, o: JsonObject, prep: Prep, raw: ToolExecution, inlineScreen: Boolean): ToolExecution {
        val session = prep.session
        session.probeDone()
        val readsAtAction = session.reads
        var result = raw
        val ok = result.content["ok"] == JsonPrimitive(true)
        if (inlineScreen && tool.showsScreenAfter && ok) result = session.withScreen(result)
        // In the old mode a vision main model looks at the post-action picture directly; in tiered mode a picture is added only when the UI diff or the next observe needs it.
        if (tool.showsScreenAfter && ok && !config.adaptiveVision && result.images.isEmpty() && "screen" !in result.content) result = session.withFrame(result)
        val probe = prep.probe
        val aimed = prep.aimed
        if (ok && probe != null && aimed != null) {
            val typed = if (tool.verb == Verb.TypeText) o.argStr("text") else null
            result = session.withEffect(result, probe, tool.verb, readsAtAction, aimed.first, aimed.second, typed)
        }
        // The place before the action is used for attribution; opening an app or a web page reads the destination each returns.
        if (ok && tool.verb != Verb.LaunchApp && tool.verb != Verb.Navigate) {
            probe?.before?.let { before ->
                val location = if (before.web != null) UrlHost.of(before.web.url)?.let { "actionSite" to JsonPrimitive(it) }
                else (before.packageName ?: before.unreadableApp)?.let { "actionApp" to JsonPrimitive(it) }
                if (location != null) result = result.with(record = JsonObject(result.record + location))
            }
        }
        if (tool.writesScreen && result.content["error"] != JsonPrimitive("invalid_arguments")) session.clearLocated()
        if (config.recordFrames && tool.writesScreen && result.content["error"] != JsonPrimitive("invalid_arguments")) {
            // Re-check the current page's permission and screenshot-protection state; only the screen this action happened on is collected.
            result = result.with(playback = com.ganguydhrubo.aira.core.run.record.PlaybackCapture(
                prep.playback?.before, result.frame ?: result.image ?: session.playbackFrame(), if (ok) prep.playback?.mark else null))
        }
        return result
    }

    /**
     * Target used to judge the effect: for an action by ref it is that element in the screen the model holds; for typing or clearing without a ref it is the input field that had focus before the action;
     * the picture region is the extent of the target, and for a coordinate action (including a point found by looking at the image) a small area around the landing point. If neither, (null, null).
     */
    private fun effectTarget(session: ScreenSession, verb: Verb, o: JsonObject, before: ScreenSnapshot?): Pair<UiElement?, List<Int>?> {
        val ref = o.argStr("ref")?.takeIf { !LOCATED_REF.matches(it) }
        val el = when {
            ref != null -> gateView.snapshotFor(session, o)?.elements?.firstOrNull { it.ref == ref }
            verb == Verb.TypeText || verb == Verb.ClearText -> before?.elements?.firstOrNull { it.focused && it.editable }
            else -> null
        }
        fun num(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.toInt()
        val point = gateView.gateArgs(session, verb, o).let { a -> num(a, "x")?.let { x -> num(a, "y")?.let { y -> x to y } } }
        val region = el?.bounds?.takeIf { it.size == 4 } ?: point?.let { (x, y) ->
            val d = EffectTuning.POINT_REGION
            listOf((x - d).coerceAtLeast(0), (y - d).coerceAtLeast(0), (x + d).coerceAtMost(999), (y + d).coerceAtMost(999))
        }
        return el to region
    }

    /**
     * A tap or typing that points at the target by description ([DESCRIBED_ELEMENT] argument, no ref and no coordinates): re-read one screen now (registering refs), find the single matching element,
     * replace the arguments with its ref + snapshotId, and after that the judging, approval, execution and verification are the same as for a ref.
     * When typing and the tree of this screen is missing a piece or unusable and has no matching input field, look at the image instead (see [bySight]).
     * Null if the call is not of this kind; when nothing is found, more than one is found, or the arguments conflict, a failure result for the model is returned and nothing is executed.
     */
    suspend fun described(tool: AgentTool?, args: JsonObject): Described? {
        val verb = tool?.verb
        if (verb != Verb.Tap && verb != Verb.TypeText) return null
        val session = tool.capability?.let(sessions::get) ?: return null
        val text = args.argStr(DESCRIBED_ELEMENT)
        if (text == null) {
            if (DESCRIBED_ROLE in args) return Described.Failed(fail("invalid_arguments", "$DESCRIBED_ROLE: only used together with $DESCRIBED_ELEMENT"))
            return null
        }
        DESCRIBED_CONFLICTS.firstOrNull { it in args }?.let {
            return Described.Failed(fail("invalid_arguments", "$DESCRIBED_ELEMENT: give either $DESCRIBED_ELEMENT or $it, not both"))
        }
        val role = args.argStr(DESCRIBED_ROLE)?.trim()?.ifEmpty { null }
        // The screen read internally: the model did not see it, so it does not count as read by it (does not clear "the screen it holds is stale"); this screen is kept as the "before action" for the following action
        val snap = screenAttempt { session.snapshot(internal = true) }
            ?: return Described.Failed(fail("screen_unavailable", Feedback["screen_unavailable"]))
        // A page dialog is up: the page is stopped and nothing can be tapped
        if (snap.web?.dialog != null) {
            session.clearPrimed()
            return Described.Failed(failCode(DIALOG_OPEN_CODE))
        }
        val observe = session.surface.family.tool("observe")
        val shown = text.trim().take(80)
        val m = DescribedTarget.match(snap.elements, ElementQuery(text, role, field = verb == Verb.TypeText))
        if (m !is DescribedMatch.Found) session.clearPrimed()
        return when (m) {
            is DescribedMatch.Found -> Described.Resolved(
                JsonObject(args.filterKeys { it != DESCRIBED_ELEMENT && it != DESCRIBED_ROLE } +
                    mapOf("ref" to JsonPrimitive(m.element.ref), "snapshotId" to JsonPrimitive(snap.snapshotId))),
                m.element,
                // Not an identical name: say honestly which one matched by description
                if (m.exact) null else JsonObject(mapOf("resolvedFrom" to JsonPrimitive(shown), "matched" to JsonPrimitive(m.element.name.take(80)),
                    "matchedRef" to JsonPrimitive(m.element.ref), "snapshotId" to JsonPrimitive(snap.snapshotId))),
            )
            is DescribedMatch.Ambiguous -> Described.Failed(fail("element_ambiguous", Feedback.format("described.ambiguous",
                "text" to shown, "count" to m.candidates.size, "snapshot" to snap.snapshotId,
                "candidates" to m.candidates.take(DESCRIBED_LISTED).joinToString("; ") { e ->
                    val near = DescribedTarget.neighbour(e, snap.elements)?.let { " near '${it.take(30)}'" }.orEmpty()
                    val off = if (DescribedTarget.usable(e, verb == Verb.TypeText)) "" else " (not actionable)"
                    "${e.ref} ${e.role} '${e.name.take(40)}' at ${e.bounds}$near$off"
                })))
            DescribedMatch.None -> {
                // Typing while the tree of this screen is missing a piece or unusable: not matching in the tree does not mean it is not on the screen, so look at the image to find this field
                val locator = session.locator
                val named = DescribedTarget.match(snap.elements, ElementQuery(text, role)) as? DescribedMatch.Found
                val unexposedField = named?.exact == true && !named.element.role.endsWith("Button", ignoreCase = true)
                if (verb == Verb.TypeText && locator != null && (session.treeBlind(snap) || unexposedField)) bySight(session, locator, args, shown)
                else Described.Failed(fail("element_not_found", Feedback.format("described.none",
                    "text" to shown, "role" to (role?.let { " with role $it" } ?: ""), "observe" to observe)))
            }
        }
    }

    /**
     * Find, by looking at the image, the input field pointed at by description (verified the same way as find_visually: second look with a red box, unconfirmed ones flagged), and replace the arguments with the found @vN:
     * after that, like an @vN passed by the model itself, first check the picture has not changed, that tap goes through the irreversible check, and after pasting, check by on-screen text whether the tap hit.
     */
    private suspend fun bySight(session: ScreenSession, locator: Locator, args: JsonObject, shown: String): Described =
        when (val r = locator.locate(shown, null)) {
            // Looked and found nothing (or the look itself failed): rephrase or give a point; when the picture is unavailable or cannot be looked at (protected, no app open yet) follow the find_visually note
            is LocateResult.NotFound -> Described.Failed(fail("element_not_found", Feedback.format("described.not_seen",
                "text" to shown, "reason" to r.reason,
                "next" to if (r.reason in SIGHT_MISSED) Feedback["described.not_seen.retry"] else r.message)))
            is LocateResult.Found -> {
                session.locatedInfo[r.ref] = Located(shown, null, r.seen, r.unverified)
                Described.Resolved(
                    JsonObject(args.filterKeys { it != DESCRIBED_ELEMENT && it != DESCRIBED_ROLE } +
                        mapOf("ref" to JsonPrimitive(r.ref), "snapshotId" to JsonPrimitive(r.snapshotId))),
                    null,
                    JsonObject(listOfNotNull("resolvedFrom" to JsonPrimitive(shown), "foundBySight" to JsonPrimitive(true),
                        r.seen?.let { "seen" to JsonPrimitive(it) }).toMap()),
                )
            }
        }

    /** The target of this step as seen by the execution entry (see [ActionTarget]); read only, does no action. */
    fun actionTarget(tool: AgentTool?, args: JsonObject): ActionTarget {
        val session = sessionFor(tool)
        val verb = tool?.verb
        val checked = gateView.gateArgs(session, verb, args)
        return ActionTarget(checked, gateView.snapshotFor(session, checked), gateView.visionSourced(session, verb, args),
            gateView.confirmedSeen(session, verb, args), snapshotAgeMs(args.argStr("snapshotId")), ::peek)
    }

    /** How many milliseconds ago that read was; null if it is not among the last few of any screen. */
    private fun snapshotAgeMs(snapshotId: String?): Long? = sessions.values.firstNotNullOfOrNull { s ->
        s.recentSnapshots.firstOrNull { it.snapshotId == snapshotId }?.let { snap -> s.readAt[snap.snapshotId]?.let { System.currentTimeMillis() - it } }
    }

    /** That read (found by the screen of tool [tool] and the snapshotId in the arguments); null if not among the last few. */
    fun snapshotFor(tool: AgentTool?, args: JsonObject): ScreenSnapshot? = gateView.snapshotFor(sessionFor(tool), args)

    /** For the run log: the port ref the model's ref corresponds to right now; empty when stable refs are off, there is no @eN, or the ref has expired. */
    override fun portRecord(tool: AgentTool?, args: JsonObject): JsonObject = gateView.portRecord(sessionFor(tool), args)

    /** When the previous call was a write, its target element (null if none or unrecognised) and the pre-action anchor; otherwise null. */
    fun lastActionTarget(): Pair<Selector?, Anchors>? = gateView.capture?.let { it.target to it.before }

    /** The screen before the previous write was protected from screenshots by the system. */
    fun lastActionProtected(): Boolean = gateView.capture?.snapshot?.protected == true

    /** After the previous write, read one screen now (refs not registered) to get the text newly appeared after the action; null if it was not a write or cannot be read. */
    suspend fun actionAfter(): Anchors? {
        if (gateView.capture == null) return null
        return peek()?.let(::anchorsAfter)
    }

    /** Same as above, using the post-action screen the caller already read. */
    fun anchorsAfter(after: ScreenSnapshot): Anchors? = gateView.anchorsAfter(after)

    /** Re-read the most recently operated screen now, without registering refs or changing the model's read; null when it cannot be read. */
    suspend fun peek(): ScreenSnapshot? = session.peek()

    /** Wait for the most recently operated screen to settle, up to [timeoutMs]; returns as usual even when the state cannot be read. */
    override suspend fun settle(timeoutMs: Long) {
        screenAttempt { session.screen.waitStable(timeoutMs) }
    }

    /** One frame (original image) of the most recently operated screen now and its picture id, registered into look-back; protected pages and payment pages are not captured, null if it cannot be captured. */
    override suspend fun visibleText(): List<String> = peek()?.elements?.map { it.name }.orEmpty()

    override suspend fun waitUntil(until: Until, clock: () -> Long, interrupted: () -> Boolean): UntilOutcome =
        UntilWait(session.screen, ::peek, clock, interrupted).run(until)

    override suspend fun imageNow(): Pair<ByteArray, Int>? = session.currentFrame()

    /** The screen sent after an action when the main model can see images: the picture and element table are from the same moment; null when there is no app on the screen yet. */
    override suspend fun viewNow(): ToolDispatcher.Glance? = session.currentView()

    /** Which reads the model can still see (after trimming and compaction); when the diff's base is not among them a full screen is sent. */
    override fun setVisible(ids: Set<String>) { sessions.values.forEach { it.visible = ids } }

    /** The version of this screen written in the run state right now (mobile or desktop version of a web page); null if none or unreadable. */
    override suspend fun mode(): String? = focus.surfaces.firstNotNullOfOrNull { it.mode }?.invoke()
}

private val APP_TARGET_VERBS = setOf(Verb.LaunchApp, Verb.OpenLink, Verb.ShareText, Verb.SetAlarm, Verb.SetTimer, Verb.ShowAlarms, Verb.AddCalendarEvent)

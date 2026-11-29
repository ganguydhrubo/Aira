package com.ganguydhrubo.aira.core.screen.uistate

import com.ganguydhrubo.aira.core.capability.CapabilityKey
import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.tool.FAILURE_MESSAGES
import com.ganguydhrubo.aira.core.tool.HINT_NOT_SETTLED
import com.ganguydhrubo.aira.core.tool.HINT_TAP_UNCHANGED
import com.ganguydhrubo.aira.core.tool.ToolContext
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import com.ganguydhrubo.aira.core.tool.ToolExecution
import com.ganguydhrubo.aira.core.tool.fail
import com.ganguydhrubo.aira.core.tool.refExpired
import com.ganguydhrubo.aira.core.tool.okObj
import com.ganguydhrubo.aira.core.tool.switchHint
import com.ganguydhrubo.aira.core.screen.vision.LocateRegistry
import com.ganguydhrubo.aira.core.screen.vision.Locator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * UI state in the tool context: put in by [Interfaces.attach] at the start, and taken from here by tools with a UI (phone, web, and the general tools that name a screen).
 * The tool engine (core/tool) does not know these, and uses the UI side only through [com.ganguydhrubo.aira.core.tool.SurfaceLayer].
 */

/** Key of the UI state in the tool context. */
internal val INTERFACES = CapabilityKey<Interfaces>("interfaces")

/** The UI state of this task (the one put in at the start). */
internal val ToolContext.interfaces: Interfaces get() = this[INTERFACES] ?: error("interfaces not attached")

/** The UI state of the dispatcher's task (used when the execution entry and replay judge by the read). */
internal val ToolDispatcher.interfaces: Interfaces get() = ctx.interfaces

/** The read state of each screen, by capability id. */
internal val ToolContext.sessions: Map<String, ScreenSession> get() = interfaces.sessions

/** Which screen was operated most recently. */
internal val ToolContext.focus: SurfaceFocus get() = interfaces.focus

/** The read state of the screen being operated right now (the dispatcher records it before each call by the screen the tool belongs to, see [focus]). */
internal val ToolContext.session: ScreenSession get() = sessions.getValue(focus.current.id)
internal val ToolContext.screen: ScreenPort get() = session.screen

/** The screen being operated right now. */
internal val ToolContext.surface: Surface get() = focus.current
internal val ToolContext.lastSnapshot: ScreenSnapshot? get() = session.lastSnapshot

/** The points found by find_visually on that screen right now (@vN); cleared after any write on that screen. */
internal val ToolContext.located: LocateRegistry get() = session.located
internal val ToolContext.locatedInfo: MutableMap<String, Located> get() = session.locatedInfo

/** describe was looked at after the last write: in the meantime coordinate taps are treated as points obtained by looking at the image. */
internal var ToolContext.described: Boolean
    get() = session.described
    set(v) { session.described = v }
internal val ToolContext.locator: Locator? get() = session.locator

internal fun ToolContext.clearLocated() = session.clearLocated()

/** Turn the port's action result into a tool result: no change, switched to another app, page not settled are all written as hints; a failure gets an explanation by error code. */
internal fun ToolContext.action(r: ActionResult): ToolExecution = when (r) {
    is ActionResult.Ok -> {
        // Switched to another app (not a payment page and the like that the target app itself launched): the payment declaration is void
        if (r.appSwitched != null && !r.switchedByTarget) refusedPay = null
        val hints = listOfNotNull(
            HINT_TAP_UNCHANGED.takeIf { r.changed == false && !reportsEffect && r.opened == null },
            // One that opened on the user's home screen and was moved back is explained by the sentence below, and "switched away" is not said again
            r.appSwitched?.takeIf { r.opened == null }?.let { switchHint(it, r.switchedByTarget) },
            HINT_NOT_SETTLED.takeIf { r.settled == false },
            r.coveredBy?.let { Feedback.format("covered_by", "pkg" to it) },
            r.opened?.let { openedHint(it) },
            // The system asked on the user's screen, left for the user to choose: do not say how to choose
            r.chooser?.takeIf { r.opened?.picker != true }?.let { Feedback.format("launch.chooser", "pkg" to it.packageName) },
            // When the other copy was what was wanted, there is no need to remind about it when it opens; if what opened is not the one wanted, say so honestly
            (r.opened?.inProfile ?: r.inProfile)?.takeIf { it == OpenedElsewhere.OTHER_PROFILE && r.requestedUser == null }?.let { Feedback["profile.other"] },
            r.requestedUser?.takeIf { r.profileUser != null && r.profileUser != it }?.let { wanted ->
                if (r.inProfile == OpenedElsewhere.MAIN_PROFILE) Feedback["profile.main_not_requested"]
                else Feedback.format("profile.copy_not_requested", "user" to "${r.profileUser}", "wanted" to "$wanted")
            },
            r.hint,
        )
        ToolExecution(okObj {
            r.changed?.let { put("changed", it) }
            r.appSwitched?.let { put("app_switched", it) }
            if (r.appSwitched != null && r.switchedByTarget) put("opened_by_target", true)
            if (r.relocated) put("relocated", true)
            r.relocatedTo?.takeIf { r.relocated }?.let { put("relocatedTo", it) }
            if (r.settled == false) put("settled", false)
            r.coveredBy?.let { put("coveredBy", it) }
            r.chooser?.let { put("chooser", it.toJson()) }
            r.opened?.let { put("opened", it.toJson()) }
            r.inProfile?.let { put("inProfile", it) }
            r.profileUser?.let { put("profileUser", it) }
            r.requestedUser?.let { wanted -> r.profileUser?.let { put("requestedCopy", it == wanted) } }
            if (hints.isNotEmpty()) put("hint", hints.joinToString(" "))
        }, changed = r.changed)
    }
    is ActionResult.Failed ->
        if (r.reason == "ref_expired") refExpired(Feedback["ref_expired"], "element_lost")
        else {
            val code = r.reason.takeIf { Regex("^[a-z][a-z0-9_]*$").matches(it) } ?: "action_failed"
            val message = FAILURE_MESSAGES[code] ?: Feedback.format("action_failed", "reason" to r.reason)
            fail(code, r.hint?.let { "$message $it" } ?: message)
        }
}

/**
 * The sentence for the model when an action made an app open on the user's home screen: if it was moved back, say to continue on Aira's screen and not tap again; if the system is asking which one to open on the user's screen,
 * say it is left for the user to choose, do not tap again nor choose for the user, and the next action will wait until the user has chosen; if the user closed that question, or the user finished handling it personally, say so honestly;
 * a dialog that needs the user's own hands (login check and the like) stays on the user's screen, saying not to move it back and to ask the user to tap there; if it stayed on the user's screen untouched (the user is using it),
 * say not to come back and ask the user to handle it.
 */
internal fun openedHint(o: OpenedElsewhere): String {
    val app = o.app ?: o.packageName
    return when {
        o.closed -> Feedback["spill.picker_closed"]
        o.byUser -> Feedback.format("spill.user_done", "app" to app)
        o.picker && o.onUserScreen -> Feedback.format("spill.user_picking", "app" to app)
        o.needsUser && o.onUserScreen -> Feedback.format("spill.user_popup", "app" to app)
        o.onUserScreen -> Feedback.format("spill.in_use", "app" to app)
        else -> Feedback.format("spill.pulled_back", "app" to app)
    }
}

/**
 * With stable refs on, translate the model ref into the port ref before handing it to [act]: a retired ref returns ref_expired and nothing is executed;
 * a ref from an older screen that is still in the latest screen is executed as usual and marked relocated. The port ref is also recorded in the run log.
 */
internal suspend fun ToolContext.withPortRef(ref: Pair<String, String>?, act: suspend (Pair<String, String>?) -> ToolExecution): ToolExecution {
    val st = session.stabilizer
    if (st == null || ref == null) return act(ref)
    val r = when (val resolved = st.resolve(ref.first, ref.second)) {
        is Resolved.Current -> resolved
        is Resolved.Stale -> return refExpired(Feedback["ref_expired"], resolved.cause.wire)
    }
    val e = act(r.portRef to r.portSnapshotId)
    val content = if (r.relocated && e.content["ok"] == JsonPrimitive(true)) JsonObject(e.content + ("relocated" to JsonPrimitive(true))) else e.content
    return ToolExecution(content, changed = e.changed, outcome = e.outcome, frame = e.frame, images = e.images,
        record = JsonObject(e.record + buildJsonObject { put("portRef", r.portRef); put("portSnapshotId", r.portSnapshotId) }))
}

/** The screen used for coordinate conversion: the latest read, and if there has been none, read once. */
internal suspend fun ToolContext.lastOrSnapshot(): ScreenSnapshot = session.lastSnapshot ?: session.snapshot()

/** The app of a confirmation declaration is checked in the form of the current screen (a package name on the phone, a site host name on the web). */
internal fun ToolContext.confirmTarget(app: String): String = surface.declaredTarget(app)

package com.ganguydhrubo.aira.core.tool

import kotlinx.serialization.json.JsonObject

/**
 * What the layer shared by capabilities with a UI (phone, web) does before and after each call: which screen is being operated, a look before and after the action to report the actual effect, attaching the UI after the action,
 * waiting for the UI to settle, and how it looks now. The dispatcher uses it only through this interface and knows nothing of UI state such as screen reads, elements and ids; the concrete implementation is given by the assembly layer at the start.
 * A screen is referred to by its capability id.
 */
internal interface SurfaceLayer {
    /** The screen being operated now; when no call is in progress it is the last screen operated successfully, and at task start the first one. */
    val current: String

    /** A call begins, acting on the screen [id]; if it is not a screen or not given, the current screen carries on. */
    fun enter(id: String?)

    /** That call ends; when [succeeded] its screen becomes the most recently operated screen. */
    fun leave(succeeded: Boolean)

    /** Which screen this tool acts on; null if it is not a screen tool. */
    fun surfaceOf(tool: AgentTool?): String?

    /** The result given to the model when a tool for this screen is operated with another screen's id (not executed); null if the screen cannot be recognised or it was not misused. */
    fun misaimed(tool: AgentTool, args: JsonObject, tools: ToolIndex): ToolExecution?

    /** This call is not on the UI (or did not reach [around]): the action target left by the last one is not kept. */
    fun skip()

    /**
     * Wraps one tool execution: UI preparation before, and [body] gets whether "the UI side reports the actual effect this time", then UI wrap-up after
     * (attach the UI difference by [inlineScreen], attach the picture, report the effect, clear points obtained by sight).
     */
    suspend fun around(tool: AgentTool, args: JsonObject, inlineScreen: Boolean, body: suspend (reportsEffect: Boolean) -> ToolExecution): ToolExecution

    /** When on, fetch the target element and anchors before a write action executes (set by the loop when the replay switch is on). */
    var captureTargets: Boolean

    /** For the run record: the port id that the model id corresponds to now; empty if none. */
    fun portRecord(tool: AgentTool?, args: JsonObject): JsonObject

    /** Which reads the model can still see now (by id). */
    fun setVisible(ids: Set<String>)

    /** Wait for the most recently operated screen to settle, at most [timeoutMs]; returns as usual even when the state cannot be read. */
    suspend fun settle(timeoutMs: Long)

    /** The text the most recently operated screen shows now (one entry per element, no ids registered); empty if it cannot be read. */
    suspend fun visibleText(): List<String>

    /**
     * Wait on the most recently operated screen until [until] holds, or an unexpected event is seen, the time limit is reached, or [interrupted] is true (the user interjected), and then stop waiting;
     * time is counted by [clock]. Screen reads register no ids.
     */
    suspend fun waitUntil(until: Until, clock: () -> Long, interrupted: () -> Boolean): UntilOutcome

    /** One frame of the most recently operated screen now and its picture id; null if protected or it cannot be captured. */
    suspend fun imageNow(): Pair<ByteArray, Int>?

    /** How it looks now (content and picture at the same moment); null when nothing is open. The observation is not yet recorded into the ledger. */
    suspend fun viewNow(): ToolDispatcher.Glance?

    /** The version of that place now (mobile or desktop version of a web page); null if none or unreadable. */
    suspend fun mode(): String?
}

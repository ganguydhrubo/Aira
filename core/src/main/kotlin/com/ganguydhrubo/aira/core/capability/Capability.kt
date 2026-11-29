package com.ganguydhrubo.aira.core.capability

import com.ganguydhrubo.aira.core.screen.uistate.ScreenFamily
import com.ganguydhrubo.aira.core.screen.uistate.Surface
import com.ganguydhrubo.aira.core.safety.guard.OffScreenGuard
import com.ganguydhrubo.aira.core.learn.knowledge.BundledScripts
import com.ganguydhrubo.aira.core.screen.observation.Look
import com.ganguydhrubo.aira.core.tool.AgentTool
import com.ganguydhrubo.aira.core.tool.ToolContext
import com.ganguydhrubo.aira.core.tool.ToolExecution
import com.ganguydhrubo.aira.core.tool.Verb
import kotlinx.serialization.json.JsonObject

/** Whether a capability can be used right now. */
sealed interface CapabilityStatus {
    data object Available : CapabilityStatus
    /** Usable, but something is still missing (the runtime is being prepared, or part of the functions are absent). */
    data class Degraded(val reason: String) : CapabilityStatus
    data class Unavailable(val reason: String) : CapabilityStatus
}

/**
 * What each group of paragraphs can see when the system prompt is assembled: the tool names and switches this task sends to the model;
 * [screens] is how many kinds of screens there are among the tools this task sends to the model (phone, web...; a folded one that has given only an entry also counts).
 */
class PromptEnv(
    val offered: Set<String>, val inlineScreen: Boolean, val screens: Int = 1,
    /** The capabilities that are expanded (including those that are never folded); null means all are treated as expanded. A folded capability does not give its own paragraphs. */
    val open: Set<String>? = null,
    /** The screens among [screens] that are expanded. */
    val openScreens: Int = screens,
) {
    /** Capability [id] is expanded (or never folded). */
    fun isOpen(id: String): Boolean = open == null || id in open

    /**
     * A line in a paragraph that holds only when certain tools are offered, with `<!-- needs: tool_name, ... -->` at the start of the line: the line is kept (with the marker removed) only if all those tools are in this task's tool list,
     * otherwise the whole line is dropped. A line without a marker is kept as is.
     */
    fun gate(text: String): String = text.lines().mapNotNull { line ->
        val m = NEEDS.find(line) ?: return@mapNotNull line
        val tools = m.groupValues[2].split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (tools.all { it in offered }) m.groupValues[1] + m.groupValues[3] else null
    }.joinToString("\n")

    private companion object {
        val NEEDS = Regex("^(\\s*)<!-- needs: ([a-z0-9_, ]+) -->\\s?(.*)$")
    }
}

/** A group of paragraphs in the system prompt; each capability gives one group, and the core has its own too. */
internal fun interface PromptSections {
    fun sections(env: PromptEnv): List<String>
}

/**
 * A kind of capability (phone, web, sandbox...): its own tools, paragraphs in the system prompt, screens and guards.
 * The core knows capabilities only through this interface; one instance per task, with the ports given at construction.
 */
internal interface Capability : PromptSections {
    val id: String

    fun status(): CapabilityStatus

    /** This group of tools is expanded only when used (see [com.ganguydhrubo.aira.core.tool.ToolGroups]): at the start there is only the entry tool; those never folded are always all there. */
    val folds: Boolean get() = false

    /** When port availability changes with external choices, the catalogue and execution re-check each time; ordinary capabilities still freeze the catalogue at the start. */
    val dynamicAvailability: Boolean get() = false

    /** Expand this group at the start according to this time's words ([task]) (when it will certainly be used); not expanded by default. */
    fun preload(task: String): Boolean = false

    /** The text the user typed themselves, after removing from the user's sentence ([text]) the notes about this capability (such as the page description of the browser page); returned as is if there are no such notes. */
    fun userWords(text: String): String = text

    /** All the tools this capability may provide; whether this task can use them is decided by each tool from its context. */
    fun tools(): List<AgentTool>

    /** A capability with a screen gives the shape of its set of screen tools (also given when no port is connected). */
    val family: ScreenFamily? get() = null

    /** The screen with a port connected; null if none. This capability's set of screen tools acts only on it. */
    val surface: Surface? get() = null

    /** Given when skill scripts can run. */
    val scripts: BundledScripts? get() = null

    /** This task starts: put the ports and state the tools need into the tool context. */
    fun onTaskStart(ctx: ToolContext) {}

    /** The user answered during the task (answered a follow-up question, handed back a takeover). */
    fun onUserAnswered(ctx: ToolContext) {}

    /**
     * An outward action (send, submit, see [com.ganguydhrubo.aira.core.action.OutwardPacing]) is about to be done on this capability's screen; [site] is the site or App it is in.
     * It is always followed by [onOutwardEnd] when done ([done]: it succeeded).
     */
    fun onOutwardStart(ctx: ToolContext, site: String) {}

    fun onOutwardEnd(ctx: ToolContext, site: String, done: Boolean) {}

    /**
     * An action that changes the screen ([verb]) is about to be done on this capability's screen: pause a while first at this capability's pace (see [com.ganguydhrubo.aira.core.action.ActionExecutor],
     * a single step and every step in a batch go through here). [outward]: this step is an outward action (send, submit). By default no pause.
     */
    suspend fun beforeWrite(ctx: ToolContext, verb: Verb?, outward: Boolean): Paced = Paced.NONE

    /** That action is done ([result] is its result); not called for one that stopped at [beforeWrite] and was not done. */
    fun afterWrite(ctx: ToolContext, verb: Verb?, result: JsonObject) {}

    /** The guard for tools that do not move the screen, one per task; null if none. */
    fun guard(): OffScreenGuard? = null

    /**
     * Take another look at how this capability looks right now before verification (without changing anything the model holds); with [withImage], together with one frame of picture. Null if there is nothing to look at.
     */
    suspend fun freshLook(ctx: ToolContext, withImage: Boolean): Look? = null
}

/**
 * The result of pausing at the capability's pace before an action that changes the screen: it paused [waitMs] (counted into the wait of this call), and during the pause scrolled gently [idleScrolls] times (only goes into the run record);
 * when [stop] is not null this action is not done, and it is the result of this call (the screen limit was reached, or the user cut in during the pause).
 */
internal class Paced(val waitMs: Long = 0, val idleScrolls: Int = 0, val stop: ToolExecution? = null) {
    companion object {
        val NONE = Paced()
    }
}

/** The key of what a capability puts into the tool context; the core does not know what is inside. */
class CapabilityKey<T : Any>(val name: String)

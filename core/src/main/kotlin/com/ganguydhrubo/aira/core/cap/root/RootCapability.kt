package com.ganguydhrubo.aira.core.cap.root

import com.ganguydhrubo.aira.core.capability.Capability
import com.ganguydhrubo.aira.core.capability.CapabilityKey
import com.ganguydhrubo.aira.core.capability.CapabilityStatus
import com.ganguydhrubo.aira.core.capability.PromptEnv
import com.ganguydhrubo.aira.core.prompt.Prompts
import com.ganguydhrubo.aira.core.tool.AgentTool
import com.ganguydhrubo.aira.core.tool.ToolContext

internal const val ROOT = "root"

/** The port that runs commands as root: given by the app on a rooted phone when the user turned on "Allow Aira to run root commands", otherwise not given (and the tool is then not registered). */
interface RootPort {
    /** Runs [command] as root, at most [timeoutMs]. It blocks, and the implementation switches to an IO thread itself. */
    suspend fun run(command: String, timeoutMs: Long): RootRun
}

/** The outcome of one root command. */
sealed interface RootRun {
    /**
     * It ran. [stdout] and [stderr] keep at most 1 MB each, the rest is dropped and counted in [droppedBytes]; [timedOut]: ended at the time limit.
     */
    data class Done(
        val exitCode: Int, val timedOut: Boolean, val stdout: String, val stderr: String, val droppedBytes: Long, val durationMs: Long,
    ) : RootRun

    /** su refused (the user withdrew the authorisation in the root manager). */
    data object Denied : RootRun

    /** su did not answer. */
    data object NoAnswer : RootRun

    /** su can no longer be found on the phone. */
    data object Unavailable : RootRun
}

/**
 * Root command: one tool [RootRunCommand]. Installed only when the user turned it on and the app gave a port; does not move the screen, and is not collapsed (there is only one tool).
 * Commands that change things ask the user first when asking (the tool declares it by parameters, see [RootRunCommand.approvalRisk]).
 */
internal class RootCapability(val port: RootPort) : Capability {
    override val id = ROOT

    override fun status(): CapabilityStatus = CapabilityStatus.Available

    override fun tools(): List<AgentTool> = RootGroup.tools

    override fun sections(env: PromptEnv): List<String> =
        if (RootGroup.tools.any { it.name in env.offered }) listOf(env.gate(Prompts.capability(ROOT))) else emptyList()

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
    }

    companion object {
        val KEY = CapabilityKey<RootCapability>(ROOT)
    }
}

internal val ToolContext.rootPort: RootPort? get() = this[RootCapability.KEY]?.port

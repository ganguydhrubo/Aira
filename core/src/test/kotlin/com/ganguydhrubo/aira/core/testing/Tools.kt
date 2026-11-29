package com.ganguydhrubo.aira.core.testing

import com.ganguydhrubo.aira.core.assembly.knownTools
import com.ganguydhrubo.aira.core.assembly.recordedTools
import com.ganguydhrubo.aira.core.cap.sandbox.SANDBOX
import com.ganguydhrubo.aira.core.cap.web.WEB
import com.ganguydhrubo.aira.core.tool.ToolIndex
import com.ganguydhrubo.aira.core.tool.Verb

/** For tests: the declarations of all of Aira's tools. */
internal val TOOLS: ToolIndex get() = knownTools()

/** For tests: the declaration of the tool that reads run records (the old names from before the rename are also recognised). */
internal val RECORDED_TOOLS: ToolIndex get() = recordedTools()

/** For tests: look up the action a tool does by tool name. */
internal fun verb(name: String): Verb? = TOOLS.verb(name)

/** For tests: the tool names that can go into do_steps, in the order in the definitions. */
internal val BATCHABLE: List<String> get() = TOOLS.names.filter { TOOLS[it]!!.batchable }

/** For tests: the tool group names of the web and sandbox. */
internal val WEB_TOOLS: Set<String> get() = TOOLS.names.filter { TOOLS[it]!!.capability == WEB }.toSet()
internal val SANDBOX_TOOLS: Set<String> get() = TOOLS.names.filter { TOOLS[it]!!.capability == SANDBOX }.toSet()

internal const val WEB_SCRIPT_TOOL = "web_script"
internal const val INTERACT_TOOL = "web_interact"

/** For tests: a reply with no calls is the final answer handed to the user. */
internal fun answerReply(text: String) =
    com.ganguydhrubo.aira.core.model.ModelReply(listOf(com.ganguydhrubo.aira.core.model.Part.Text(text)), com.ganguydhrubo.aira.core.model.StopReason.EndTurn, null)

/** For tests: the task succeeded, the answer handed in is [answer], and no problem was found by the checks (verified, or nothing could be checked; sources are tested separately). */
internal fun assertAnswered(answer: String, end: com.ganguydhrubo.aira.core.agent.TaskState) {
    val s = end as? com.ganguydhrubo.aira.core.agent.TaskState.Succeeded ?: throw AssertionError("not succeeded: $end")
    org.junit.Assert.assertEquals(answer, s.answer)
    org.junit.Assert.assertTrue("$end", !s.doubtful && s.unconfirmed.isEmpty())
}

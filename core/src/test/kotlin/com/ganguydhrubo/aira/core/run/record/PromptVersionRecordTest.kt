package com.ganguydhrubo.aira.core.run.record

import com.ganguydhrubo.aira.core.agent.AgentLoop
import com.ganguydhrubo.aira.core.agent.SystemPrompt
import com.ganguydhrubo.aira.core.prompt.PromptVersion
import com.ganguydhrubo.aira.core.testing.fakeModel
import com.ganguydhrubo.aira.core.tool.FakeScreen
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import com.ganguydhrubo.aira.core.cap.web.FakeWebPort
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import com.ganguydhrubo.aira.core.assembly.toolDispatcher

/**
 * The run record stores the version of this task's prompt: a digest of the system prompt plus tool definitions sent to the model when all groups are expanded,
 * independent of which groups were actually expanded this time (with only the phone, what is seen after expanding the phone group is that).
 */
class PromptVersionRecordTest {
    private suspend fun run(tools: ToolDispatcher): Pair<String, String> {
        val events = mutableListOf<RunEvent>()
        val m = fakeModel("main") { call("phone_observe"); answer("done") }
        AgentLoop(m, tools, SystemPrompt.identity(), sink = object : RunSink {
            override fun event(e: RunEvent) { events += e }
        }).run("t")
        val r = m.requests.last()
        return events.filterIsInstance<RunEvent.PromptVersion>().single().hash to PromptVersion.of(r.system, r.tools)
    }

    @Test fun recordsHashOfWhatTheModelSaw() = runTest {
        val (phone, expected) = run(toolDispatcher(FakeScreen()))
        assertEquals(expected, phone)
        val (web, _) = run(toolDispatcher(FakeScreen(), web = FakeWebPort()))
        assertNotEquals(phone, web)
    }
}

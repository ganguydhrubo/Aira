package com.ganguydhrubo.aira.core.model.usage

import com.ganguydhrubo.aira.core.model.Author
import com.ganguydhrubo.aira.core.model.BearerToken
import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelError
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.ResponsesModel
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.model.Usage
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The proactive features' request-count limit is counted by HTTP requests actually sent. The adapter sends again by itself within one call (here a service that does not recognise the include parameter:
 * the first request gets 400, and the parameter is removed and another is sent); these are recorded in the ledger only after the call ends - before sending again they must be added and the limit checked once more.
 */
class ProactiveRetryBudgetTest {
    private val limit = ProactiveBudget.DEFAULT_DAILY_LIMIT
    private val cap = ProactiveBudget.callLimit(limit)
    private val ok = "data: " + """{"type":"response.output_text.delta","delta":"ok"}""" + "\n\n" +
        "data: " + """{"type":"response.completed","response":{"status":"completed","usage":{"input_tokens":1,"output_tokens":1}}}""" + "\n\n"
    private val rejectsInclude = """{"error":{"param":"include","message":"reasoning.encrypted_content unsupported"}}"""

    private class Run(val server: MockWebServer, var calls: Long, limit: Long) {
        var checks = 0
        var retryChecks = 0
        private val sink = object : UsageSink {
            override fun record(source: UsageSource, usage: Usage?) = Unit
            override fun record(source: UsageSource, usage: Usage?, httpAttempts: Int) { calls += httpAttempts }
        }
        val model = ResponsesModel(
            server.url("/v1").toString().trimEnd('/'), BearerToken.fixed("local-test-key"), "test-model",
            Capabilities(toolCalls = true, vision = false, contextTokens = 32_000, reasoning = false), OkHttpClient(),
        ).metered(
            UsageSource("p", "local test", "test-model", UsagePurpose.Proactive), sink,
            beforeCall = { checks++; ProactiveBudget.check(0, limit, calls) },
            beforeRetry = { _, started -> retryChecks++; ProactiveBudget.check(0, limit, calls + started) },
        )
        suspend fun ask() = model.complete("s", listOf(Message(Role.User, listOf(Part.Text("hi")), Author.Aira)), emptyList())
    }

    // Only the last bit of quota is left: the first request went out, and the service does not recognise the parameter so another would be sent - it is not sent, and the count stops at the limit
    @Test fun aRetryInsideOneCallDoesNotGoPastTheLastRemainingRequest() = runTest {
        val server = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse().setResponseCode(400).setBody(rejectsInclude))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(ok))
            val run = Run(server, cap - 1, limit)
            try {
                run.ask()
                fail("should have stopped at the cap")
            } catch (e: ModelError.ProactiveBudgetExceeded) {
                assertTrue(e.byCalls)
            }
            assertEquals(1, server.requestCount)
            assertEquals("the one that was sent is recorded as it is", cap, run.calls)
            assertEquals(1, run.checks)
            assertEquals(1, run.retryChecks)
        } finally {
            server.shutdown()
        }
    }

    // When the quota is enough it is resent as usual, and both requests are recorded
    @Test fun aRetryStillGoesOutWhileThereIsRoom() = runTest {
        val server = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse().setResponseCode(400).setBody(rejectsInclude))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(ok))
            val run = Run(server, cap - 2, limit)
            run.ask()
            assertEquals(2, server.requestCount)
            assertEquals(cap, run.calls)
            assertEquals(1, run.retryChecks)
        } finally {
            server.shutdown()
        }
    }
}

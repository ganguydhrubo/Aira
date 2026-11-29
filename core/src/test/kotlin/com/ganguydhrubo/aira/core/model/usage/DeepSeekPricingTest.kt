package com.ganguydhrubo.aira.core.model.usage

import com.ganguydhrubo.aira.core.model.Usage
import com.ganguydhrubo.aira.core.run.record.ConversationTokens
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.run.record.RunMetrics
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class DeepSeekPricingTest {
    @Test fun calculatesCachePricesAndOnlyShowsARangeInPossiblePeakWindows() {
        val usage = Usage(1_000_000, 1_000_000, 500_000)
        val cost = DeepSeekRunCost()
        // Beijing time Monday 09:00, 12:00 and Sunday 09:00: only the first entry falls in a possible peak window.
        cost.add("deepseek-flash", Instant.parse("2026-11-02T01:00:00Z"), usage, 1)
        cost.add("deepseek-flash", Instant.parse("2026-11-02T04:00:00Z"), usage, 1)
        cost.add("deepseek-v4-flash", Instant.parse("2026-11-01T01:00:00Z"), usage, 1)
        assertEquals(DeepSeekCost("12", "16"), cost.estimate(checkNotNull(DeepSeekPriceTable.parse(markdown))))
    }

    @Test fun marksUnpricedRequestsAndMissingUsageWithoutCountingThemAsFree() {
        val table = checkNotNull(DeepSeekPriceTable.parse(markdown))
        val cost = DeepSeekRunCost()
        cost.add(null, time, Usage(100, 100), 1)
        assertNull(cost.estimate(table))
        cost.add("deepseek-unknown", time, Usage(100, 100), 1)
        assertEquals(DeepSeekCost(partial = true), cost.estimate(table))
        cost.add("deepseek-flash", time, Usage(1_000_000, 1_000_000, 500_000), 2)
        cost.add("deepseek-flash", time, null, 1)
        assertEquals(DeepSeekCost("4", "4", partial = true), cost.estimate(table))
        assertEquals(DeepSeekCost(partial = true), cost.estimate(null))
    }

    @Test fun failsClosedOnChangedTableOrTariffPolicyAndRejectsRelays() {
        assertNull(DeepSeekPriceTable.parse(markdown.replace("14:00", "15:00")))
        assertNull(DeepSeekPriceTable.parse(markdown.replace("0.20\u5143", "USD 0.20")))
        assertNull(DeepSeekPriceTable.parse(markdown.lineSequence().filterNot { "\u7A7A\u95F2\u65F6\u6BB5 | 3\u5143" in it }.joinToString("\n")))
        assertTrue(DeepSeekPriceTable.isOfficialEndpoint("https://api.deepseek.com/v1/"))
        assertFalse(DeepSeekPriceTable.isOfficialEndpoint("https://api.deepseek.com.example.test/v1"))
        assertFalse(DeepSeekPriceTable.isOfficialEndpoint("https://api.deepseek.com/v1?proxy=1"))
    }

    @Test fun cachesVerifiedPricesAndSendsNoAuthorization() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody(markdown))
            server.enqueue(MockResponse().setBody("<html>temporarily unavailable</html>"))
            server.enqueue(MockResponse().setResponseCode(503))
            var now = time
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
            }.build()
            val cache = DeepSeekPriceCache(http) { now }
            val first = checkNotNull(cache.prices())
            val request = server.takeRequest()
            assertEquals("/zh-cn/quick_start/pricing.md", request.path)
            assertNull(request.getHeader("Authorization"))
            assertEquals(first, cache.prices())
            now = time.plusSeconds(3_601)
            assertEquals(first, cache.prices())
            assertEquals(first, cache.prices())
            assertEquals(2, server.requestCount)
            now = time.plusSeconds(86_400)
            assertNull(cache.prices())
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun preservesOptionalCostInRunRecordsAndAlignsTheDisplayedTokens() {
        val tally = RunUsageTally()
        tally.add(Usage(10, 5), 1)
        tally.add(Usage(4, 2), 1)
        val cost = DeepSeekCost("0.1", "0.2")
        val event = tally.event(10, cost)
        val decoded = RunEvent.decode(RunEvent.encode(event)) as RunEvent.ModelCalls
        assertEquals(cost, decoded.deepSeekCost)
        val metrics = checkNotNull(RunMetrics.of(listOf(
            RunEvent.TaskStarted(0, "check weather", "deepseek-flash"),
            RunEvent.ModelReply(5, 1, "", null, null, 10, 5, 0, 4),
            decoded,
        )))
        assertEquals(cost, metrics.deepSeekCost)
        assertEquals(15L, ConversationTokens.turn(metrics))
        assertEquals(21L, ConversationTokens.turn(metrics, includeSideCalls = true))
        assertNull((RunEvent.decode(RunEvent.encode(tally.event(10))) as RunEvent.ModelCalls).deepSeekCost)
    }

    private val time = Instant.parse("2026-11-01T01:00:00Z")
    private val markdown = listOf(
        "| \u6A21\u578B | \u6A21\u578B | \u6A21\u578B | deepseek-flash(1) | deepseek-v4-pro |",
        "| --- | --- | --- | --- | --- |",
        "| \u4EF7\u683C(2) | \u767E\u4E07tokens\u8F93\u5165 / \uFF08\u7F13\u5B58\u547D\u4E2D\uFF09 | \u7A7A\u95F2\u65F6\u6BB5 | 0.20\u5143 | 0.80\u5143 |",
        "| \u4EF7\u683C(2) | \u767E\u4E07tokens\u8F93\u5165 / \uFF08\u7F13\u5B58\u547D\u4E2D\uFF09 | \u9AD8\u5CF0\u65F6\u6BB5 | 0.40\u5143 | 1.60\u5143 |",
        "| \u4EF7\u683C(2) | \u767E\u4E07tokens\u8F93\u5165 / \uFF08\u7F13\u5B58\u672A\u547D\u4E2D\uFF09 | \u7A7A\u95F2\u65F6\u6BB5 | 1.80\u5143 | 3\u5143 |",
        "| \u4EF7\u683C(2) | \u767E\u4E07tokens\u8F93\u5165 / \uFF08\u7F13\u5B58\u672A\u547D\u4E2D\uFF09 | \u9AD8\u5CF0\u65F6\u6BB5 | 3.60\u5143 | 6\u5143 |",
        "| \u4EF7\u683C(2) | \u767E\u4E07tokens\u8F93\u51FA | \u7A7A\u95F2\u65F6\u6BB5 | 3\u5143 | 8\u5143 |",
        "| \u4EF7\u683C(2) | \u767E\u4E07tokens\u8F93\u51FA | \u9AD8\u5CF0\u65F6\u6BB5 | 6\u5143 | 16\u5143 |",
        "",
        "(1) \u65E7\u540D `deepseek-v4-flash` \u6309 Flash \u4EF7\u683C\u8BA1\u8D39\u3002",
        "(2) \u5317\u4EAC\u65F6\u95F4\u5468\u4E00\u81F3\u5468\u4E94\uFF08\u4E0D\u542B\u4E2D\u56FD\u6CD5\u5B9A\u8282\u5047\u65E5\uFF099:00 - 12:00\u300114:00 - 18:00 \u4E3A\u9AD8\u5CF0\u65F6\u6BB5\u3002",
    ).joinToString("\n")
}

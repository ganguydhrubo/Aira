package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeStore
import com.ganguydhrubo.aira.core.model.ToolSpec
import com.ganguydhrubo.aira.core.testing.FakeRequest
import com.ganguydhrubo.aira.core.testing.Screen
import com.ganguydhrubo.aira.core.testing.ScriptedScreen
import com.ganguydhrubo.aira.core.testing.button
import com.ganguydhrubo.aira.core.testing.fakeModel
import com.ganguydhrubo.aira.core.testing.label
import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Cost breakdown: run the real AgentLoop to get the exact token structure of each round, then apply a cache model to estimate where the "money" goes.
 * Basis: overhead = system prompt + tool definitions (resent each round, cacheable); history = message text (cacheable);
 * image = one ~1280px JPEG per screen look (983 tokens). The fake model has no vision, so screenshots are estimated at 983 each, landing in the next round after the observation result enters.
 * Cache model (Anthropic style): hitting the prefix x0.1, newly written x1.25.
 * How to run: ./gradlew :core:test --tests '*CostBreakdownTest' --info
 */
class CostBreakdownTest {

    private fun overheadTokens(system: String, tools: List<ToolSpec>): Int =
        TokenEstimate.of(system) + tools.sumOf { TokenEstimate.of(it.name + it.description + it.parametersJsonSchema) }

    private fun historyTokens(req: FakeRequest): Int = TokenEstimate.of(req.messages)

    /** A phone task of "look at the screen -> tap -> look at the screen ...": cycles taps, cycles+1 screen looks, 2+2*cycles rounds. */
    private suspend fun phoneScenario(name: String, cycles: Int): List<FakeRequest> {
        val screens = (0..cycles).map { i ->
            Screen("com.android.settings", listOf(
                label("@e1", "Title of page ${i + 1}", 120),
                button("@e2", "Next page button $i", 420),
                label("@e3", "Some body text on this page ${i}", 280),
            ))
        }
        val main = fakeModel(name) {
            reply { thinking("Look at the current screen first"); text("Look at the current screen"); call("phone_observe") }
            repeat(cycles) { i ->
                call("phone_tap", "ref" to "@e2", "snapshotId" to "s${i + 1}")
                call("phone_observe")
            }
            answer("Done, looked at ${cycles + 1} pages in total.")
        }
        val catalog by lazy { GuideCatalog.loadBundled() }
        val bundled by lazy { KnowledgeStore(KnowledgeStore.loadBundled()) }
        val loop = AgentLoop(
            main, toolDispatcher(ScriptedScreen(screens), skills = catalog), SystemPrompt.identity(),
            maxSteps = 300, knowledge = bundled, skills = catalog,
        )
        loop.run("Complete this multi-step phone task")
        return main.requests
    }

    @Test fun costAcrossScenarios() = runTest {
        val imgPerObserve = 983
        val scenarios = listOf(
            "Simple (3 screen reads)" to 2,
            "Medium (8 screen reads)" to 7,
            "Long task (16 screen reads)" to 15,
        )

        val sb = StringBuilder()
        sb.append("=== Cost breakdown (token structure of the real AgentLoop + estimated cache cost) ===\n\n")
        sb.append("Cache model: Anthropic style -- hitting the prefix x0.1, newly written x1.25; an image is new content (x1.25 the first time, x0.1 when re-read with the history).\n\n")

        for ((name, cycles) in scenarios) {
            val requests = phoneScenario(name, cycles)
            val turns = requests.size
            val observes = cycles + 1

            var prevOverhead = 0
            var prevHistory = 0
            var totalOverhead = 0
            var totalHistory = 0
            var cachedCost = 0.0
            var writtenCost = 0.0

            requests.forEachIndexed { i, req ->
                val overhead = overheadTokens(req.system, req.tools)
                val hist = historyTokens(req)
                val newImg = if (i % 2 == 1) imgPerObserve else 0 // The screenshot of an observation result enters history in the next round
                totalOverhead += overhead
                totalHistory += hist
                val overheadChanged = overhead != prevOverhead
                val cached = (if (overheadChanged) 0 else overhead) + prevHistory + (i / 2) * imgPerObserve
                val written = (if (overheadChanged) overhead else 0) + (hist - prevHistory).coerceAtLeast(0) + newImg
                cachedCost += 0.1 * cached
                writtenCost += 1.25 * written
                prevOverhead = overhead
                prevHistory = hist
            }
            val imageTokens = observes * imgPerObserve
            val totalTokens = totalOverhead + totalHistory + imageTokens
            val estCost = cachedCost + writtenCost

            sb.append("■ $name  —  $turns rounds / $observes screen reads\n")
            sb.append("   token breakdown: fixed overhead (system+tools) %8d  (%.0f%%)\n".format(totalOverhead, totalOverhead * 100.0 / totalTokens))
            sb.append("                    history text               %8d  (%.0f%%)\n".format(totalHistory, totalHistory * 100.0 / totalTokens))
            sb.append("                    images                     %8d  (%.0f%%)\n".format(imageTokens, imageTokens * 100.0 / totalTokens))
            sb.append("                    total                      %8d token\n".format(totalTokens))
            sb.append("   Estimated cost (with cache): ~%.0f billing units  (no cache %.0f, cache saves %.0f%%)\n".format(
                estCost, totalTokens * 1.0, (1 - estCost / totalTokens) * 100))
            sb.append("   Of which: cache read ~%.0f (%.0f%%), new write ~%.0f (%.0f%%)\n\n".format(
                cachedCost, cachedCost * 100.0 / estCost, writtenCost, writtenCost * 100.0 / estCost))
        }
        println(sb)
    }
}

package com.ganguydhrubo.aira.core.learn.replay

import com.ganguydhrubo.aira.core.agent.FakeModel
import com.ganguydhrubo.aira.core.model.decision.DecisionModel
import com.ganguydhrubo.aira.core.model.decision.DecisionChoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class MemRoutes(vararg r: Route) : RouteStore {
    val m = linkedMapOf<String, Route>().apply { r.forEach { put(it.id, it) } }
    override fun all() = m.values.toList()
    override fun put(r: Route) { m[r.id] = r }
    override fun remove(id: String) { m.remove(id) }
    override fun clear() = m.clear()
    override fun count() = m.size
}

class RouteMatcherTest {
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private val memo = Route("m", "In Notes, write {1}", 1, listOf("com.notes"), emptyMap(), emptyList(), lastUsedMs = 0)
    private val goal = "In Notes, write buy milk"

    @Test fun decisionSelectsValidatedRouteWithoutCallingTextModel() = runTest {
        val m = FakeModel()
        val selected = RouteMatcher(m, MemRoutes(memo), null, DecisionModel { _, _, options, applicable ->
            assertEquals(memo.template, options.getValue("route_0"))
            assertTrue(!applicable.isNullOrBlank())
            DecisionChoice("route_0", 0.96, 0.98)
        }).choose(goal)
        assertEquals(RouteChoice(memo, listOf("buy milk")), selected)
        assertTrue(m.requests.isEmpty())
    }

    @Test fun confidentSkipLeavesPlanningToMainModelWithoutCallingRouteFallback() = runTest {
        for (applicable in listOf(0.0, 0.99)) {
            val m = FakeModel(text("""{"route": 1, "slots": ["buy milk"]}"""))
            val decisions = mutableListOf<String>()
            val selected = RouteMatcher(m, MemRoutes(memo), null, DecisionModel { _, _, options, _ ->
                assertTrue("skip" in options)
                DecisionChoice("skip", 0.99, applicable)
            }, decisions::add).choose(goal)
            assertNull(selected)
            assertTrue(m.requests.isEmpty())
            assertEquals(listOf("skipped"), decisions)
        }
    }

    @Test fun decisionReceivesAndReturnsCompleteParameterWhitespace() = runTest {
        val content = "    indented\n"
        val route = memo.copy(template = "Write the following into Notes: {1}")
        val m = FakeModel()
        val selected = RouteMatcher(m, MemRoutes(route), null, DecisionModel { state, _, _, _ ->
            assertEquals(JsonArray(listOf(JsonPrimitive(content))), state.jsonObject.getValue("routes")
                .jsonObject.getValue("route_0").jsonObject.getValue("boundParameters"))
            DecisionChoice("route_0", 0.99, 0.99)
        }).choose("Write the following into Notes: $content")
        assertEquals(RouteChoice(route, listOf(content)), selected)
        assertTrue(m.requests.isEmpty())
    }

    @Test fun uncertainOrInapplicableDecisionFallsBackToOriginalSlotValidation() = runTest {
        for (decision in listOf(
            DecisionModel { _, _, _, _ -> DecisionChoice("skip", 0.5, 0.0) },
            DecisionModel { _, _, _, _ -> DecisionChoice("skip", Double.NaN, 0.0) },
            DecisionModel { _, _, _, _ -> DecisionChoice("route_0", 0.5, 0.99) },
            DecisionModel { _, _, _, _ -> DecisionChoice("route_0", 0.99, 0.2) },
            DecisionModel { _, _, _, _ -> DecisionChoice("route_0", 0.99) },
            DecisionModel { _, _, _, _ -> DecisionChoice("not_a_route", 1.0, 1.0) },
            DecisionModel { _, _, _, _ -> throw IllegalStateException("down") },
            DecisionModel { _, _, _, _ -> awaitCancellation() },
        )) {
            val m = FakeModel(text("""{"route": 1, "slots": ["buy milk"]}"""))
            assertEquals(RouteChoice(memo, listOf("buy milk")), RouteMatcher(m, MemRoutes(memo), null, decision).choose(goal))
            assertEquals(1, m.requests.size)
        }
    }

    @Test fun ambiguousSlotsSkipDecisionAndCancellationDoesNotStartFallback() = runTest {
        val ambiguous = memo.copy(template = "send {1} a message saying {2}", slots = 2)
        var decisions = 0
        val m = FakeModel(text("""{"route":null}"""))
        assertNull(RouteMatcher(m, MemRoutes(ambiguous), null, DecisionModel { _, _, _, _ ->
            decisions++; DecisionChoice("route_0", 1.0, 1.0)
        }).choose("send Sam a message saying Joe a message saying hello"))
        assertEquals(0, decisions)
        val untouched = FakeModel()
        try {
            RouteMatcher(untouched, MemRoutes(memo), null, DecisionModel { _, _, _, _ -> throw CancellationException("stopped") }).choose(goal)
            org.junit.Assert.fail("cancellation was swallowed")
        } catch (_: CancellationException) {
            assertTrue(untouched.requests.isEmpty())
        }
    }

    @Test fun noCandidatesNoModelCall() = runTest {
        val m = FakeModel()
        assertNull(RouteMatcher(m, MemRoutes(memo), null).choose("open the calculator and compute something"))
        assertTrue(m.requests.isEmpty())
        assertNull(RouteMatcher(m, MemRoutes(), null).choose(goal))
        assertTrue(m.requests.isEmpty())
    }

    @Test fun choosesWithSlotsFromGoal() = runTest {
        val m = FakeModel(text("""Okay {"route": 1, "slots": ["buy milk"]}"""))
        assertEquals(RouteChoice(memo, listOf("buy milk")), RouteMatcher(m, MemRoutes(memo), null).choose(goal))
        assertEquals(1, m.requests.size)
    }

    @Test fun slotNotInGoalRejected() = runTest {
        val m = FakeModel(text("""{"route": 1, "slots": ["meeting tomorrow"]}"""))
        assertNull(RouteMatcher(m, MemRoutes(memo), null).choose(goal))
    }

    @Test fun slotsMustAlignWithTemplate() = runTest {
        val msg = memo.copy(id = "c", template = "send {1} a message saying {2}", slots = 2)
        // "Sam" is only a part of "Samuel": filling it back into the template does not give the exact words
        assertNull(RouteMatcher(FakeModel(text("""{"route": 1, "slots": ["Sam", "good evening"]}""")), MemRoutes(msg), null).choose("send Samuel a message saying good evening"))
        // The exact words have an extra request that the template does not have
        assertNull(RouteMatcher(FakeModel(text("""{"route": 1, "slots": ["buy milk"]}""")), MemRoutes(memo), null).choose("In Notes, write buy milk and pin it"))
        // The slot value appears more than once in the exact words
        assertNull(RouteMatcher(FakeModel(text("""{"route": 1, "slots": ["good", "good"]}""")), MemRoutes(msg), null).choose("send good a message saying good"))
        // Only whitespace differs: counts as the same sentence
        assertEquals(RouteChoice(msg, listOf("Samuel", "good evening")),
            RouteMatcher(FakeModel(text("""{"route": 1, "slots": ["Samuel", "good evening"]}""")), MemRoutes(msg), null).choose("send Samuel  a message saying  good evening"))
    }

    @Test fun malformedJsonIsNull() = runTest {
        for (bad in listOf("no idea", """{"route": "one"}""", """{"route": 1, "slots": ["a", "b"]}""", """{"route": 7, "slots": []}""", """{"route": null}""")) {
            assertNull(bad, RouteMatcher(FakeModel(text(bad)), MemRoutes(memo), null).choose(goal))
        }
        assertNull(RouteMatcher(FakeModel(RuntimeException("down")), MemRoutes(memo), null).choose(goal))
    }

    @Test fun disabledRoutesExcluded() {
        val off = memo.copy(id = "off", disabled = true)
        assertEquals(listOf("m"), RouteMatcher(FakeModel(), MemRoutes(memo, off), null).candidates(goal).map { it.id })
        assertTrue(RouteMatcher(FakeModel(), MemRoutes(off), null).candidates(goal).isEmpty())
    }

    @Test fun candidatesRankedAndLimited() {
        val routes = (1..7).map { memo.copy(id = "r$it", template = "In Notes, write {1}" + " very".repeat(it)) }
        val got = RouteMatcher(FakeModel(), MemRoutes(*routes.toTypedArray()), null).candidates(goal)
        assertEquals(listOf("r1", "r2", "r3", "r4", "r5"), got.map { it.id })
    }
}

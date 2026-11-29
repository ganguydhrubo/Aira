package com.ganguydhrubo.aira.core.agent

import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import com.ganguydhrubo.aira.core.model.decision.DecisionModel
import com.ganguydhrubo.aira.core.model.decision.DecisionChoice
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntentGateTest {
    @Test fun confidentDecisionSkipsGenerativeJudgeAndKeepsCurrentRequestSeparate() = runTest {
        val judge = FakeModel()
        val decision = DecisionModel { state, instructions, options, applicability ->
            assertEquals("Check the order now", state.jsonObject.getValue("currentMessage").jsonPrimitive.content)
            assertTrue(state.jsonObject.getValue("recentContext").jsonPrimitive.content.contains("yesterday's order"))
            assertEquals(setOf("DISCUSS", "READ", "ACT"), options.keys)
            assertTrue(instructions.contains("hypothetical"))
            assertNull(applicability)
            DecisionChoice("READ", 0.96)
        }
        val traces = mutableListOf<String>()
        assertEquals(IntentGate.Intent.Read, IntentGate(judge, decision = decision, onDecision = traces::add)
            .assess("Check the order now", listOf(Turn("yesterday's order", "Looked at it", "succeeded"))))
        assertTrue(judge.requests.isEmpty())
        assertEquals(listOf("selected:Read"), traces)
    }

    @Test fun uncertainInvalidAndFailedDecisionsUseExistingJudge() = runTest {
        val decisions = listOf(
            DecisionModel { _, _, _, _ -> DecisionChoice("ACT", 0.6) },
            DecisionModel { _, _, _, _ -> DecisionChoice("UNKNOWN", 1.0) },
            DecisionModel { _, _, _, _ -> DecisionChoice("ACT", Double.NaN) },
            DecisionModel { _, _, _, _ -> throw IllegalStateException("unavailable") },
        )
        for (decision in decisions) {
            val judge = FakeModel(com.ganguydhrubo.aira.core.testing.answerReply("DISCUSS"))
            assertEquals(IntentGate.Intent.Discuss, IntentGate(judge, decision = decision).assess("Can you do it later", emptyList()))
            assertEquals(1, judge.requests.size)
        }
    }

    @Test fun decisionTimeoutFallsBackButCallerCancellationPropagates() = runTest {
        val judge = FakeModel(com.ganguydhrubo.aira.core.testing.answerReply("READ"))
        assertEquals(IntentGate.Intent.Read,
            IntentGate(judge, decision = DecisionModel { _, _, _, _ -> awaitCancellation() }).assess("Check it", emptyList()))
        val untouched = FakeModel()
        try {
            IntentGate(untouched, decision = DecisionModel { _, _, _, _ -> throw CancellationException("stopped") })
                .assess("Check it", emptyList())
            org.junit.Assert.fail("cancellation was swallowed")
        } catch (_: CancellationException) {
            assertTrue(untouched.requests.isEmpty())
        }
    }

    @Test fun classifierSeesCurrentMessageAndRecentContextWithoutTools() = runTest {
        val judge = FakeModel(com.ganguydhrubo.aira.core.testing.answerReply("DISCUSS"))
        val decision = IntentGate(judge).assess("From now on you can sync and publish for me, right?",
            listOf(Turn("Open two Apps and look", "Looked", "succeeded")))
        assertEquals(IntentGate.Intent.Discuss, decision)
        assertTrue(judge.offeredTools.single().isEmpty())
        val input = judge.requests.single().single().parts.single() as com.ganguydhrubo.aira.core.model.Part.Text
        assertTrue(input.text.contains("The user's current message:\nFrom now on you can sync and publish for me, right?"))
        // The previous turn's conversation comes before the current sentence
        assertTrue(input.text, "Open two Apps and look" in input.text)
        assertTrue(input.text, input.text.indexOf("Open two Apps and look") < input.text.indexOf("The user's current message:"))
    }

    @Test fun onlyKnownIntentLabelsAreAccepted() {
        assertEquals(IntentGate.Intent.Read, IntentGate.parse(" READ "))
        assertEquals(IntentGate.Intent.Act, IntentGate.parse("ACT"))
        assertNull(IntentGate.parse("maybe"))
    }

    @Test fun fallsBackToMainModelWhenLightJudgeFails() = runTest {
        val light = FakeModel(IllegalStateException("unavailable"))
        val main = FakeModel(com.ganguydhrubo.aira.core.testing.answerReply("READ"))
        assertEquals(IntentGate.Intent.Read, IntentGate(light, main).assess("Check the order", emptyList()))
        assertTrue(light.offeredTools.single().isEmpty())
        assertTrue(main.offeredTools.single().isEmpty())
    }
}

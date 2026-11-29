package com.ganguydhrubo.aira.core.model

import com.ganguydhrubo.aira.core.agent.FakeModel
import com.ganguydhrubo.aira.core.model.ModelJson.field
import com.ganguydhrubo.aira.core.safety.verify.Criteria
import com.ganguydhrubo.aira.core.safety.verify.Evidence
import com.ganguydhrubo.aira.core.safety.verify.Verdict
import com.ganguydhrubo.aira.core.safety.verify.Verifier
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Each provider's models return JSON in a different shape: a tolerant reader, and when it cannot be read, ask once more for JSON only. */
class ModelJsonTest {
    private val verdict = """{"checks": [{"criterion": "battery", "status": "met", "quote": "86%"}], "verdict": "pass", "reason": "shown on screen"}"""

    @Test fun readsObjectsInTheShapesModelsReplyIn() {
        val shapes = listOf(
            verdict,
            "```json\n$verdict\n```",
            "Okay, the check result is as follows:\n$verdict\nThat is all.",
            // An object followed by an explanation with curly braces: it must not take from the first { to the last }
            "$verdict\nNote: the quote format is {original}.",
            // Before it, a stretch of curly braces that is not JSON
            "Answer in the {checks, verdict} format: $verdict",
            // Brackets inside strings do not upset the balancing
            """{"checks": [{"criterion": "title has } and {", "status": "met", "quote": "a}b{"}], "verdict": "pass", "reason": "x"}""",
        )
        for (s in shapes) assertTrue(s, Verifier.parse(s)?.verdict == Verdict.Pass)
        assertNull(ModelJson.firstObject("no JSON here"))
        assertNull(ModelJson.firstObject("{broken"))
    }

    @Test fun keyVariantsAreAccepted() {
        val o = ModelJson.firstObject("""{"Final_Verdict": "x", "VERDICT": "pass"}""")!!
        assertEquals("pass", o.field("verdict")!!.jsonPrimitive.content)
        val v = Verifier.parse("""{"Checks": [{"Criterion": "battery", "Status": "MET", "Quote": "86%"}], "Verdict": "Pass", "Reason": "ok"}""")!!
        assertEquals(Verdict.Pass, v.verdict)
        assertEquals("met", v.checks.single().status)
    }

    @Test fun verifierRetriesOnceAskingForJsonOnly() = runTest {
        val criteria = Criteria(listOf("battery"), "read", fallback = false)
        val ev = Evidence(com.ganguydhrubo.aira.core.safety.verify.freshOf("Current app: Settings\nBattery 86%"), null, com.ganguydhrubo.aira.core.safety.verify.EvidenceLedger(), emptyList(), protected = false)
        fun reply(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
        val m = FakeModel(reply("I think it passed."), reply(verdict))
        val v = Verifier(m, null).verify("check the battery", criteria, "Battery 86%\nEvidence: \"Battery 86%\"", ev)
        assertEquals(Verdict.Pass, v.verdict)
        assertEquals(2, m.requests.size)
        assertEquals(ModelJson.JSON_ONLY, (m.requests[1].last().parts.single() as Part.Text).text)
        // Both cannot be read: could not verify, and the reason is stated as it is
        val bad = Verifier(FakeModel(reply("pass"), reply("still a pass")), null).verify("check the battery", criteria, "Battery 86%\nEvidence: \"Battery 86%\"", ev)
        assertEquals(Verdict.CannotVerify, bad.verdict)
        assertEquals("The verifier's reply could not be parsed", bad.reason)
    }
}

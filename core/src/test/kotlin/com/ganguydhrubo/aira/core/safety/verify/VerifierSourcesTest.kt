package com.ganguydhrubo.aira.core.safety.verify

import com.ganguydhrubo.aira.core.agent.FakeModel
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** For sandbox tasks and web tasks the basis is not on the phone screen: command output and the user's answers are evidence too, and Grounding checks them just the same. */
class VerifierSourcesTest {
    private val criteria = Criteria(listOf("The answer gives the number of lines in the file"), "read", fallback = false)
    private val pass = """{"checks": [{"criterion": "The answer gives the number of lines in the file", "status": "met", "quote": "1287 data.csv"}], "verdict": "pass", "reason": "It is in the output"}"""
    private fun reply(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)

    private fun sandboxOnly(outputs: List<String>, facts: List<String> = emptyList()) =
        Evidence(freshOf(""), null, ledgerOf(outputs = outputs), listOf("Step 1 run_command(wc -l data.csv) took effect"), protected = false, appOpened = false,
            userFacts = facts)

    @Test fun commandOutputGroundsTheAnswer() = runTest {
        val m = FakeModel(reply(pass))
        val v = Verifier(m, null).verify("How many lines does data.csv have", criteria, "1287 lines in total\nBasis: “1287 data.csv”",
            sandboxOnly(listOf("run_command \"wc -l data.csv\" finished with status 0:\n1287 data.csv")))
        assertEquals(Verdict.Pass, v.verdict)
        val body = (m.requests.single().single().parts.single() as Part.Text).text
        assertTrue(body, "\"kind\":\"output\"" in body && "run_command(wc -l data.csv)" in body)
        assertFalse(body, Verifier.NOTHING_READ in body)
    }

    @Test fun numberMissingFromTheOutputIsNotPass() = runTest {
        val v = Verifier(FakeModel(reply(pass)), null).verify("How many lines does data.csv have", criteria, "1300 lines in total\nBasis: “1300 data.csv”",
            sandboxOnly(listOf("run_command \"wc -l data.csv\" finished with status 0:\n1287 data.csv")))
        assertEquals(Verdict.CannotVerify, v.verdict)
        assertEquals(Verifier.NOT_IN_READS, v.reason)
    }

    @Test fun userAnswersAreEvidenceToo() = runTest {
        val c = Criteria(listOf("The answer gives the budget"), "read", fallback = false)
        val ok = """{"checks": [{"criterion": "The answer gives the budget", "status": "met", "quote": "300"}], "verdict": "pass", "reason": "The user said so"}"""
        val v = Verifier(FakeModel(reply(ok)), null).verify("Search within the budget", c, "Budget 300 dollars\nBasis: the user said “300”",
            sandboxOnly(emptyList(), listOf("Asked the user “What is the budget”, the user answered: 300")))
        assertEquals(Verdict.Pass, v.verdict)
    }
}

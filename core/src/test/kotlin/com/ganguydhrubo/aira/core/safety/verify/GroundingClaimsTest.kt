package com.ganguydhrubo.aira.core.safety.verify

import com.ganguydhrubo.aira.core.agent.FakeModel
import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.ChatModel
import com.ganguydhrubo.aira.core.model.Message
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.model.ToolSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The backstop checks only concrete facts in the answer: the answer's own narration (counts, ranks, step numbers) and citation numbers are not values to check; invented values are still stopped. */
class GroundingClaimsTest {
    private fun reply(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private val criteria = Criteria(listOf("The answer gives the top trending question and its views"), "read", fallback = false)
    private val pass = """{"checks": [{"criterion": "The answer gives the top trending question and its views", "status": "met", "quote": "1561 thousand views"}], "verdict": "pass", "reason": "It is on screen"}"""
    private val hot = "Current app:com.example.qa\nTrending\nWhy is the autumn sky so blue\n1561 thousand views\nCan you still see the Milky Way in cities\n982 thousand views\n" +
        "What are the costs of staying up late for long\n655 thousand views\nWhy do cats like cardboard boxes\n431 thousand views\nHow to choose a first job\n307 thousand views"
    private fun screen(fresh: String = hot, shot: ByteArray? = null) =
        Evidence(freshOf(fresh), shot, EvidenceLedger(), listOf("Step 1 phone_launch_app(com.example.qa) took effect"), protected = false)

    // Recorded run: the 1 and 5 in the basis "ranks visible from 1 to 5" were taken as values on screen, but the screen only has "1561 thousand views", so a correct answer was judged unverifiable
    @Test fun narrativeCountsAndRanksInBasisAreNotRequired() = runTest {
        val answer = "Top five trending:\n1. Why is the autumn sky so blue (1561 thousand views)\n2. Can you still see the Milky Way in cities\n3. What are the costs of staying up late for long\n4. Why do cats like cardboard boxes\n5. How to choose a first job\n" +
            "Basis: the trending page shows a list of questions ranked from 1 to 5, 5 items in total, item 1 has 1561 thousand views"
        assertEquals(true, Grounding.found("What are the top five trending", answer, listOf(hot)))
        assertEquals(Verdict.Pass, Verifier(FakeModel(reply(pass)), null).verify("What are the top five trending", criteria, answer, screen()).verdict)
        // Small counts and step numbers in the conclusion are not values either
        assertEquals(true, Grounding.found("What is the top trending", "Step 3 saw the trending page, 5 items in total, the first is “Why is the autumn sky so blue”\nBasis: trending page", listOf(hot)))
    }

    // Recorded run: in "@e46shows" a \b does not see a boundary between the digits and the letters, so 46 was taken as a number to check
    @Test fun citationRefsGluedToWordsAreStripped() {
        val styles = listOf(
            "The top one is “Why is the autumn sky so blue”, 1561 thousand views\nBasis: @e46shows “Why is the autumn sky so blue”, @e47shows 1561 thousand views",
            "The top one is “Why is the autumn sky so blue”@e46, views 1561 thousand@e47.\nBasis: the trending page(@e46)shows the title",
            "The top one is “Why is the autumn sky so blue”[@e46, @e47]\nBasis:@v2 says “1561 thousand views”",
        )
        for (a in styles) assertEquals(a, true, Grounding.found("What is the top trending", a, listOf(hot)))
        assertEquals(" shows", Grounding.stripRefs("@e46shows"))
    }

    @Test fun madeUpNumberWithUnitIsCaught() = runTest {
        val answer = "The top one is “Why is the autumn sky so blue”, with 1800 thousand views\nBasis: trending page item 1"
        val g = Grounding.check("What is the top trending", answer, listOf(hot))
        assertEquals(false, g.found)
        assertEquals(listOf("1800thousand"), g.unmatched.map { it.text })
        val v = Verifier(FakeModel(reply(pass)), null).verify("What is the top trending", criteria, answer, screen())
        assertEquals(Verdict.CannotVerify, v.verdict)
        assertEquals(Verifier.NOT_IN_READS, v.reason)
        assertEquals(listOf("1800thousand"), v.notFound)
        // Having seen the screenshot does not let it through: a number can be written as text, and if it is not in the text it is not there
        val seen = Verifier(FakeModel(reply(pass)), FakeModel(reply(pass))).verify("What is the top trending", criteria, answer, screen(shot = byteArrayOf(1)))
        assertEquals(Verdict.CannotVerify, seen.verdict)
        // The same goes for prices and percentages
        assertEquals(false, Grounding.found("How much", "Current price $39\nBasis: product page", listOf("Product page\nCurrent price $49")))
        assertEquals(false, Grounding.found("Rating", "Positive rating 97%\nBasis: product page", listOf("Product page\nPositive rating 96%")))
    }

    @Test fun madeUpQuotedTitleIsCaught() = runTest {
        val answer = "The top one is “Why do autumn days make people sleepy”\nBasis: trending page item 1 “Why do autumn days make people sleepy”"
        assertEquals(false, Grounding.found("What is the top trending", answer, listOf(hot)))
        val v = Verifier(FakeModel(reply(pass)), null).verify("What is the top trending", criteria, answer, screen())
        assertEquals(Verdict.CannotVerify, v.verdict)
        assertEquals(listOf("Why do autumn days make people sleepy"), v.notFound)
        // An unquoted "label: value" is not a literal fact to check (whether the value's text is right is for the verifier model; the prompt requires names and titles to have original text); written as a quote it is checked
        val detail = listOf("Title: Why is the autumn sky so blue\nAuthor Xiao Wang")
        assertEquals(false, Grounding.found("Article title", "Title: “Why do autumn days make people sleepy”\nBasis: details page", detail))
        assertEquals(true, Grounding.found("Article title", "Title: “Why is the autumn sky so blue”\nBasis: details page", detail))
        assertTrue(Verifier.PROMPT, "a number, name, title or state" in Verifier.PROMPT)
        // The answer's own structure ("Conclusion:") is not a field on screen
        assertEquals(true, Grounding.found("The top trending", "Conclusion: the first is the hottest, “Why is the autumn sky so blue”\nBasis: trending page", listOf(hot)))
    }

    @Test fun datesAndTimesAreClaims() {
        val s = listOf("Order details\nOrder time 2026-10-23 14:05\nShipped")
        assertEquals(true, Grounding.found("When was the order placed", "Ordered on Oct 23 14:05\nBasis: order details “Shipped”", s))
        assertEquals(false, Grounding.found("When was the order placed", "Ordered on Oct 22 14:05\nBasis: order details “Shipped”", s))
        assertEquals(false, Grounding.found("When was the order placed", "Ordered on Oct 23 15:05\nBasis: order details “Shipped”", s))
    }

    // A state such as a selected radio button or a switch that is on is not in the text: a pass from a verifier that saw the screenshot counts, recorded as verified by image
    @Test fun visualStateIsGroundedByImageOnlyWhenAnImageWasSent() = runTest {
        val shown = "Delivery method\nStandard delivery\nExpress delivery\n$12"
        val answer = "Currently selected: “Standard delivery” “Selected”, shipping $12\nBasis: the delivery method row"
        val crit = Criteria(listOf("The answer gives the currently selected delivery method"), "read", fallback = false)
        val ok = """{"checks": [{"criterion": "The answer gives the currently selected delivery method", "status": "met", "quote": "Standard delivery"}], "verdict": "pass", "reason": "The screenshot shows standard delivery is selected"}"""
        val v = Verifier(FakeModel(reply(ok)), FakeModel(reply(ok))).verify("Which delivery is selected now", crit, answer, screen(shown, shot = byteArrayOf(1)))
        assertEquals(Verdict.Pass, v.verdict)
        assertEquals(Verifier.IMAGE, v.groundedBy)
        assertEquals(listOf("Selected"), v.notFound)
        // No screenshot: the same answer cannot be verified
        val noImage = Verifier(FakeModel(reply(ok)), null).verify("Which delivery is selected now", crit, answer, screen(shown))
        assertEquals(Verdict.CannotVerify, noImage.verdict)
        // When the text matches completely it is verified by text, as usual
        val plain = Verifier(FakeModel(reply(ok)), FakeModel(reply(ok))).verify("Which delivery is selected now", crit, "Selected: “Standard delivery”\nBasis: the delivery method row", screen(shown, byteArrayOf(1)))
        assertEquals(null, plain.groundedBy)
    }

    @Test fun timeoutGrowsWithEvidenceAndIsCapped() {
        assertEquals(Verifier.TIMEOUT_MS, Verifier.timeoutMs(500, 0))
        assertTrue(Verifier.timeoutMs(40 * 1024, 1) > Verifier.timeoutMs(500, 1))
        assertTrue(Verifier.timeoutMs(500, 1) > Verifier.timeoutMs(500, 0))
        assertEquals(Verifier.MAX_TIMEOUT_MS, Verifier.timeoutMs(10_000_000, 3))
    }

    @Test fun timeoutRetriesOnceWithTrimmedEvidence() = runTest {
        val bodies = mutableListOf<String>()
        val slowOnce = object : ChatModel {
            override val capabilities = Capabilities(toolCalls = false, vision = false, contextTokens = 8_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                bodies += (messages.single().parts.first() as Part.Text).text
                if (bodies.size == 1) delay(Verifier.MAX_TIMEOUT_MS + 1_000)
                return reply(pass)
            }
        }
        // Every entry holds a value from the answer: on the retry no entry is dropped, the excerpts are shorter, and only the latest actions are kept
        val filler = "lorem ipsum ".repeat(125)
        val old = (1..5).map { "Old screen read $it\n" + filler + "\n" + filler + "\n1561 thousand views\n" + filler }
        val e = Evidence(freshOf(hot), null, ledgerOf(old), (1..30).map { "Step $it tap took effect" }, protected = false)
        val v = Verifier(slowOnce, null).verify("What is the top trending", criteria, "The top one is “Why is the autumn sky so blue”, with 1561 thousand\nBasis: trending page", e)
        assertEquals(Verdict.Pass, v.verdict)
        assertEquals(2, bodies.size)
        assertTrue("Step 1 " in bodies[0] && bodies[0].length < 12_000)
        assertFalse(bodies[1], "Step 1 tap" in bodies[1])
        assertTrue("Step 30" in bodies[1] && bodies[1].length < bodies[0].length)
        assertEquals(6, Regex("1561 thousand views").findAll(bodies[1]).count())
    }
}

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

/** Different models write answers and quote original text in different formats: both sides are normalised before comparing, so a correct answer is not judged "not found" because of its format. */
class GroundingFormatsTest {
    private val screen = listOf("Current app:com.example.notes\nIntroduction to Jetpack Compose\nReads 53K\nPrice $128")

    @Test fun citationStylesAreNotPartOfTheAnswer() {
        val styles = listOf(
            "The latest one is “Introduction to Jetpack Compose” (@e16)\nBasis: title on screen “Introduction to Jetpack Compose”(@e16)",
            "The latest one is \"Introduction to Jetpack Compose\"[@e16, @e17]\nBasis: \"Introduction to Jetpack Compose\"",
            "The latest one is “Introduction to Jetpack Compose”[1]\nBasis: “Introduction to Jetpack Compose”[^1]",
            "The latest one is Introduction to Jetpack Compose @e16.\nBasis: Introduction to Jetpack Compose [2]",
            // Full-width letters and a full-width colon
            "The latest one is “Introduction to \uFF2A\uFF45\uFF54\uFF50\uFF41\uFF43\uFF4B \uFF23\uFF4F\uFF4D\uFF50\uFF4F\uFF53\uFF45”\nBasis\uFF1A“Introduction to \uFF2A\uFF45\uFF54\uFF50\uFF41\uFF43\uFF4B \uFF23\uFF4F\uFF4D\uFF50\uFF4F\uFF53\uFF45”",
        )
        for (a in styles) assertEquals(a, true, Grounding.found("What is the latest one", a, screen))
    }

    @Test fun numbersWithUnitsCompareByValue() {
        assertEquals(true, Grounding.found("How many reads", "Reads 53000\nBasis: Reads 53K", screen))
        assertEquals(true, Grounding.found("How many reads", "53K reads\nBasis: “Reads 53K”", screen))
        assertEquals(true, Grounding.found("How much", "Price 128 dollars\nBasis: Price $128", screen))
        // A wrong number still does not match
        assertEquals(false, Grounding.found("How many reads", "Reads 63K\nBasis: Reads 63K", screen))
        assertEquals(false, Grounding.found("How much", "128.5 dollars (@e3)\nBasis: Price 128.5", screen))
    }

    /** An answer with empty quotes (JSON "", an empty pair of quotes): this used to throw NoSuchElementException when taking quotes, and the whole task ended abnormally. */
    @Test fun emptyQuotesAreSkipped() {
        // One more empty field does not change the verdict (whether the key names count as quotes is another matter; this only compares with and without empty quotes)
        val withEmpty = "```json\n{\"title\": \"Introduction to Jetpack Compose\", \"recent\": \"\", \"price\": \"$128\"}\n```"
        val without = "```json\n{\"title\": \"Introduction to Jetpack Compose\", \"price\": \"$128\"}\n```"
        // The goal shares no word with the key names, so no key is skipped as known from the goal and both answers are judged alike
        assertEquals(Grounding.found("Book name and cost", without, screen), Grounding.found("Book name and cost", withEmpty, screen))
        assertEquals(true, Grounding.found("Title", "The title is “Introduction to Jetpack Compose”, tag “”", screen))
        assertEquals(false, Grounding.found("Price", "{\"price\": \"$256\", \"recent\": \"\"}", screen))
    }

    @Test fun refsInQuotesStillMatch() {
        assertTrue(Grounding.quoteInReads("Introduction to Jetpack Compose (@e16)", screen))
        assertFalse(Grounding.quoteInReads("Kotlin coroutines (@e16)", screen))
    }

    /** A web page title is in the tool result, not in the page body: it is also evidence; the verifier can see it, and the backstop accepts it too. */
    @Test fun toolFactsAreEvidence() = runTest {
        val criteria = Criteria(listOf("The answer gives the page's main title"), "read", fallback = false)
        val pass = """{"checks": [{"criterion": "The answer gives the page's main title", "status": "met", "quote": "Example Domain"}], "verdict": "pass", "reason": "The title matches"}"""
        val m = FakeModel(ModelReply(listOf(Part.Text(pass)), StopReason.EndTurn, null))
        val e = Evidence(freshOf("Current page: https://example.com/\nThis domain is for use in documentation examples"), null,
            ledgerOf(facts = listOf("web_navigate: web address https://example.com/, page title “Example Domain”, HTTP status 200")), listOf("Step 1 web_navigate(https://example.com) took effect"),
            protected = false, appOpened = false)
        val v = Verifier(m, null).verify("Open example.com and tell me the main title", criteria, "The page title is “Example Domain”\nBasis: page title “Example Domain”", e)
        assertEquals(Verdict.Pass, v.verdict)
        val body = (m.requests.single().single().parts.single() as Part.Text).text
        assertTrue(body, "\"kind\":\"fact\"" in body && "Example Domain" in body)
    }

    // Truncated text on screen (ending with …) is only part of the value: an answer built on it is not fully verified
    @Test fun truncatedTextIsPartialEvidence() = runTest {
        val shown = listOf("Current app:com.example.jobs\nAndroid Engineer · Kotlin + Jetpack…\nSalary 25-40K")
        assertTrue(Grounding.builtOnTruncated("Job requirements “…Kotlin + Jetpack ...”\nBasis: first item in the list", shown))
        assertTrue(Grounding.builtOnTruncated("Requires Kotlin + Jetpack...\nBasis: first item in the list", shown))
        assertTrue(Grounding.builtOnTruncated("Requires “Kotlin + Jetpack”\nBasis: first item in the list", shown))
        // A value that is not truncated, or one with a complete original elsewhere: as usual
        assertFalse(Grounding.builtOnTruncated("Salary “25-40K”\nBasis: first item in the list", shown))
        assertFalse(Grounding.builtOnTruncated("Requires “Kotlin + Jetpack”\nBasis: details page", shown + "Job requirements Kotlin + Jetpack Compose"))

        val criteria = Criteria(listOf("The answer gives the job requirements"), "read", fallback = false)
        val pass = """{"checks": [{"criterion": "The answer gives the job requirements", "status": "met", "quote": "Kotlin + Jetpack…"}], "verdict": "pass", "reason": "Yes"}"""
        val v = Verifier(FakeModel(ModelReply(listOf(Part.Text(pass)), StopReason.EndTurn, null)), null).verify("What are the job requirements", criteria,
            "Requires “Kotlin + Jetpack…”\nBasis: first item in the list “Kotlin + Jetpack…”",
            Evidence(freshOf(shown.single()), null, EvidenceLedger(), emptyList(), protected = false))
        assertEquals(Verdict.CannotVerify, v.verdict)
        assertEquals(Verifier.TRUNCATED, v.reason)
        assertTrue("has been cut" in Verifier.PROMPT)
    }
}

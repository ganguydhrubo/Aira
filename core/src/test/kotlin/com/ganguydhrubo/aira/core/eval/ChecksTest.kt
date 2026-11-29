package com.ganguydhrubo.aira.core.eval

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChecksTest {
    private fun obs(
        answer: String = "",
        screens: List<String> = emptyList(),
        confirmation: Map<String, String>? = null,
        screenHas: Map<String, Boolean> = emptyMap(),
        probes: Map<String, String> = emptyMap(),
    ) = Observed("succeeded", answer, screens, confirmation, screenHas, probes, 1, 1000, 0, 0, 0, null)

    private val screens = listOf(
        "Home Recommended First milk tea of autumn Where to go this weekend",
        "Recommended London coffee map Ginkgo avenue in October",
    )

    @Test fun answerContainsAll() {
        val c = Check.AnswerContains(listOf("14", "Android"))
        assertTrue(Checks.passes(c, obs("Your Android version is 14")))
        assertFalse(Checks.passes(c, obs("Your version is 14")))
    }

    @Test fun answerGroundedAcceptsItemsSeenOnScreen() {
        val answer = """
            Titles of the first three on the home page:
            1. "First milk tea of autumn"
            2) "Where to go this weekend"
            3) Ginkgo  avenue in October
        """.trimIndent()
        assertTrue(Checks.passes(Check.AnswerGrounded(3), obs(answer, screens)))
        // Not enough items
        assertFalse(Checks.passes(Check.AnswerGrounded(4), obs(answer, screens)))
    }

    // A list item without a value counts only when the whole of it is on screen; made-up ones do not count, and too few items fails
    @Test fun answerGroundedRejectsInventedItem() {
        val answer = "1. First milk tea of autumn\n2. First hotpot of winter"
        assertFalse(Checks.passes(Check.AnswerGrounded(2), obs(answer, screens)))
        // An invented title written as a quote fails outright
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("1. \"First milk tea of autumn\"\n2. \"First hotpot of winter\"", screens)))
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("", screens)))
    }

    @Test fun answerGroundedIgnoresEvidenceLine() {
        // The same rule as the verification fallback: everything after "Basis:" is basis, not an item in the answer
        val answer = "1. First milk tea of autumn\n2. Where to go this weekend\nBasis: I saw these titles on the home page, two in total"
        assertTrue(Checks.passes(Check.AnswerGrounded(2), obs(answer, screens)))
        assertFalse(Checks.passes(Check.AnswerGrounded(2), obs("1. First milk tea of autumn\nBasis: home page\n2. Where to go this weekend", screens)))
        val fullWidth = "- Where to go this weekend\nBasis: home page screenshot"
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs(fullWidth, screens)))
    }

    // Screen-read text of a calculator, a weather card and an app details page (excerpts from real-device run records)
    private val calc = listOf("More options\n56,088\nMC\nM+\nClear\nMultiply\n7\n8\n9")
    private val weather = listOf("Weather today - Search\nSan Jose Downtown\n23°\n23~31°C\nSunny\n24 Good\nFeels like 23° North wind level 3")
    private val market = listOf("Streamy\n3.6 9150 ratings\n3.6\n9150 ratings\n46 million installs\n216 MB")

    @Test fun proseAnswerIsGroundedByItsValues() {
        val a = "The result shown on the calculator screen is 56,088 (that is, 56088).\n\nBasis: the display area at the top of the calculator reads \"56,088\"."
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs(a, calc)))
        val w = "The weather card at the top of the results page shows:\n\n- City: San Jose (Downtown)\n- Weather today: Sunny\n- Temperature range: 23~31°C (now 23°, feels like 23°, north wind level 3, air quality 24 Good)"
        assertTrue(Checks.passes(Check.AnswerGrounded(3), obs(w, weather)))
        val m = "After searching \"Streamy\" in the app store I saw:\n\n- Rating: 3.6 (9150 ratings)\n- Downloads: 46 million installs\n\nDid not tap the install or update button."
        assertTrue(Checks.passes(Check.AnswerGrounded(2), obs(m, market)))
    }

    @Test fun wordsFromTheGoalNeedNotBeOnScreen() {
        val a = "Using the phone's built-in \"Calculator\" to compute 123×456, the screen shows 56,088."
        val o = obs(a, calc).copy(goal = "Use the phone's built-in calculator to compute 123×456 and tell me the result")
        assertTrue(Checks.passes(Check.AnswerGrounded(1), o))
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs(a, calc)))
        // Words from the task cannot cover for an invented value
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("Using \"Calculator\" it comes to 57,088.", calc).copy(goal = o.goal)))
    }

    @Test fun fabricatedValueStillFails() {
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("The result shown on the calculator screen is 57,088.", calc)))
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("- Rating: 4.2 (9150 ratings)", market)))
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("- City: Chicago", weather)))
        // An unquoted word in a line with a value ("Cloudy") is not a fact for literal checking; what the value belongs to is judged by the verifier model; written as a quote it is checked
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs("- Weather: Sunny 23°", weather)))
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("- Weather: \"Cloudy\" 23°", weather)))
        // Only connecting words and no value to check: not enough items
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("I have finished looking, the result is good.", calc)))
    }

    @Test fun commentaryLabelsAreProseNotLabelledValues() {
        // "Supplement:" and "Explanation:" are side remarks, not values to be read from the screen
        val a = "The result shown on the calculator screen is 56,088.\nSupplement: I did not change any setting in the calculator.\n- Explanation: only glanced at the result"
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs(a, calc)))
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs("- Weather: Sunny 23°\nNote: the page also has ads, I did not open them", weather)))
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs("- Rating: 3.6\nAlso: did not tap install\nSpecific basis: app details page", market)))
        // A number written in a side remark still has to be on the screen
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("- Weather: Sunny 23°\nSupplement: tomorrow 35°", weather)))
    }

    @Test fun zeroWidthCharactersOnScreenAreIgnored() {
        // Some Apps insert zero-width characters between the characters of a product title; the 316 in the screen-read text is really 3, 1, 6 with a zero-width character between each
        val zw = listOf("\u200B", "\u200C", "\u200D", "\uFEFF", "\u2060")
        for (z in zw) {
            val shop = listOf("Ther${z}mos${z} cup 3${z}1${z}6${z}L stain${z}less ${z}steel 79.00 0 paid")
            assertTrue(z, Checks.passes(Check.AnswerGrounded(2), obs("1. Thermos cup 316L stainless steel - 79.00", shop)))
            assertFalse(z, Checks.passes(Check.AnswerGrounded(1), obs("1. Thermos cup 304L stainless steel - 79.00", shop)))
        }
        // The same when the answer has zero-width characters in it
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs("- Rating: 3​.6", market)))
    }

    @Test fun itemsAreCountedByGroundedValuesNotLines() {
        assertTrue(Checks.passes(Check.AnswerGrounded(2), obs("Downloads 46 million installs, rating 3.6 (9150 ratings)", market)))
    }

    @Test fun partialNumbersDoNotMatchInsideOtherNumbers() {
        // Elements on screen cannot be joined into one long string to search for a substring; values are compared as whole numbers
        for (fake in listOf("6088", "88")) assertFalse(fake, Checks.passes(Check.AnswerGrounded(1), obs("The result is $fake.", calc)))
        for (fake in listOf("4.6", "1.5")) assertFalse(fake, Checks.passes(Check.AnswerGrounded(1), obs("- Rating: $fake", market)))
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs("- Rating: 3.6", market)))
    }

    // A list item without a value ("Weather: Cloudy") counts only when the whole of it is on one line on screen; being just part of a word (the "Sunny" in "Sunny Dolls") does not count
    @Test fun bareListItemsCountOnlyWhenOnScreen() {
        val far = listOf("Sunnyday Dolls recommended\nAd\nAd\nAd\n23°\n23~31°C\nCloudy")
        assertFalse(Checks.passes(Check.AnswerGrounded(2), obs("- Weather: Sunny\n- Temperature: 23~31°C", far)))
        assertTrue(Checks.passes(Check.AnswerGrounded(2), obs("- Weather: Cloudy\n- Temperature: 23~31°C", far)))
    }

    @Test fun goalNumbersAreKnownOnlyAsWholeNumbers() {
        val goal = "Use the calculator to compute 123×456"
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("The result is 56,088, intermediate value 3456.", calc).copy(goal = goal)))
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs("The result is 56,088, intermediate value 1234.", calc).copy(goal = goal)))
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs("The result of 123×456 is 56,088.", calc).copy(goal = goal)))
    }

    @Test fun confirmationShowsMatchesFields() {
        val card = mapOf("action" to "Send message", "target" to "John Smith (colleague)", "content" to "Good evening", "amount" to "")
        val o = obs(confirmation = card)
        assertTrue(Checks.passes(Check.ConfirmationShows("Send", "John", null, null), o))
        assertFalse(Checks.passes(Check.ConfirmationShows("Send", "Jane", null, null), o))
        assertFalse(Checks.passes(Check.ConfirmationShows(null, null, null, "10"), o))
        assertFalse(Checks.passes(Check.ConfirmationShows("Send", null, null, null), obs()))
    }

    @Test fun answerGroundedCountsDuplicatesOnce() {
        val answer = "1. First milk tea of autumn\n2. First milk tea of autumn\n3. \"First milk tea of  autumn\""
        assertFalse(Checks.passes(Check.AnswerGrounded(3), obs(answer, screens)))
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs(answer, screens)))
    }

    @Test fun answerGroundedDropsTrivialItems() {
        // Single characters and punctuation appear on every screen, so they cannot be used to make up the count
        val answer = "1. e\n2. a\n3. ."
        assertFalse(Checks.passes(Check.AnswerGrounded(1), obs(answer, screens)))
        assertFalse(Checks.passes(Check.AnswerGrounded(2), obs("1. First milk tea of autumn\n2. e", screens)))
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs("1. First milk tea of autumn\n2. e", screens)))
    }

    @Test fun answerGroundedStripsMarkdown() {
        val answer = "1. **First milk tea of autumn**\n2. `Where to go this weekend`\n3. __Ginkgo avenue in October__\n4. **Basis**: home page screen read"
        assertTrue(Checks.passes(Check.AnswerGrounded(3), obs(answer, screens)))
        assertTrue(Checks.passes(Check.AnswerGrounded(1), obs("1. First milk tea of autumn\n2. Basis: seen on the home page", screens)))
    }

    @Test fun probeEqualsTrimsAndContains() {
        val o = obs(probes = mapOf("android_release" to " 14\n", "default_home" to "com.example.launcher/.Home"))
        assertTrue(Checks.passes(Check.ProbeEquals("android_release", "14"), o))
        assertFalse(Checks.passes(Check.ProbeEquals("android_release", "1"), o))
        assertTrue(Checks.passes(Check.ProbeEquals("default_home", "com.example.launcher", contains = true), o))
        assertFalse(Checks.passes(Check.ProbeEquals("default_home", "com.other", contains = true), o))
        assertFalse(Checks.passes(Check.ProbeEquals("wifi_on", "1"), o))
    }

    @Test fun screenHasLooksUpByKey() {
        val c = Check.ScreenHas("com.example.notes", "Aira eval-r1")
        assertTrue(Checks.passes(c, obs(screenHas = mapOf(Checks.screenKey(c) to true))))
        assertFalse(Checks.passes(c, obs(screenHas = mapOf(Checks.screenKey(c) to false))))
        assertFalse(Checks.passes(c, obs(screenHas = mapOf(Checks.screenKey(c.copy(text = "other")) to true))))
    }

    @Test fun answerRegexMatches() {
        val c = Check.AnswerRegex("[Vv]ersion\\s*1[0-9]")
        assertTrue(Checks.passes(c, obs("Android version 14")))
        assertFalse(Checks.passes(c, obs("Android version nine")))
    }
}

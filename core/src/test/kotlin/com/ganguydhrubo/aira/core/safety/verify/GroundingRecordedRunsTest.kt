package com.ganguydhrubo.aira.core.safety.verify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Three kinds of wrongly rejected correct answers in the backstop (original wording and page text from real-device records), and a counter-example for each: evidence proves only what it can prove, wrong answers are always stopped.
 * - Runtime clock: the goal or the evidence says "tomorrow" or "Tuesday", and the day computed from the clock;
 * - Simple arithmetic: an expression written in the answer (a operator b = c) where a and b are both matched in the evidence; rounding when it says it is approximate (about, ≈);
 * - Truncation: the answer itself uses … to cut a quote short, and the line on screen is complete, so it is not truncation.
 */
class GroundingRecordedRunsTest {
    /** The day of the check in the record: 2026-10-24, a Saturday. */
    private val today = LocalDate.of(2026, 10, 24)

    private val beijingPage = listOf(
        "Updated 18:00 | Data source: Asia Meteorological Administration",
        "Over the weekend (Oct 24 to 25), many places along the east Asia coast still have rain, with heavier rain today; meanwhile precipitation increases in eastern northwest Asia and north Asia.",
        "25th (tomorrow) Light rain 12℃/9℃ <3 level",
        "26th (day after tomorrow) Overcast turning sunny 16℃/6℃ <3 level",
    ).joinToString("\n")
    private val beijingGoal = "Check tomorrow's weather in Beijing on the web, and tell me the highest and lowest temperature"
    private val beijingAnswer = "Tomorrow (Oct 25, Sunday) Beijing weather found.\n\n- Weather: light rain\n- High: 12℃\n- Low: 9℃\n\n" +
        "Basis: Asia Weather Beijing 7-day forecast page, the “25th (tomorrow)” column shows “Light rain 12℃/9℃ <3 level”, updated 18:00, data source Asia Meteorological Administration."

    // Recorded web-weather-beijing: the page only says "25th (tomorrow)", and the answer converted it to "Oct 25", which was rejected as a date that cannot be found
    @Test fun dateResolvedFromRunClockIsKnown() {
        val without = Grounding.check(beijingGoal, beijingAnswer, listOf(beijingPage))
        assertEquals(false, without.found)
        assertEquals(listOf("Oct 25"), without.unmatched.map { it.text })
        assertEquals(true, Grounding.check(beijingGoal, beijingAnswer, listOf(beijingPage), today).found)
        // web-weather-three-cities: a date written with the year, "Oct 25, 2026", is the same
        val cities = "Asia Weather (weather.com.cn) tomorrow (Oct 25, 2026) highest temperatures for three cities:\n\n• Beijing: high 12℃ (tomorrow light rain, 12℃/9℃)\n\n" +
            "Basis: Asia Weather 7-day forecast page, Beijing shows \"25th (tomorrow) Light rain 12℃/9℃\"."
        assertEquals(true, Grounding.check("Check the highest temperature in Beijing tomorrow on the web", cities, listOf(beijingPage), today).found)
        // The page says "Tuesday": Tuesday is Oct 27
        val week = "27th (Tuesday) Sunny 16℃/2℃ <3 level"
        assertEquals(true, Grounding.check("Beijing weather on Tuesday", "Tuesday (Oct 27) Beijing sunny, high: 16℃\nBasis: “Sunny 16℃/2℃”", listOf(week), today).found)
    }

    @Test fun clockOnlyVouchesForRelativeDaysTheEvidenceMentions() {
        fun unmatched(answer: String, page: String = beijingPage, goal: String = beijingGoal) =
            Grounding.check(goal, answer, listOf(page), today).unmatched.map { it.text }
        // "Tuesday" only appears in the answer: neither the goal nor the page says Tuesday, so the clock does not vouch for it
        assertEquals(listOf("Oct 27"), unmatched("Tuesday (Oct 27) Beijing sunny, high: 12℃\nBasis: “Light rain 12℃/9℃ <3 level”"))
        // The goal and the page speak of tomorrow (the 25th) and the day after tomorrow (the 26th): the 27th is wrong
        assertEquals(listOf("Oct 27"), unmatched(beijingAnswer.replace("Oct 25", "Oct 27"), beijingPage + "\n29th Light rain Oct 29"))
        // No relative phrase in the goal or the page: a date within the week is not vouched for by the clock either
        val plainPage = "25th Light rain 12℃/9℃ <3 level"
        assertEquals(listOf("Oct 25"), unmatched("Tomorrow (Oct 25) Beijing light rain, high: 12℃\nBasis: “Light rain 12℃/9℃ <3 level”", plainPage, "Beijing weather"))
        // A date the answer says it read from the page (in a quote, in the basis): the clock does not vouch for it
        assertTrue("Oct 25" in unmatched("Tomorrow Beijing “Oct 25 Light rain”, high: 12℃\nBasis: “Light rain 12℃/9℃ <3 level”"))
        assertEquals(listOf("Oct 25"), unmatched("Tomorrow (Oct 25) Beijing light rain, high: 12℃\nBasis: the page says Oct 25 Light rain 12℃/9℃"))
        // A time is never vouched for by the clock
        assertEquals(listOf("10:27"), unmatched("Today 10:27 updated, tomorrow light rain, high: 12℃\nBasis: “Light rain 12℃/9℃ <3 level”"))
        // A date far away
        assertEquals(listOf("Nov 5"), unmatched(beijingAnswer.replace("Oct 25", "Nov 5")))
        // The clock vouches only for dates, not for numbers: an invented temperature is still stopped
        assertEquals(listOf("31"), unmatched(beijingAnswer.replace("High: 12℃", "High: 31℃")))
    }

    private val riverPages = listOf(
        "The Yangtze, a river of the Pacific drainage system in Asia, finally flows into the East Asia Sea. Its total length is 6363 kilometres [16] (one source says 6236 kilometres, another 6380 kilometres, another 6397 kilometres, another 6403 kilometres, another over 6300 kilometres [66]). It is the longest river in Asia and Asia.",
        "The Yellow River is a major river in northern Asia and finally flows into the Bohai Sea at Kenli District, Dongying. The Yellow River has a total length of about 5464 kilometres [51], and its basin area is about 794,700 square kilometres.",
        "web_navigate: web address https://baike.example.com/cj, page title “Yangtze (Pacific drainage river in Asia) _ Encyclopedia”",
        "web_navigate: web address https://baike.example.com/hh, page title “Yellow River (river in northern Asia flowing into the Bohai Sea) _ Encyclopedia”",
    )
    private val riverGoal = "Look up the total length of the Yangtze and the Yellow River on the web, and tell me which is longer and by about how many kilometres"
    private fun riverAnswer(diff: String) = "The total lengths of the Yangtze and the Yellow River were both found in the encyclopedia entry text:\n\n" +
        "- Yangtze: total length 6363 kilometres (the entry also notes other figures of 6236, 6380, 6397, 6403 and over 6300 kilometres).\n- Yellow River: total length about 5464 kilometres.\n\n" +
        "Comparison: the Yangtze is longer, $diff.\n\n" +
        "Basis: the encyclopedia entry for “Yangtze (Pacific drainage river in Asia)”, entry text “total length is 6363 kilometres”; the entry for “Yellow River (river in northern Asia flowing into the Bohai Sea)”, entry text “total length of about 5464 kilometres”."

    // Recorded web-rivers-length-compare: the difference 899 = 6363 − 5464 is naturally not on screen. It counts only when the expression is written and both operands are in the evidence
    @Test fun explicitComputationOfGroundedNumbersIsGrounded() {
        assertEquals(true, Grounding.check(riverGoal, riverAnswer("6363−5464=899 kilometres"), riverPages).found)
        assertEquals(true, Grounding.check(riverGoal, riverAnswer("6363 kilometres - 5464 kilometres = 899 kilometres"), riverPages).found)
        // Only when it says it is approximate (≈, = about) is it rounded by trailing 0s
        assertEquals(true, Grounding.check(riverGoal, riverAnswer("6363−5464≈900 kilometres"), riverPages).found)
        assertEquals(true, Grounding.check(riverGoal, riverAnswer("6363−5464=about 900 kilometres"), riverPages).found)
        // Percentages: the result of ÷ is rounded to the decimal places written
        assertEquals(true, Grounding.check(riverGoal, riverAnswer("6363÷5464=116.5%"), riverPages).found)
        // Difference of prices
        val prices = listOf("Phone $1999", "Earphones $299")
        assertEquals(true, Grounding.check("Compare prices", "Phone $1999, earphones $299, $1999 − $299 = $1700\nBasis: “Phone $1999”", prices).found)
        // A single number that says it is approximate, rounded to the written precision, equals a number in the evidence
        assertEquals(emptyList<String>(), Grounding.check("How much", "Price about 2000 dollars\nBasis: “Price 1999 dollars”", listOf("Price 1999 dollars")).unmatched.map { it.text })
    }

    @Test fun inventedNumberIsStillRejected() {
        fun unmatched(goal: String, answer: String, screens: List<String>) = Grounding.check(goal, answer, screens).unmatched.map { it.text }
        // No expression written: the difference is simply "not on screen"
        assertEquals(listOf("899"), unmatched(riverGoal, riverAnswer("about 899 kilometres longer than the Yellow River"), riverPages))
        assertEquals(listOf("1234"), unmatched(riverGoal, riverAnswer("1234 kilometres longer than the Yellow River"), riverPages))
        // The expression is wrong
        assertEquals(listOf("999"), unmatched(riverGoal, riverAnswer("6363−5464=999 kilometres"), riverPages))
        // An approximation cannot be so coarse that it matches a wide range of numbers: 1000 is more than a tenth away from 899
        assertEquals(listOf("1000"), unmatched(riverGoal, riverAnswer("6363−5464≈1000 kilometres"), riverPages))
        // An operand is not in the evidence
        assertEquals(listOf("5063", "1300"), unmatched(riverGoal, riverAnswer("6363−5063=1300 kilometres"), riverPages))
        // Exactly the difference of two prices, but no expression written: words like "total" or "difference" are not evidence
        val prices = listOf("Phone $1999", "Earphones $299")
        assertEquals(listOf("1700"), unmatched("Compare prices", "Phone $1999, earphones $299, total $1700\nBasis: “Phone $1999”", prices))
        assertEquals(listOf("1700"), unmatched("Compare prices", "Phone $1999, earphones $299, tablet $1700\nBasis: “Phone $1999”", prices))
        // An invented percentage: 96% is not 100%, nor 40%
        assertTrue("100" in unmatched("Battery level", "Battery: 100%\nBasis: “Battery 96%”", listOf("Battery 96%")))
        assertTrue("40" in unmatched("Battery level", "Battery 96%, about 40% used\nBasis: “Battery 96%”", listOf("Battery 96%")))
        // Not said to be approximate: 1999 is not 2000
        assertEquals(listOf("2000"), unmatched("How much", "Price 2000 dollars\nBasis: “Price 1999 dollars”", listOf("Price 1999 dollars")))
        // A result computed from numbers in the goal must still be read on screen (calculator task: the screen has only the expression, not the result)
        assertEquals(listOf("3950.6"), unmatched("Use the calculator to work out 98765 divided by 25", "98765÷25=3950.6\nBasis: calculator screen “98765÷25”", listOf("98765÷25")))
    }

    // Recorded web-rivers-length-compare: an image's web address hash on the page had 899 inside it, and it was taken as a number on screen
    @Test fun numbersOnScreenMustBeWholeTokens() {
        val hash = "https://bkimg.cdn.bcebos.com/smart/d50735fae6cd7b899e51bc8a177c55a7d933c895a038-bkimg-process,v_1"
        val answer = riverAnswer("about 899 kilometres longer than the Yellow River")
        assertEquals(listOf("899"), Grounding.check(riverGoal, answer, riverPages + hash).unmatched.map { it.text })
        assertEquals(emptyList<String>(), Grounding.check(riverGoal, answer, riverPages + "The Yangtze is about 899 kilometres longer than the Yellow River").unmatched.map { it.text })
        // Numbers inside ids and version numbers stuck to letters do not count; units written straight after (128GB), decimals and thousands separators still do
        assertEquals(false, Grounding.check("Number", "The number is 899\nBasis: “Order”", listOf("Order a3f899c")).found)
        assertEquals(true, Grounding.check("How much storage", "Storage: 128GB\nBasis: “Storage 128GB”", listOf("Storage 128GB")).found)
        assertEquals(true, Grounding.check("Price", "Price: 1,299.50 dollars\nBasis: “Price”", listOf("Price $1,299.50")).found)
        // An id embedded in letters is compared as one whole word: G7541 matches, an invented G9999 is stopped
        assertEquals(emptyList<String>(), Grounding.check("Train number", "Train number: G7541\nBasis: “Book G7541 train”", listOf("Book G7541 train 05:52 departing Shanghai Hongqiao")).unmatched.map { it.text })
        assertEquals(listOf("G9999"), Grounding.check("Train number", "Train G9999 departs 05:52\nBasis: “Book G7541 train”", listOf("Book G7541 train 05:52 departing Shanghai Hongqiao")).unmatched.map { it.text })
        // Dates are the same: the 1025 in a web address is not Oct 25
        assertEquals(listOf("Oct 25"), Grounding.check("Which day", "The date is Oct 25\nBasis: “Picture”", listOf("Picture https://x.cn/p/img10x25b.jpg")).unmatched.map { it.text })
    }

    // Numbers in the goal are known by value: the goal says 1000.0 and the answer says 1000, which is not a value to look for on screen
    @Test fun goalNumbersAreKnownByValue() {
        assertEquals(true, Grounding.check("Use the calculator to work out 1000.0 divided by 8", "1000 divided by 8 equals 125.0\nBasis: calculator screen “125”", listOf("125")).found)
    }

    private val trainRows = listOf(
        "Book G7541 train departing Shanghai Hongqiao at 05:52, arriving Hangzhou East at 06:51, same-day arrival, duration 00:59 ticket",
        "Book G1321 train departing Shanghai Hongqiao at 06:07, arriving Hangzhou East at 06:56, same-day arrival, duration 00:49 ticket",
        "Book G7331 train departing Shanghai Hongqiao at 06:13, arriving Hangzhou East at 07:07, same-day arrival, duration 00:54 ticket",
    ).joinToString("\n")
    private val trainAnswer = "Tomorrow (2026-10-25) high-speed trains from Shanghai to Hangzhou:\n\n| G7541 | Shanghai Hongqiao 05:52 | Hangzhou East 06:51 |\n| G1321 | Shanghai Hongqiao 06:07 | Hangzhou East 06:56 |\n\n" +
        "Basis: the 12306 website ticket results list, the page elements show \"Book G7541 train departing Shanghai Hongqiao at 05:52, arriving Hangzhou East at 06:51…\"\"Book G1321 train departing Shanghai Hongqiao at 06:07, arriving Hangzhou East at 06:56…\" and other train information."

    // Recorded web-12306-trains: the answer itself used … to cut the second half of a quote, the lines on screen are complete, and it was judged as a truncated basis
    @Test fun agentEllipsisOnCompleteLineIsNotTruncation() {
        assertFalse(Grounding.builtOnTruncated(trainAnswer, listOf(trainRows)))
        val pass = Verification(Verdict.Pass, listOf(CriterionCheck("List at least three train numbers", "met", "Book G7541 train departing Shanghai Hongqiao at 05:52")), "It is on screen")
        assertEquals(Verdict.Pass, Verifier.backstop(pass, "On 12306, check tomorrow's high-speed trains from Shanghai to Hangzhou", trainAnswer, listOf(trainRows), imageSent = false, today).verdict)
    }

    @Test fun truncatedScreenLineIsStillTruncation() {
        // The line on screen itself is cut (ending with …), and the answer's quote runs right up to the cut: only part was seen
        val cut = "Book G7541 train departing Shanghai Hongqiao at 05:52, arriving Hangzhou East at 06:51…\nBook G1321 train departing Shanghai Hongqiao at 06:07, arriving Hangzhou East at 06:56…"
        assertTrue(Grounding.builtOnTruncated(trainAnswer, listOf(cut)))
        // The quote starts with … (the first half of the line on screen was cut off)
        assertTrue(Grounding.builtOnTruncated("The title is “…arriving Hangzhou East at 06:51, same-day arrival”", listOf("…arriving Hangzhou East at 06:51, same-day arrival")))
        assertFalse(Grounding.builtOnTruncated("The title is “…arriving Hangzhou East at 06:51, same-day arrival”", listOf(trainRows)))
    }

    // ---------- Only the literal text is checked: a correct answer is not stopped by how it is written (real-device record emu-web-smoke-2), a wrong one still is ----------

    private val topRows = listOf("1", "The Shawshank Redemption / Hope Floats Free", "9.7 3353059 ratings", "4", "Forrest Gump / Forrest Gump", "9.5 2465343 ratings",
        "5", "Spirited Away / Sen to Chihiro", "9.4 2577773 ratings").joinToString("\n")

    // Recorded web-top-five: after the list number of the next line was removed, "9.5" and the next line's name were joined; the read date written in the basis was taken as a date to check
    @Test fun answerLinesAreNotJoinedAndBasisProseIsNotAClaim() {
        val a = "The top five are:\n\n1. The Shawshank Redemption — rating 9.7\n4. Forrest Gump — rating 9.5\n5. Spirited Away — rating 9.4\n\n" +
            "Basis: page text “1 The Shawshank Redemption … 9.7 3353059 ratings” “4 Forrest Gump … 9.5 2465343 ratings” “5 Spirited Away … 9.4 2577773 ratings” (movies.example.com/top250, read on 2026-10-24)."
        val g = Grounding.check("The names and ratings of the first five movies in the Top 250", a, listOf(topRows), today)
        assertEquals(g.unmatched.toString(), true, g.found)
        assertFalse(g.claims.toString(), g.claims.any { it.kind == Grounding.Kind.Number && it.text.any(Char::isLetter) })
        // Quotes in the basis are still checked: an invented number of ratings and a wrongly quoted title are stopped
        assertEquals(false, Grounding.check("Top five movies", a.replace("2577773 ratings", "2577999 ratings"), listOf(topRows), today).found)
        assertEquals(false, Grounding.check("Top five movies", a.replace("“5 Spirited Away", "“5 Castle in the Sky"), listOf(topRows), today).found)
    }

    // Recorded web-rivers-length-compare: "Yellow River: total length about 5464 kilometres (entry text “…”)" was taken as a "label: value", and the whole thing was required on screen
    @Test fun unquotedLabelValuesAreNotLiteralClaims() {
        val a = "- Yellow River: total length about 5464 kilometres (entry text “total length of about 5464 kilometres [51], and its basin area is about 794,700 square kilometres”)\n" +
            "Basis: Yellow River entry “total length of about 5464 kilometres [51], and its basin area is about 794,700 square kilometres”"
        assertEquals(true, Grounding.check(riverGoal, a, riverPages).found)
        assertEquals(listOf("5465"), Grounding.check(riverGoal, a.replaceFirst("5464 kilometres", "5465 kilometres"), riverPages).unmatched.map { it.text })
    }

    // Recorded web-github-trending-top: "Today +N" uses N for a number the answer itself wrote, and is not text on screen
    @Test fun quoteThatNamesTheAnswersOwnWordingIsNotAScreenClaim() {
        val page = listOf("## cloudflare / security-audit-skill", "JavaScript 43,250 2,699 Built by", "2,271 stars today")
        val a = "1. cloudflare / security-audit-skill — 43,250 stars (Today +2,271)\nNote: “Today +N” is the number of stars added that day.\nBasis: “2,271 stars today”"
        assertEquals(true, Grounding.check("GitHub Trending top three", a, page).found)
        // When the answer has no matching number, the quote still has to be on screen; an invented quote is also stopped
        assertEquals(false, Grounding.check("GitHub Trending top three", a.replace("(Today +2,271)", ""), page).found)
        assertEquals(false, Grounding.check("GitHub Trending top three", a.replace("“Today +N”", "“Top N”"), page).found)
    }

    // Recorded settings-android-version: split across two lines on screen, and digits embedded in letters in the quote (AQ3A) do not count as a separate number
    @Test fun basisQuoteAcrossTwoLinesOfOneEntryLocates() {
        val about = listOf("Current app:com.android.settings\nAndroid version\n15 AQ3A.240829.003")
        val a = "The Android version is Android 15 (system build AQ3A.240829.003).\nBasis: the About phone page shows “Android version: 15 AQ3A.240829.003”"
        assertEquals(true, Grounding.check("Android version", a, about).found)
        // The parts of a quote must be in the same place: parts split across two reads do not count as located
        val split = listOf("Current app:com.android.settings\nAndroid version\n16", "15 AQ3A.240829.003")
        assertEquals(false, Grounding.check("Android version", a, split).found)
    }
}

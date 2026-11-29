package com.ganguydhrubo.aira.core.safety.verify

import com.ganguydhrubo.aira.core.screen.observation.ObsKind
import com.ganguydhrubo.aira.core.agent.FakeModel
import com.ganguydhrubo.aira.core.eval.Checks
import com.ganguydhrubo.aira.core.eval.RunFacts
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.run.record.Redactor
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.testing.RECORDED_TOOLS
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EvidenceLedgerTest {
    private val goal = "Compare the Yangtze and the Yellow River: which is longer, and how long is each"
    private val answer = "The Yangtze is longer: Yangtze 6300 kilometres, Yellow River 5464 kilometres\nBasis: “Yangtze has a total length of 6300 kilometres” “Yellow River has a total length of 5464 kilometres”"
    private val criteria = Criteria(listOf("The answer gives the length of both rivers and compares them"), "read", fallback = false)
    private val pass = """{"checks": [{"criterion": "The answer gives the length of both rivers and compares them", "status": "met", "quote": "6300 kilometres"}], "verdict": "pass", "reason": "Yes"}"""
    private fun reply(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private fun filler(i: Int) = "Current page: https://news.example.com/$i\n" + "Old news. ".repeat(560)

    /** The two entry pages were read first and many pages after them: the old "last 3 screens" window no longer holds them. */
    private fun ledger(): EvidenceLedger = EvidenceLedger().apply {
        add(2, ObsKind.Read, "https://wiki.example.com/yangtze", 1, "Web page text (https://wiki.example.com/yangtze)\nThe Yangtze has a total length of 6300 kilometres, the longest river in Asia")
        add(4, ObsKind.Read, "https://wiki.example.com/yellow", 2, "Web page text (https://wiki.example.com/yellow)\nThe Yellow River has a total length of 5464 kilometres")
        for (i in 1..20) add(4 + i, ObsKind.Read, "https://news.example.com/$i", 2L + i, filler(i))
    }

    @Test fun earlyPagesRelevantToTheAnswerAreChosen() {
        val l = ledger()
        val chosen = l.forAnswer(goal, answer)
        assertTrue(chosen.any { "6300" in it.text } && chosen.any { "5464" in it.text })
        // The chosen ones are in the order read; of the unrelated ones only the most recently read is kept
        assertEquals(chosen.sortedBy { it.step }, chosen)
        assertEquals(listOf(2, 4, 24), chosen.map { it.step })
        assertEquals(true, Grounding.check(goal, answer, chosen.map { it.text }).found)
        // What goes to the verifier model is an excerpt: the total characters have a cap, and the lines holding the answer's facts are all there
        val shown = Verifier.excerpts(goal, answer, chosen, EvidenceLedger.EXCERPT_CHARS)
        assertTrue(shown.sumOf { it.text.length } <= EvidenceLedger.EXCERPT_CHARS)
        assertTrue(shown.any { "Yangtze has a total length of 6300 kilometres" in it.text } && shown.any { "Yellow River has a total length of 5464 kilometres" in it.text })
    }

    @Test fun verifierPassesOnPagesReadLongAgo() = runTest {
        val m = FakeModel(reply(pass))
        val e = Evidence(freshOf(filler(20)), null, ledger(), listOf("Step 24 web_observe() took effect"), protected = false)
        val v = Verifier(m, null).verify(goal, criteria, answer, e)
        assertEquals(Verdict.Pass, v.verdict)
        val body = (m.requests.single().single().parts.single() as Part.Text).text
        // With its origin: which step, which kind of source, which web address
        assertTrue(body, "\"step\":2" in body && "\"kind\":\"read\"" in body && "wiki.example.com" in body)
    }

    // The ledger can only vouch for what was read: a number in the answer that was never read cannot be vouched for however much is picked
    @Test fun ledgerCannotVouchForWhatWasNeverRead() = runTest {
        val wrong = "The Yangtze is longer: Yangtze 6397 kilometres, Yellow River 5464 kilometres\nBasis: “Yangtze has a total length of 6397 kilometres” “Yellow River has a total length of 5464 kilometres”"
        val l = ledger()
        assertFalse(l.forAnswer(goal, wrong).any { "6397" in it.text })
        val v = Verifier(FakeModel(reply(pass)), null).verify(goal, criteria, wrong,
            Evidence(freshOf(filler(20)), null, l, emptyList(), protected = false))
        assertEquals(Verdict.CannotVerify, v.verdict)
        assertEquals(Verifier.NOT_IN_READS, v.reason)
        assertTrue(v.notFound.toString(), v.notFound.any { "6397" in it })
        assertFalse(Checks.grounded(wrong, l.forAnswer(goal, wrong).map { it.text }, 2, goal))
    }

    // Text the assistant typed into an input field itself (echo) cannot vouch for the answer
    @Test fun typedEchoCannotVouch() = runTest {
        val l = EvidenceLedger().apply {
            noteTyped("Yangtze 6300 kilometres")
            add(3, ObsKind.Read, "com.example.search", 1, "Current app:com.example.search\nYangtze 6300 kilometres\nNo relevant results found")
        }
        assertFalse(l.forAnswer(goal, answer).any { "6300" in it.text })
        val v = Verifier(FakeModel(reply(pass)), null).verify(goal, criteria, answer, Evidence(freshOf(""), null, l, emptyList(), protected = false))
        assertEquals(Verdict.CannotVerify, v.verdict)
    }

    // Redacted before entering the ledger: keys and one-time codes do not keep their original text, so they cannot be vouched for
    @Test fun secretsAndCodesAreRedactedBeforeTheyEnter() {
        val key = "sk-" + "a".repeat(30)
        val l = EvidenceLedger().apply { add(1, ObsKind.Read, null, 1, "SMS: Your verification code is 482913, valid for 5 minutes\nKey $key") }
        val t = l.all.single().text
        assertFalse(t, "482913" in t || key in t)
        assertTrue(t, "code is ${Redactor.MASK}" in t)
        assertFalse(Grounding.check("What is my verification code", "The verification code is 482913", l.forAnswer("What is my verification code", "The verification code is 482913").map { it.text }).found == true)
    }

    @Test fun boundedByTotalSizeOldestFirstAndDeduplicated() {
        val l = EvidenceLedger(capChars = 10_000)
        val filler = "lorem ipsum ".repeat(250)
        for (i in 1..5) l.add(i, ObsKind.Read, null, i.toLong(), "Screen ${i}\n" + filler)
        assertEquals(listOf(3, 4, 5), l.all.map { it.step })
        // The same original text is kept only once, the latest, and its origin is updated
        l.add(9, ObsKind.Read, null, 9, "Screen 4\n" + filler)
        assertEquals(listOf(3, 5, 9), l.all.map { it.step })
        assertEquals(9L, l.all.last().atMs)
    }

    // The evaluation's check and the verifier's backstop get evidence from the same record with the same picking: both see the same answer the same way
    @Test fun evalAndVerifierReadTheSameLedger() {
        fun page(step: Int, url: String, text: String) =
            RunEvent.ToolResult(step.toLong(), step, "web_read_page", """{"ok":true,"url":"$url","text":"$text"}""", null, null)
        val events = listOf(RunEvent.TaskStarted(0, goal, "m")) +
            page(2, "https://wiki.example.com/cj", "Yangtze has a total length of 6300 kilometres") + page(4, "https://wiki.example.com/hh", "Yellow River has a total length of 5464 kilometres") +
            (1..8).map { page(4 + it, "https://news.example.com/$it", "Unrelated news text, article $it") } +
            RunEvent.ModelReply(30, 13, "", "finish", """{"answer":${kotlinx.serialization.json.JsonPrimitive(answer)}}""", null, null, null) +
            RunEvent.Verifier(31, "pass", "{}", 13)
        val (v, f) = RecordedVerifications.pairs(events).single()
        for ((a, ok) in listOf(answer to true, answer.replace("6300", "6397") to false)) {
            val forVerifier = RecordedVerifications.ledgerSources(events, v, f, goal, a)
            val forEval = RunFacts.evidence(events, RECORDED_TOOLS, goal, a)
            assertEquals(a, ok, Grounding.check(goal, a, forVerifier).found == true)
            assertEquals(a, ok, Checks.grounded(a, forEval, 2, goal))
        }
    }

    // ---------- Which thing a value belongs to: the verifier model judges, the code makes sure it can see the origin ----------

    private val shopGoal = "How much is the Huawei Band 9"
    private fun shop(): EvidenceLedger = EvidenceLedger().apply {
        add(2, ObsKind.Read, "https://shop.example.com/a", 1, "Web page text\nXiaomi Band 9\nPrice $299", title = "Xiaomi Band 9")
        add(6, ObsKind.Read, "https://shop.example.com/b", 2, "Web page text\nHuawei Band 9\nPrice $399", title = "Huawei Band 9")
    }
    private val shopCriteria = Criteria(listOf("The answer gives the price of the Huawei Band 9"), "read", fallback = false)
    private val shopPass = """{"checks": [{"criterion": "The answer gives the price of the Huawei Band 9", "status": "met", "quote": "$299"}], "verdict": "pass", "reason": "Yes"}"""
    private val shopUnmet = """{"checks": [{"criterion": "The answer gives the price of the Huawei Band 9", "status": "unmet", "quote": "$299"}], "verdict": "fail", "reason": "$299 is from the Xiaomi Band 9 page"}"""

    /** The ledger entries (JSON) handed to the verifier model. */
    private fun shownLedger(m: FakeModel) = (m.requests.single().single().parts.first() as Part.Text).text
        .let { kotlinx.serialization.json.Json.parseToJsonElement(it.substring(it.indexOf('{'))) }
        .let { (it as kotlinx.serialization.json.JsonObject)["ledger"] as kotlinx.serialization.json.JsonArray }
        .map { e -> (e as kotlinx.serialization.json.JsonObject).mapValues { (it.value as kotlinx.serialization.json.JsonPrimitive).content } }

    // Counter-example: the $299 on page A is said to be B's price. The code only checks the literal text ($299 was really read), and whose it is is for the verifier model to judge:
    // it gets the origin of both pages (web address, title, step) and the price line, and the prompt spells out the rule
    @Test fun valueFromAnotherPageIsTheModelsCallWithProvenance() = runTest {
        val wrong = "The Huawei Band 9 costs $299.\nBasis: “$299”"
        assertEquals(true, Grounding.check(shopGoal, wrong, shop().forAnswer(shopGoal, wrong).map { it.text }).found)
        val m = FakeModel(reply(shopUnmet))
        val v = Verifier(m, null).verify(shopGoal, shopCriteria, wrong, Evidence(freshOf("Page title: Huawei Band 9\nPrice $399"), null, shop(), emptyList(), protected = false))
        assertEquals(Verdict.Fail, v.verdict)
        val shown = shownLedger(m)
        val a = shown.single { it["where"] == "https://shop.example.com/a" }
        assertEquals("Xiaomi Band 9", a["title"]); assertEquals("2", a["step"]); assertTrue(a["text"]!!, "Xiaomi Band 9\nPrice $299" in a["text"]!!)
        // The page read later (the thing the answer speaks of) is also there
        assertTrue(shown.toString(), shown.any { it["title"] == "Huawei Band 9" && "$399" in it["text"]!! })
        assertTrue(Verifier.PROMPT, "A value must belong to the thing the answer is about" in Verifier.PROMPT && "where and title" in Verifier.PROMPT && "another line on the same page" in Verifier.PROMPT)
        // A correct answer: both the code and the model let it through
        val right = "The Huawei Band 9 costs $399.\nBasis: “$399”"
        val ok = Verifier(FakeModel(reply(shopPass.replace("299", "399"))), null).verify(shopGoal, shopCriteria, right,
            Evidence(freshOf("Page title: Huawei Band 9\nPrice $399"), null, shop(), emptyList(), protected = false))
        assertEquals(Verdict.Pass, ok.verdict)
        assertTrue(Checks.grounded(right, shop().forAnswer(shopGoal, right).map { it.text }, 1, shopGoal))
    }

    // ---------- Entries that must be seen ----------

    // A later read of the same page may contradict the answer: the latest read of that page is always handed to the verifier
    @Test fun latestReadOfTheAnswersPlaceIsAlwaysIncluded() {
        val l = EvidenceLedger().apply {
            add(2, ObsKind.Read, "https://shop.example.com/b", 1, "Page title: Huawei Band 9\nPrice $299")
            for (i in 3..20) add(i, ObsKind.Read, "https://news.example.com/$i", 2, filler(i))
            add(21, ObsKind.Read, "https://shop.example.com/b", 3, "Page title: Huawei Band 9\nPrice $399 (price adjusted)")
            for (i in 22..24) add(i, ObsKind.Read, "https://news.example.com/$i", 4, filler(i))
        }
        val chosen = l.forAnswer(shopGoal, "The Huawei Band 9 costs $299\nBasis: “$299”")
        assertEquals(listOf(2, 21, 24), chosen.map { it.step })
    }

    // ---------- Input echo is judged by the control ----------

    @Test fun echoIsJudgedByTheFieldNotTheText() {
        val l = EvidenceLedger().apply {
            noteTyped("Yangtze length")
            // The input field has focus: the text in the field and suggestion lines starting with it do not count
            add(3, ObsKind.Read, "com.example.search", 1, "Yangtze length\nYangtze length is 6300 kilometres\nYangtze length compared with the Yellow River", inputs = listOf("Yangtze length"), focused = "Yangtze length")
            // Results page: the text in the field does not count, a result title equal to the search term still does
            add(5, ObsKind.Read, "com.example.search", 2, "Yangtze length\nYangtze length\nTotal length 6211 kilometres", inputs = listOf("Yangtze length"))
        }
        val texts = l.forAnswer("How long is the Yangtze", "Yangtze length 6211 kilometres").associate { it.step to it.text }
        assertFalse(texts.toString(), texts[3].orEmpty().contains("6300"))
        assertEquals("Yangtze length\nTotal length 6211 kilometres", texts[5])
        // A number that is only in the field cannot be vouched for
        assertFalse(Grounding.check("How long is the Yangtze", "The Yangtze is 6300 kilometres long", l.forAnswer("How long is the Yangtze", "The Yangtze is 6300 kilometres long").map { it.text }).found == true)
    }

    // ---------- Redaction ----------

    @Test fun codesNearCodeWordsAreMaskedInEitherDirection() {
        for (raw in listOf("verification code 4 8 2 9 1 3, valid for 5 minutes", "482913 is your login verification code", "SMS code: 4829", "Your OTP is 7712-3390")) {
            val t = Redactor.evidence(raw)
            assertFalse(t, Regex("\\d(?:[ \\-]?\\d){3,}").containsMatchIn(t))
        }
        // Numbers not near such words are left as they are
        assertEquals("Price ¥2026, stock 1288 items", Redactor.evidence("Price ¥2026, stock 1288 items"))
    }

    // Text the user filled into an input field during a takeover is not kept; what the assistant typed is kept as usual
    @Test fun fieldsFilledByTheUserDuringTakeoverAreNotKept() {
        val l = EvidenceLedger().apply {
            noteTyped("Beijing")
            noteTakeover()
            add(9, ObsKind.Read, "com.example.app", 1, "Phone number\n13800138000\nBeijing\nLogged in", inputs = listOf("13800138000", "Beijing"))
        }
        assertEquals("Phone number\nBeijing\nLogged in", l.all.single().text)
    }

    // ---------- What the assistant wrote itself does not vouch ----------

    @Test fun agentAuthoredOutputCannotVouch() {
        fun reply(step: Int, tool: String, args: String) = RunEvent.ModelReply(step.toLong(), step, "", tool, args, null, null, null)
        fun result(step: Int, tool: String, json: String) = RunEvent.ToolResult(step.toLong(), step, tool, json, null, null)
        val events = listOf(
            reply(1, "run_command", """{"command":"echo 6300"}"""), result(1, "run_command", """{"ok":true,"exitCode":0,"output":"6300\n"}"""),
            reply(2, "write_file", """{"path":"out/a.txt","content":"Yellow River 5464 kilometres"}"""),
            result(2, "write_file", """{"ok":true,"path":"/workspace/out/a.txt","bytesWritten":20,"size":20}"""),
            reply(3, "read_file", """{"path":"out/a.txt"}"""), result(3, "read_file", """{"ok":true,"path":"/workspace/out/a.txt","content":"Yellow River 5464 kilometres"}"""),
        )
        val texts = RunFacts.ledger(events, RECORDED_TOOLS).all.joinToString("\n") { it.text }
        assertFalse(texts, "6300" in texts.replace("Exit status 0", "") || "5464" in texts)
        assertTrue(texts, "/workspace/out/a.txt" in texts)
    }

    // ---------- Which thing a value belongs to (continued): the excerpt handed to the verifier model keeps the lines with the name and the value ----------

    // Two pages of one native app (same package name) one after the other: the origin has the step, and each page's own name and price are there
    @Test fun nativeAppPagesAcrossStepsKeepTheirSteps() = runTest {
        val l = EvidenceLedger().apply {
            add(5, ObsKind.Read, "com.example.shop", 1, "Current app:com.example.shop\nXiaomi Band 9\nPrice $299")
            add(7, ObsKind.Read, "com.example.shop", 2, "Current app:com.example.shop\nHuawei Band 9\nPrice $399")
        }
        val fresh = "Current app:com.example.shop\nHuawei Band 9\nPrice $399"
        val wrong = "The Huawei Band 9 costs $299.\nBasis: “$299”"
        val m = FakeModel(reply(shopUnmet))
        assertEquals(Verdict.Fail, Verifier(m, null).verify(shopGoal, shopCriteria, wrong, Evidence(freshOf(fresh), null, l, emptyList(), protected = false)).verdict)
        val shown = shownLedger(m)
        assertTrue(shown.toString(), shown.any { it["step"] == "5" && "Xiaomi Band 9\nPrice $299" in it["text"]!! })
        assertTrue(shown.toString(), shown.any { it["step"] == "7" && "Huawei Band 9\nPrice $399" in it["text"]!! })
    }

    // Two rows on one screen, weather listed by city: when a long page is given only as an excerpt, the matched value is kept together with the names around it
    @Test fun excerptKeepsTheRowAroundEachValue() {
        val rows = (1..300).joinToString("\n") { "Unrelated line $it" }
        val page = "Web page text\n$rows\nXiaomi Band 9\n$299\nHuawei Band 9\n$399\n$rows"
        val e = obs(3, ObsKind.Read, "https://shop.example.com/list", page)
        val shown = Verifier.excerpts("How much are the Xiaomi Band 9 and the Huawei Band 9", "Huawei Band 9 $299\nBasis: “$299”", listOf(e), 2_000).single().text
        assertTrue(shown, shown.length < 2_000 && "Xiaomi Band 9\n$299\nHuawei Band 9" in shown && "lines omitted]" in shown)
        val cities = "Tomorrow\nBeijing light rain 12℃/9℃\nShanghai overcast 23℃/17℃\nGuangzhou cloudy 30℃/20℃\n" + rows
        val c = Verifier.excerpts("Highest temperatures in Beijing, Shanghai and Guangzhou tomorrow", "Beijing: high 23℃\nBasis: city list", listOf(e.copy(text = cities)), 2_000).single().text
        assertTrue(c, "Beijing light rain 12℃/9℃\nShanghai overcast 23℃/17℃" in c)
        // With one page per city, the page's own title goes to the verifier model
        val l = EvidenceLedger().apply {
            add(2, ObsKind.Read, "https://weather.example.com/bj", 1, "25th (tomorrow) Light rain 12℃/9℃", title = "Beijing weather forecast")
            add(4, ObsKind.Read, "https://weather.example.com/sh", 2, "25th (tomorrow) Overcast 23℃/17℃", title = "Shanghai weather forecast")
        }
        val chosen = l.forAnswer("Highest temperatures in Beijing and Shanghai tomorrow", "Beijing: high 23℃\nShanghai: high 12℃\nBasis: city forecast pages")
        assertEquals(listOf("Beijing weather forecast", "Shanghai weather forecast"), chosen.map { it.title })
    }

    // None is dropped: when many long entries hold facts from the answer, each is shortened, but every one is there, and the matching lines are there
    @Test fun excerptsNeverDropAnEntryWithAClaim() {
        val filler = "lorem ipsum ".repeat(250)
        val entries = (1..20).map { i -> obs(i, ObsKind.Read, "https://x.example.com/$i", filler + "\nPrice ${1000 + i} dollars\n" + filler) }
        val answer = (1..20).joinToString(",") { "${1000 + it} dollars" }
        val shown = Verifier.excerpts("", answer, entries, EvidenceLedger.EXCERPT_CHARS)
        assertEquals(20, shown.size)
        assertTrue(shown.sumOf { it.text.length } <= 20 * EvidenceLedger.MIN_EXCERPT + 20 * 40)
        for (i in 1..20) assertTrue(shown[i - 1].text, "Price ${1000 + i} dollars" in shown[i - 1].text)
    }

    // Unknown units are each their own dimension: ¥5 + $3 = 8 does not count
    @Test fun unknownUnitsAreTheirOwnDimension() {
        val a = "Total 8: ¥5 + $3 = 8\nBasis: “¥5” “$3”"
        assertFalse(Grounding.check("", a, listOf("Ticket ¥5", "Drink $3")).found == true)
        assertTrue(Grounding.check("", "Total ¥8: ¥5 + ¥3 = ¥8\nBasis: “Ticket ¥5” “Drink ¥3”", listOf("Ticket ¥5", "Drink ¥3")).found == true)
    }

    // Code masking spares numbers with a unit, a year or a currency
    @Test fun codeMaskingSparesQuantities() {
        assertEquals("SMS: 2026 ¥1288 bill, 3000 USD total", Redactor.evidence("SMS: 2026 ¥1288 bill, 3000 USD total"))
        assertFalse(Redactor.evidence("SMS verification code 7712").contains("7712"))
    }
}

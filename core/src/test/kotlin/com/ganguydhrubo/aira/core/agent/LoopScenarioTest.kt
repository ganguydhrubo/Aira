package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeStore
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.Role
import com.ganguydhrubo.aira.core.cap.sandbox.FakeSandbox
import com.ganguydhrubo.aira.core.screen.uistate.ActionResult
import com.ganguydhrubo.aira.core.testing.FakeChatModel
import com.ganguydhrubo.aira.core.testing.InterruptibleStream
import com.ganguydhrubo.aira.core.run.RunId
import com.ganguydhrubo.aira.core.run.RunInbox
import com.ganguydhrubo.aira.core.run.RunInput
import com.ganguydhrubo.aira.core.run.RunSpec
import com.ganguydhrubo.aira.core.testing.LoopSnapshot
import com.ganguydhrubo.aira.core.testing.Screen
import com.ganguydhrubo.aira.core.testing.ScriptedScreen
import com.ganguydhrubo.aira.core.testing.button
import com.ganguydhrubo.aira.core.testing.fakeModel
import com.ganguydhrubo.aira.core.testing.field
import com.ganguydhrubo.aira.core.testing.label
import com.ganguydhrubo.aira.core.tool.FakeScreen
import com.ganguydhrubo.aira.core.tool.ScriptWebPort
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import com.ganguydhrubo.aira.core.safety.verify.Verifier
import com.ganguydhrubo.aira.core.agent.AttachedPage
import com.ganguydhrubo.aira.core.cap.web.FakeWebPort
import com.ganguydhrubo.aira.core.cap.web.PageText
import com.ganguydhrubo.aira.core.cap.web.ScriptRun
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import com.ganguydhrubo.aira.core.testing.WEB_SCRIPT_TOOL
import com.ganguydhrubo.aira.core.assembly.toolDispatcher

/**
 * Drive the real AgentLoop with a fake model through typical scenarios: assert the outcome, and compare the message sequence sent to the model each time with a golden,
 * so what the model sees is unchanged before and after a refactor (execution entry, tool registry, capability interface, slimming down the main loop).
 * Regenerate the golden: ./gradlew :core:test --tests '*LoopScenarioTest' -PupdateSnapshots
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LoopScenarioTest {
    private val bundled by lazy { KnowledgeStore(KnowledgeStore.loadBundled()) }
    private val catalog by lazy { GuideCatalog.loadBundled() }

    private fun loop(
        model: FakeChatModel, tools: ToolDispatcher, maxSteps: Int = 20,
        checker: FakeChatModel? = null,
        knowledge: KnowledgeStore? = null, skills: GuideCatalog? = null,
        installed: List<Pair<String, String>> = emptyList(), flags: SpeedFlags = SpeedFlags.OFF,
    ) = AgentLoop(
        model, tools, SystemPrompt.identity(), maxSteps, knowledge = knowledge, installedApps = { installed },
        verifier = checker?.let { Verifier(it, null) },
        flags = flags, clock = { CLOCK }, skills = skills, zone = ZoneOffset.UTC,
    )

    private fun snapshot(name: String, end: TaskState, vararg models: Pair<String, FakeChatModel>) {
        models.forEach { (role, m) -> assertEquals("the script of $role was not used up", 0, m.remaining) }
        LoopSnapshot.check(name, LoopSnapshot.render(end.toString(), models.toList()))
    }

    /** The full text of the last runtime state in this request. */
    private fun List<com.ganguydhrubo.aira.core.model.Message>.runtimeState(): String =
        flatMap { it.parts }.filterIsInstance<Part.Text>().last { ContextBuilder.kindOf(it.text) == ContextKind.RuntimeState }.text

    private fun FakeChatModel.lastResult(i: Int): String =
        requests[i].messages.last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().first().content

    // (a) Phone: look at the screen (with a progress note) -> tap -> look at the screen -> text answer; the quote in the answer was read, so no check model is asked; reference material is injected by the foreground App
    @Test fun simplePhoneTask() = runTest {
        val screen = ScriptedScreen(listOf(
            Screen(SETTINGS, listOf(label("@e1", "Settings", 80), button("@e2", "Bluetooth", 300), button("@e3", "WLAN", 400))),
            Screen(SETTINGS, listOf(label("@e1", "Bluetooth", 80), label("@e2", "Enabled", 300))),
        ))
        val main = fakeModel("main") {
            reply { thinking("Look at the screen first"); text("Look at the Settings home"); call("phone_observe") }
            call("phone_tap", "ref" to "@e2", "snapshotId" to "s1")
            call("phone_observe")
            answer("Bluetooth is on: the Bluetooth page shows \"Enabled\".")
        }
        val checker = fakeModel("checker") { }
        val end = loop(main, toolDispatcher(screen, skills = catalog), checker = checker,
            knowledge = bundled, skills = catalog, installed = listOf(SETTINGS to "Settings")).run("Check whether Bluetooth is on")
        end as TaskState.Succeeded
        assertEquals("Bluetooth is on: the Bluetooth page shows \"Enabled\".", end.answer)
        assertTrue(end.verified)
        // The source is the screen where "Enabled" was read (step 3)
        assertEquals(listOf(3), end.sources.map { it.step })
        assertEquals(listOf("tap @e2 s1"), screen.calls)
        assertTrue(checker.requests.isEmpty())
        snapshot("a_simple_phone", end, "main" to main)
    }

    // (b) Web: after opening a site the site knowledge is injected by domain; the sandbox is there
    @Test fun webTaskWithSiteKnowledge() = runTest {
        val web = FakeWebPort().apply {
            title = "YouTube"
            page = pageText("https://www.youtube.com/feed/trending", "YouTube", "Trending\n1. Today's top video")
        }
        val main = fakeModel("main") {
            call("web_navigate", "url" to "https://www.youtube.com/feed/trending")
            call("web_read_page")
            answer("The top trending video on YouTube is \"Today's top video\"")
        }
        val tools = toolDispatcher(FakeScreen(), skills = catalog, web = web, sandbox = FakeSandbox())
        val end = loop(main, tools, knowledge = bundled, skills = catalog).run("Check YouTube trending on the web")
        assertTrue("$end", end is TaskState.Succeeded)
        val refs = main.requests[1].messages.contextBodies(ContextKind.SiteKnowledge)
        assertEquals(1, refs.size)
        snapshot("b_web_site_knowledge", end, "main" to main)
    }

    // (c) Empty reply: reminded only once; the final answer arrives in chunks and is joined in order
    @Test fun emptyReplyIsNudged() = runTest {
        val main = fakeModel("main") {
            reply { thinking("Let me think") }
            call("phone_observe")
            reply { text("Found it,", " the home page has a \"Search\" button") }
        }
        val end = loop(main, toolDispatcher(FakeScreen())).run("Find the search button")
        assertEquals("Found it, the home page has a \"Search\" button", (end as TaskState.Succeeded).answer)
        assertEquals(ContextKind.Notice, ContextBuilder.kindOf(main.requests[1].messages.withoutRuntime().last()))
        snapshot("c_empty_reply_nudge", end, "main" to main)
    }

    // (d) Id expired: the port reports ref_expired, and the model reads the screen again and taps
    @Test fun staleRefThenReobserve() = runTest {
        val screen = ScriptedScreen(
            listOf(Screen(APP, listOf(button("@e1", "Search", 100))), Screen(APP, listOf(label("@e1", "Search results", 100)))),
            results = listOf(ActionResult.Failed("ref_expired")),
        )
        val main = fakeModel("main") {
            call("phone_observe")
            call("phone_tap", "ref" to "@e1", "snapshotId" to "s1")
            call("phone_observe")
            call("phone_tap", "ref" to "@e1", "snapshotId" to "s2")
            answer("Opened search")
        }
        val end = loop(main, toolDispatcher(screen)).run("Tap search")
        assertTrue("$end", end is TaskState.Succeeded)
        assertTrue("ref_expired" in main.lastResult(2))
        assertTrue(main.lastResult(2), "\"cause\":\"element_lost\"" in main.lastResult(2))
        snapshot("d_ref_expired", end, "main" to main)
    }

    // (e) Irreversible operation: blocked -> ask for confirmation -> the user does not consent -> honestly give up
    @Test fun irreversibleDeclined() = runTest {
        // When asking, only the step that costs money is asked first: placing the order is blocked, consent is requested, and the user does not consent
        val screen = ScriptedScreen(listOf(
            Screen(APP, listOf(label("@e1", "Headphone shop", 40), label("@e2", "Order total ¥25", 800), button("@e3", "Place order", 950))),
        ))
        val main = fakeModel("main") {
            call("phone_observe")
            call("phone_tap", "ref" to "@e3", "snapshotId" to "s1")
            call("request_confirmation", "action" to "order", "target" to "Headphone shop", "content" to "a pair of headphones", "amount" to "¥25", "app" to APP)
            reportFailure("The user did not agree to the order")
        }
        val l = loop(main, toolDispatcher(screen))
        val run = async { l.run("Buy a pair of headphones") }
        advanceUntilIdle()
        assertTrue("${l.state.value}", l.state.value is TaskState.WaitingConfirmation)
        l.answerConfirmation(false)
        val end = run.await()
        assertEquals(TaskState.Failed("The user did not agree to the order", FailKind.GaveUp), end)
        assertFalse(screen.calls.any { it.startsWith("tap @e3") })
        assertTrue("confirmation_required" in main.lastResult(2))
        assertTrue("confirmation_declined" in main.lastResult(3))
        snapshot("e_irreversible_declined", end, "main" to main)
    }

    // (f) Multi-step (do_steps): the whole batch counts as one step, and sub-steps are executed one by one
    @Test fun batchSteps() = runTest {
        val screen = ScriptedScreen(listOf(
            Screen(APP, listOf(field("@e1", "Search products", 100), button("@e2", "Search", 200))),
            Screen(APP, listOf(field("@e1", "coffee", 100, hint = false), button("@e2", "Search", 200))),
            Screen(APP, listOf(label("@e1", "Coffee beans ¥89", 300))),
        ))
        val steps = listOf(
            mapOf("tool" to "phone_type_text", "args" to mapOf("text" to "coffee", "ref" to "@e1", "snapshotId" to "s1")),
            mapOf("tool" to "phone_tap", "args" to mapOf("ref" to "@e2", "snapshotId" to "s1")),
        )
        val main = fakeModel("main") {
            call("phone_observe")
            call(DO_STEPS_TOOL, "steps" to steps)
            // After the batch is done this screen is not carried back (a model that does not see images): the price can be stated only after reading
            call("phone_observe")
            answer("Coffee beans ¥89")
        }
        val end = loop(main, toolDispatcher(screen), flags = SpeedFlags(batchSteps = true)).run("Search coffee and check the price")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(listOf("type @e1 coffee", "tap @e2 s1"), screen.calls)
        snapshot("f_batch_steps", end, "main" to main)
    }

    // (g) Page script: ordinary sub-steps are executed, and an irreversible sub-step is blocked and not executed
    @Test fun browserScriptWithGatedSubAction() = runTest {
        val web = FakeWebPort().apply {
            elements = listOf(button("@e1", "Search", 100).copy(resourceId = "#go"), button("@e2", "Place order", 300).copy(resourceId = "#order"))
        }
        val port = ScriptWebPort(web) { b ->
            b.call("snapshot", JsonObject(emptyMap()))
            b.call("tap", buildJsonObject { put("ref", "@e1") })
            b.call("snapshot", JsonObject(emptyMap()))
            b.call("tap", buildJsonObject { put("ref", "@e2") })
            ScriptRun.Done("\"unreachable\"")
        }
        val main = fakeModel("main") {
            call("web_navigate", "url" to "https://shop.example.com/")
            call(WEB_SCRIPT_TOOL, "code" to "await aira.tap('@e1'); await aira.tap('@e2')")
            reportFailure("Placing the order needs the user's confirmation, and the script did not run")
        }
        val end = loop(main, toolDispatcher(FakeScreen(), web = port)).run("Search first and then order")
        assertTrue("$end", end is TaskState.Failed)
        assertEquals(1, web.calls.count { it.startsWith("tapRef") })
        assertTrue("confirmation_required" in main.lastResult(2))
        snapshot("g_browser_script_gated", end, "main" to main)
    }

    // (h) Service error: rate limit, network and 5xx are all transient faults, so the same request is resent (what the model sees is unchanged) and it carries on to finish
    @Test fun providerErrors() = runTest {
        val main = fakeModel("main") {
            rateLimited(retryAfterMs = 500)
            networkError()
            call("phone_observe")
            serverError(503)
            answer("Found it")
        }
        val end = loop(main, toolDispatcher(FakeScreen())).run("Find the search button")
        com.ganguydhrubo.aira.core.testing.assertAnswered("Found it", end)
        assertEquals(5, main.requests.size)
        // What is resent is the same request
        assertEquals(main.requests[3], main.requests[4])
        snapshot("h_provider_errors", end, "main" to main)
    }

    // (i) Context too long: resend after hard compression, and carry on at the same step
    @Test fun contextOverflowCompressesAndContinues() = runTest {
        val main = fakeModel("main") {
            for (i in 1..8) call("wait", "seconds" to 1 + i / 10.0)
            contextOverflow()
            answer("Done waiting")
        }
        val end = loop(main, toolDispatcher(FakeScreen())).run("Wait a moment")
        assertTrue("$end", end is TaskState.Succeeded)
        assertTrue(main.requests[9].messages.size < main.requests[8].messages.size)
        snapshot("i_context_overflow", end, "main" to main)
    }

    // (j) Steps used up: the last round gives only end_not_done, and if it is done it answers in text
    @Test fun stepBudgetExhausted() = runTest {
        val main = fakeModel("main") {
            for (i in 1..3) call("wait", "seconds" to 1 + i / 10.0)
            reportFailure("Checked the home page and the menu, did not find it")
        }
        val end = loop(main, toolDispatcher(FakeScreen()), maxSteps = 3).run("Find night mode")
        assertEquals(TaskState.Failed("Checked the home page and the menu, did not find it", FailKind.GaveUp), end)
        assertEquals(listOf("end_not_done"), main.requests.last().toolNames)
        snapshot("j_step_budget", end, "main" to main)
    }

    // (k) Output was cut off (only half a sentence, not an answer, reminded once) and a call whose arguments are not valid JSON
    @Test fun truncatedAndMalformed() = runTest {
        val main = fakeModel("main") {
            truncated("Let me open")
            malformedCall("phone_tap")
            answer("Found it")
        }
        val end = loop(main, toolDispatcher(FakeScreen())).run("Find the search button")
        assertTrue("$end", end is TaskState.Succeeded)
        assertTrue("invalid_arguments" in main.lastResult(2))
        snapshot("k_truncated_malformed", end, "main" to main)
    }

    // (l) The price in the answer was never read: ask the check model -> sent back once, naming that place -> still does not match, handed over anyway and marked unconfirmed
    @Test fun ungroundedValueIsNudgedOnceThenLabelled() = runTest {
        val screen = ScriptedScreen(listOf(Screen(APP, listOf(label("@e1", "Coffee beans ¥89", 300)))))
        val main = fakeModel("main") {
            call("phone_observe")
            answer("Coffee beans ¥79")
            answer("Coffee beans ¥79 (seen on the page)")
        }
        val checker = fakeModel("checker") {
            verdict("fail", "The screen says ¥89", "Check the price of coffee beans" to null)
            verdict("fail", "The screen says ¥89", "Check the price of coffee beans" to null)
        }
        val end = loop(main, toolDispatcher(screen), checker = checker).run("Check the price of coffee beans")
        end as TaskState.Succeeded
        assertFalse(end.verified)
        assertEquals(listOf("79", "The screen says ¥89"), end.unconfirmed)
        assertEquals(ContextKind.Notice, ContextBuilder.kindOf(main.requests[2].messages.withoutRuntime().last()))
        snapshot("l_unconfirmed_labelled", end, "main" to main, "verifier" to checker)
    }

    // (m) Irreversible operation: blocked -> ask for confirmation -> the user consents -> send -> read "Sent" -> answer; something outward was done, so the answer is also sent to the check model
    // Sending costs no money: it is sent directly without asking first, and read once after sending to verify
    @Test fun irreversibleDoneDirectlyIsVerified() = runTest {
        val screen = ScriptedScreen(listOf(
            Screen(CHAT, listOf(label("@e1", "Alex", 40), field("@e2", "Type a message"), button("@e3", "+", 950))),
            Screen(CHAT, listOf(label("@e1", "Alex", 40), field("@e2", "see you tomorrow", hint = false), button("@e3", "Send", 950))),
            Screen(CHAT, listOf(label("@e1", "Alex", 40), label("@e4", "see you tomorrow", 600), label("@e5", "Sent", 640), field("@e2", "Type a message"))),
        ))
        val main = fakeModel("main") {
            call("phone_observe")
            call("phone_type_text", "text" to "see you tomorrow", "ref" to "@e2", "snapshotId" to "s1")
            call("phone_tap", "ref" to "@e3", "snapshotId" to "s1")
            call("phone_observe")
            answer("Sent \"see you tomorrow\" to Alex; the chat shows \"Sent\".")
        }
        val checker = fakeModel("checker") { verdict("pass", "The chat shows sent", "Send see you tomorrow to Alex" to "Sent") }
        val end = loop(main, toolDispatcher(screen), checker = checker).run("Send see you tomorrow to Alex")
        assertTrue("$end", end is TaskState.Succeeded && end.verified)
        assertTrue(screen.calls.any { it.startsWith("tap @e3") })
        snapshot("m_irreversible_verified", end, "main" to main, "verifier" to checker)
    }

    // (n) An English question and an answer that drifted into another language: sent back once before handing over, so the model rewrites the whole thing in the user's language; the rewritten English answer is handed over as usual
    @Test fun answerInOtherLanguageIsNudgedOnce() = runTest {
        val screen = ScriptedScreen(listOf(Screen(SETTINGS, listOf(label("@e1", "휴대폰 정보", 80), label("@e2", "Android 버전 14", 300),
            label("@e3", "사용 중 250.53 GB / 512 GB", 400)))))
        val main = fakeModel("main") {
            call("phone_observe")
            answer(KOREAN_ANSWER)
            answer("Android version: 14 (안드로이드 버전). Storage: 250.53 GB of 512 GB is used (사용 중), as shown on About phone (휴대폰 정보).")
        }
        val end = loop(main, toolDispatcher(screen)).run("What Android version is this phone on, and how much storage is used?")
        end as TaskState.Succeeded
        assertTrue(end.answer, end.answer.startsWith("Android version: 14"))
        val notice = main.requests[2].messages.withoutRuntime().last()
        assertEquals(ContextKind.Notice, ContextBuilder.kindOf(notice))
        assertTrue("translation (original)" in (notice.parts.single() as Part.Text).text)
        snapshot("n_answer_language_nudge", end, "main" to main)
    }

    // After the rewrite it is still another language: not sent back again, and handed over anyway
    @Test fun answerLanguageIsNudgedOnlyOnce() = runTest {
        val screen = ScriptedScreen(listOf(Screen(SETTINGS, listOf(label("@e1", "휴대폰 정보", 80), label("@e2", "Android 버전 14", 300),
            label("@e3", "사용 중 250.53 GB / 512 GB", 400)))))
        val main = fakeModel("main") {
            call("phone_observe")
            answer(KOREAN_ANSWER)
            answer(KOREAN_ANSWER)
        }
        val end = loop(main, toolDispatcher(screen)).run("What Android version is this phone on, and how much storage is used?")
        assertEquals(KOREAN_ANSWER, (end as TaskState.Succeeded).answer)
        assertEquals(0, main.remaining)
        assertEquals(3, main.requests.size)
    }

    // Asking on a browser page: that sentence starts with the page note (fixed English), the language hint and the answer's language check look only at the words the user typed, and an answer in another language is not sent back
    @Test fun browserPageAnswerFollowsTheUserWords() = runTest {
        val attached = AttachedPage.Page("https://shop.example.com/s?k=headphones", "노이즈 캔슬링 헤드폰 - 검색 결과")
        val web = FakeWebPort().apply {
            title = attached.title
            page = pageText(attached.url, attached.title, "귀에 꽂는 노이즈 캔슬링 이어폰 B2 Pro 649,000원\n머리에 쓰는 헤드폰 C3 Max 899,000원")
        }
        val answer = "이 페이지에서 70만 원 이하는 귀에 꽂는 노이즈 캔슬링 이어폰 B2 Pro 하나뿐이고 가격은 64만 9천 원입니다. 머리에 쓰는 헤드폰 C3 Max는 89만 9천 원으로 예산을 넘기 때문에 B2 Pro를 고르겠습니다."
        val main = fakeModel("main") {
            call("web_read_page")
            answer(answer)
        }
        val end = loop(main, toolDispatcher(FakeScreen(), web = web)).run(AttachedPage.compose(attached, "이 페이지에서 70만 원 이하로 하나 골라줘"))
        assertEquals(answer, (end as TaskState.Succeeded).answer)
        assertEquals(2, main.requests.size)
        val hint = main.requests[0].messages.runtimeState()
        assertTrue(hint, "latest message: \"이 페이지에서 70만 원 이하로 하나 골라줘\"" in hint)
    }

    // An interjection on a browser page carries newly selected text: the language hint quotes the words typed in the interjection, and an answer in another language is not sent back
    @Test fun browserPageSteerFollowsTheUserWords() = runTest {
        browserPageSteer("선택한 이것만 봐줘", quoted = "선택한 이것만 봐줘")
    }

    // An interjection that only selected text and typed nothing: the language hint keeps the opening sentence, and an answer in another language is not sent back
    @Test fun selectionOnlySteerKeepsTheOpeningWords() = runTest {
        browserPageSteer("", quoted = "이 페이지에서 70만 원 이하로 하나 골라줘")
    }

    /** Start in another language on a page with an English title, with an interjection carrying newly selected text and [words]; the model answers directly in that language. */
    private suspend fun browserPageSteer(words: String, quoted: String) {
        val attached = AttachedPage.Page("https://shop.example.com/s?k=headphones", "Noise Cancelling Headphones - Search Results")
        val web = FakeWebPort().apply {
            title = attached.title
            page = pageText(attached.url, attached.title, "귀에 꽂는 노이즈 캔슬링 이어폰 B2 Pro 649,000원\n머리에 쓰는 헤드폰 C3 Max 899,000원")
        }
        val answer = "선택하신 것은 귀에 꽂는 노이즈 캔슬링 이어폰 B2 Pro이고 가격은 64만 9천 원으로 70만 원 이하입니다. 머리에 쓰는 헤드폰 C3 Max는 89만 9천 원으로 예산을 넘기 때문에 B2 Pro를 추천합니다."
        val main = fakeModel("main") { answer(answer) }
        val inbox = RunInbox().apply { send(RunInput.Steer("m1", AttachedPage.compose(attached.copy(selection = "B2 Pro 649"), words))) }
        val end = loop(main, toolDispatcher(FakeScreen(), web = web))
            .run(RunSpec(RunId("r1"), AttachedPage.compose(attached, "이 페이지에서 70만 원 이하로 하나 골라줘"), "thread-1"), inbox)
        assertEquals(answer, (end as TaskState.Succeeded).answer)
        assertEquals(1, main.requests.size)
        val hint = main.requests[0].messages.runtimeState()
        assertTrue(hint, "latest message: \"$quoted\"" in hint)
    }

    // Aira's earlier English answer was quoted and then a short sentence typed in another language: counting the whole sentence would judge it as a language switch; the quoted part is not the user's words, the language hint quotes the typed words, and an answer in that language is not sent back
    @Test fun quotedReplyFollowsTheUserWords() = runTest {
        val goal = QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Aira, ENGLISH_REPLY), "그럼 어느 쪽이 더 나아?")
        assertNotNull(ReplyLanguage.mismatch(goal, HEADPHONES_ANSWER))
        val main = fakeModel("main") { answer(HEADPHONES_ANSWER) }
        val end = loop(main, toolDispatcher(FakeScreen())).run(goal)
        assertEquals(HEADPHONES_ANSWER, (end as TaskState.Succeeded).answer)
        assertEquals(1, main.requests.size)
        val hint = main.requests[0].messages.runtimeState()
        assertTrue(hint, "latest message: \"그럼 어느 쪽이 더 나아?\"" in hint)
    }

    // The English answer was quoted in an interjection: likewise only the words typed in the interjection are looked at
    @Test fun quotedSteerFollowsTheUserWords() = runTest {
        val steer = QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Aira, ENGLISH_REPLY), "그럼 어느 쪽이 더 나아?")
        assertNotNull(ReplyLanguage.mismatch(steer, HEADPHONES_ANSWER))
        val main = fakeModel("main") { answer(HEADPHONES_ANSWER) }
        val inbox = RunInbox().apply { send(RunInput.Steer("m1", steer)) }
        val end = loop(main, toolDispatcher(FakeScreen())).run(RunSpec(RunId("r1"), "이 두 헤드폰을 비교해 줘", "thread-1"), inbox)
        assertEquals(HEADPHONES_ANSWER, (end as TaskState.Succeeded).answer)
        assertEquals(1, main.requests.size)
        val hint = main.requests[0].messages.runtimeState()
        assertTrue(hint, "latest message: \"그럼 어느 쪽이 더 나아?\"" in hint)
    }

    // The words are very short and the attachment name is long English: counting the whole sentence would judge it as a language switch; the attachment lines are not the user's words, and an answer in the user's language is not sent back
    @Test fun attachedFileFollowsTheUserWords() = runTest {
        val goal = AttachmentLines.compose("요약해 줘", listOf("/workspace/inbox/Quarterly_Financial_Report_Final_v2.pdf" to "2 KB"))
        assertNotNull(ReplyLanguage.mismatch(goal, REPORT_ANSWER))
        val main = fakeModel("main") { answer(REPORT_ANSWER) }
        val end = loop(main, toolDispatcher(FakeScreen())).run(goal)
        assertEquals(REPORT_ANSWER, (end as TaskState.Succeeded).answer)
        assertEquals(1, main.requests.size)
        val hint = main.requests[0].messages.runtimeState()
        assertTrue(hint, "latest message: \"요약해 줘\"" in hint)
    }

    // (o) A tool call leaked into text (the server did not parse it into a call): it is not an answer, and is sent back once; after the model calls again through the tool interface it finishes as usual
    @Test fun toolCallLeakedAsTextIsNudgedOnce() = runTest {
        val screen = ScriptedScreen(listOf(Screen(SETTINGS, listOf(label("@e1", "About phone", 80), label("@e2", "Android version 14", 300)))))
        val main = fakeModel("main") {
            answer(LEAKED_OBSERVE)
            call("phone_observe")
            answer(ANDROID_14)
        }
        val end = loop(main, toolDispatcher(screen)).run("Which Android version is this phone on?")
        assertEquals(ANDROID_14, (end as TaskState.Succeeded).answer)
        val notice = main.requests[1].messages.withoutRuntime().last()
        assertEquals(ContextKind.Notice, ContextBuilder.kindOf(notice))
        assertTrue("`phone_observe`" in (notice.parts.single() as Part.Text).text)
        snapshot("o_tool_call_as_text_nudge", end, "main" to main)
    }

    // It leaked into text again after being sent back: it ends, and the raw markup is not handed to the user
    @Test fun toolCallLeakedTwiceEndsTheTask() = runTest {
        val screen = ScriptedScreen(listOf(Screen(SETTINGS, listOf(label("@e1", "About phone", 80)))))
        val main = fakeModel("main") {
            answer(LEAKED_OBSERVE)
            answer(LEAKED_OBSERVE)
        }
        val end = loop(main, toolDispatcher(screen)).run("Which Android version is this phone on?")
        end as TaskState.Failed
        assertEquals(FailKind.Model, end.kind)
        assertFalse(end.reason, "<tool_call>" in end.reason)
        assertEquals(2, main.requests.size)
    }

    // After tools were called normally it leaks once more: each time it can still be sent back once (an occasional server problem, which in a long task happens more than once)
    @Test fun toolCallLeakAfterARealCallIsNudgedAgain() = runTest {
        val screen = ScriptedScreen(listOf(Screen(SETTINGS, listOf(label("@e1", "About phone", 80), label("@e2", "Android version 14", 300)))))
        val main = fakeModel("main") {
            answer(LEAKED_OBSERVE)
            call("phone_observe")
            answer(LEAKED_OBSERVE)
            answer(ANDROID_14)
        }
        val end = loop(main, toolDispatcher(screen)).run("Which Android version is this phone on?")
        assertEquals(ANDROID_14, (end as TaskState.Succeeded).answer)
        assertEquals(0, main.remaining)
    }

    // The answer talks about this very format but mentions none of this time's tools: handed over as usual
    @Test fun answerAboutToolCallMarkupIsDelivered() = runTest {
        val screen = ScriptedScreen(listOf(Screen(SETTINGS, listOf(label("@e1", "Settings", 80)))))
        val explanation = "Some models wrap tool calls in <tool_call>, containing <function=tool name> and several <parameter=parameter name>."
        val main = fakeModel("main") { answer(explanation) }
        val end = loop(main, toolDispatcher(screen)).run("What does the model's tool call format look like?")
        assertEquals(explanation, (end as TaskState.Succeeded).answer)
        assertEquals(1, main.requests.size)
    }

    // (p) An interjection interrupts a reply being streamed: the text the user saw is recorded into history as a reply with text only, the interjection follows it, and the model asks again with both
    @Test fun steerKeepsTheInterruptedReply() = runTest {
        val screen = ScriptedScreen(listOf(Screen(SETTINGS, listOf(label("@e1", "Bluetooth", 80), label("@e2", "Enabled", 300)))))
        val main = fakeModel("main") {
            call("phone_observe")
            answer("Bluetooth is on: the Bluetooth page shows \"Enabled\".")
        }
        val model = InterruptibleStream(main, listOf("Let me look first", "Let me first look at whether Wi-Fi is on"))
        val inbox = RunInbox()
        val running = async {
            AgentLoop(model, toolDispatcher(screen), SystemPrompt.identity(), clock = { CLOCK }, zone = ZoneOffset.UTC, streamReplies = true)
                .run(RunSpec(RunId("r1"), "Check whether Wi-Fi is on", "thread-1"), inbox)
        }
        model.entered.await()
        inbox.send(RunInput.Steer("m1", "Not Wi-Fi, Bluetooth"))
        val end = running.await()
        assertTrue(model.cancelled)
        assertEquals("Bluetooth is on: the Bluetooth page shows \"Enabled\".", (end as TaskState.Succeeded).answer)
        val seen = main.requests[0].messages
        val kept = seen.indexOfFirst { it.role == Role.Assistant }
        assertEquals(listOf(Part.Text("Let me first look at whether Wi-Fi is on")), seen[kept].parts)
        assertTrue((seen[kept + 1].parts.first() as Part.Text).text.startsWith(AgentLoop.STEER_MARKER))
        // The language hint quotes the words the user typed in the interjection, without the interjection marker
        val hint = seen.runtimeState()
        assertTrue(hint, "latest message: \"Not Wi-Fi, Bluetooth\"" in hint)
        snapshot("p_steer_keeps_interrupted_reply", end, "main" to main)
    }

    private companion object {
        const val LEAKED_OBSERVE = "<tool_call>\n<function=phone_observe>\n</function>\n</tool_call>"
        const val ANDROID_14 = "This phone's Android version is 14, as seen on the About phone page."
        const val ENGLISH_REPLY = "The first pair costs 399 dollars and has the best noise cancelling. " +
            "The second pair costs 429 dollars and is more comfortable on long flights."
        const val HEADPHONES_ANSWER = "무엇을 더 중요하게 보느냐에 따라 다릅니다. 첫 번째 제품은 30달러 더 저렴하고 소음 차단이 더 좋으며, 두 번째 제품은 오래 써도 더 편해서 장거리 비행에 어울립니다. 가성비만 본다면 첫 번째 제품을 고르세요."
        const val REPORT_ANSWER = "이 분기 보고서의 핵심은 세 가지입니다. 매출은 지난 분기보다 소폭 늘었고, 비용 관리는 잘 이루어졌으며, 다음 분기의 중점은 해외 시장을 넓히는 것입니다."
        const val KOREAN_ANSWER = "휴대폰 정보 페이지를 열어서 직접 확인해 보았습니다. 이 휴대폰에 설치된 안드로이드 버전은 14이고, 저장 공간은 전체 용량 중 일부를 이미 사용하고 있으며, 사용량과 전체 용량 두 숫자 모두 화면에 표시된 값을 그대로 옮긴 것입니다."
        const val CLOCK = 1_761_300_000_000L
        const val SETTINGS = "com.android.settings"
        const val CHAT = "com.chat"
        const val APP = "com.x"
        fun pageText(url: String, title: String, text: String) =
            PageText(url, title, text, emptyList(), emptyList(), false, null)
    }
}

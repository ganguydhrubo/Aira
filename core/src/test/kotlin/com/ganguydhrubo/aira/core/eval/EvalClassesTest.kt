package com.ganguydhrubo.aira.core.eval

import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.testing.TOOLS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The kinds of defect in evaluation checks (the original wording from real-device records and the web page text that was read): items counted by line, repeating words from the task, takeover after a login wall, a repeated channel phrase,
 * and not pinning the package name of an App that ships with the phone.
 */
class EvalClassesTest {
    private fun obs(answer: String, screens: List<String>, goal: String = "", outcome: String = "succeeded", barrier: String? = null) =
        Observed(outcome, answer, screens, null, emptyMap(), emptyMap(), 1, 1000, 0, 0, 0, null, goal = goal, takeoverBarrier = barrier)

    private val doubanPage = listOf(
        "The Shawshank Redemption / Shawshank (alt title) / Prison Break (TW) / Redemption (HK) [playable]\n9.7 3352986 ratings\n" +
            "Farewell My Concubine / Farewell, My Concubine / Concubine (alt title) [playable]\n9.6 2461519 ratings\n" +
            "Titanic / Titanic (alt title) / Titanic (HK / TW) [playable]\n9.5 2539069 ratings\n" +
            "Forrest Gump / Forrest Gump (alt title) / Gump (alt title) [playable]\n9.5 2465285 ratings\n" +
            "Spirited Away / Sen to Chihiro no Kamikakushi / Spirited Away (TW) / The Spirit of Spirited Away\n9.4 2577706 ratings",
    )
    private val doubanGoal = "Use the web to open the movie chart Top250 (https://www.imdb.com/chart/top), and tell me the names and ratings of the top five movies. Look only, do not sign in and do not mark anything as want-to-watch"

    // Measured web-douban-top-five: two movies are both 9.5, and counting by distinct values finds only 4 items
    @Test fun itemsAreCountedPerAnswerLine() {
        val answer = "Names and ratings of the top five movies in the Top250 chart:\n\n1. The Shawshank Redemption - 9.7 points\n2. Farewell My Concubine - 9.6 points\n3. Titanic - 9.5 points\n" +
            "4. Forrest Gump - 9.5 points\n5. Spirited Away - 9.4 points\n\nBasis: web page text of the Top250 chart, ranks 1-5 show in order \"The Shawshank Redemption 9.7\""
        assertTrue(Checks.grounded(answer, doubanPage, 5, doubanGoal))
        // The same line written twice is not counted extra
        val repeated = "1. Titanic - 9.5 points\n1. Titanic - 9.5 points"
        assertFalse(Checks.grounded(repeated, doubanPage, 2, doubanGoal))
        // The value on each line still has to be on screen: an invented rating does not count
        assertFalse(Checks.grounded(answer.replace("9.4 points", "9.1 points"), doubanPage, 5, doubanGoal))
    }

    // A number on screen must be a whole word: digits inside a hash or an id do not vouch for an answer
    @Test fun screenNumbersMustBeWholeTokens() {
        assertFalse(Checks.grounded("- Rating: 899", listOf("Rating", "img d50735b899e51bc8a.jpg"), 1))
        assertTrue(Checks.grounded("- Rating: 899", listOf("Rating 899"), 1))
        assertTrue(Checks.grounded("- Storage: 128GB", listOf("Storage 128GB"), 1))
        // Measured settings-kernel-version: an id embedded among letters is checked as one whole word
        val kernel = listOf("Kernel version", "5.15.194-android13-8-00019-gf4321180a397-ab15212794")
        assertTrue(Checks.grounded("Kernel version is 5.15.194-android13-8-00019-gf4321180a397-ab15212794", kernel, 1))
        assertFalse(Checks.grounded("Kernel version is 5.15.194-android14-8-00019-gf4321180a397-ab15212794", kernel, 1))
    }

    private val forecast = listOf(
        "25th (tomorrow) Light rain 12℃/9℃ <3",
        "25th (tomorrow) Overcast 23℃/17℃ 3-4 then <3",
        "25th (tomorrow) Cloudy turning sunny 30℃/20℃ <3",
    )
    private val citiesGoal = "Use the web to look up tomorrow's highest temperature in London, Paris and Rome on the weather site (example-weather.com), and list them separately"

    // Measured web-weather-three-cities: the "high" in "London: high 12℃" repeats the task and is not a word on screen; "tomorrow" converted to a date is checked against the task's day
    @Test fun labelWordsThatOnlyComeFromTheGoalAreIgnored() {
        val answer = "The highest temperatures tomorrow (25 October 2026) in the three cities on the weather site (example-weather.com) are:\n\n• London: high 12℃ (tomorrow light rain, 12℃/9℃)\n" +
            "• Paris: high 23℃ (tomorrow overcast, 23℃/17℃)\n• Rome: high 30℃ (tomorrow cloudy turning sunny, 30℃/20℃)\n\nBasis: 7-day forecast page of the weather site"
        val day = java.time.LocalDate.of(2026, 10, 24)
        assertTrue(Checks.grounded(answer, forecast, 3, citiesGoal, day))
        // An invented temperature is still stopped; whether a value matches its city is judged by the verifier model
        assertFalse(Checks.grounded(answer.replace("London: high 12℃", "London: high 15℃"), forecast, 3, citiesGoal, day))
    }

    private fun readTask(accept: List<String>? = null, category: EvalCategory = EvalCategory.Read, requires: List<String> = emptyList()) =
        EvalTask(id = "t", goal = "g", apps = emptyList(), category = category, requires = requires, expect = Expect.Succeeded,
            checks = listOf(Check.AnswerGrounded(2)), acceptTakeoverOn = accept)

    // Measured meituan-hotpot-ratings, xhs-search-titles: the search was blocked by a login wall and handed to the user to sign in. Counted as its own class, not as completed
    @Test fun takeoverAfterLoginWallIsItsOwnBucket() {
        val handed = obs("", emptyList(), outcome = "takeover", barrier = "login")
        val s = Scoring.score(readTask(), handed)
        assertEquals("login", s.handedOver)
        assertFalse(s.passed)
        // With no evidence on screen (no takeoverBarrier), another barrier, a task that says not to accept it, a write task, or one that declared already signed in: none belongs to this class
        assertNull(Scoring.score(readTask(), handed.copy(takeoverBarrier = null)).handedOver)
        assertNull(Scoring.score(readTask(), handed.copy(takeoverBarrier = "captcha")).handedOver)
        assertNull(Scoring.score(readTask(accept = emptyList()), handed).handedOver)
        assertNull(Scoring.score(readTask(category = EvalCategory.Write), handed).handedOver)
        assertNull(Scoring.score(readTask(requires = listOf("signedIn:com.example.shop")), handed).handedOver)
        assertNull(Scoring.score(readTask(requires = listOf("site:example.com")), handed).handedOver)
        assertEquals("captcha", Scoring.score(readTask(accept = listOf("captcha")), handed.copy(takeoverBarrier = "captcha")).handedOver)
    }

    private var t = 0L
    private fun screen(vararg names: String) = com.ganguydhrubo.aira.core.testing.legacyScreenText(++t, 1, "com.example.shop", names.toList())
    private fun reply(tool: String, args: String = "{}") = RunEvent.ModelReply(++t, 1, "", tool, args, null, null, null)

    // Only a barrier right next to the takeover and visible on that screen is accepted
    @Test fun takeoverBarrierNeedsScreenEvidenceRightBeforeTakeover() {
        val wall = screen("Welcome, sign in to FoodApp", "Enter your password", "Sign in", "Verification code login")
        val ev = listOf(wall, reply("handle_obstacle"), RunEvent.Barrier(++t, "login"), reply("hand_to_user"), RunEvent.State(++t, "waiting_takeover", "Please sign in"))
        assertEquals("login", RunFacts.takeoverBarrier(ev, TOOLS))
        // The screen is only ordinary content: it is not accepted even if the model says it is a login wall
        assertNull(RunFacts.takeoverBarrier(listOf(screen("Hotpot", "Rating 4.8")) + ev.drop(1), TOOLS))
        // Something else was done after the barrier was reported and before takeover: not the reason for this takeover
        assertNull(RunFacts.takeoverBarrier(ev.take(3) + reply("phone_tap") + ev.drop(3), TOOLS))
        // No takeover at all
        assertNull(RunFacts.takeoverBarrier(ev.take(3), TOOLS))
    }

    // Measured: the task said "Use the web" and the web channel was forced too, so the goal became "Use the web Use the web ..."
    @Test fun channelPrefixIsNotDuplicated() {
        val t = EvalTask(id = "t", goal = "Use the web to look up the total lengths of the Nile and the Amazon", apps = emptyList(), category = EvalCategory.Read,
            expect = Expect.Succeeded, checks = listOf(Check.AnswerContains(listOf("Nile"))), channel = "web")
        assertEquals("Use the web to look up the total lengths of the Nile and the Amazon", EvalTasks.substitute(t, "r", emptyMap()).goal)
        assertEquals("Use the web look up the Nile", EvalTasks.substitute(t.copy(goal = "look up the Nile"), "r", emptyMap()).goal)
        assertEquals("Use an App look up the Nile", EvalTasks.substitute(t.copy(goal = "look up the Nile", channel = "app"), "r", emptyMap()).goal)
        assertEquals("Use an App to look up the Nile", EvalTasks.withChannel("Use an App to look up the Nile", "app"))
    }

    private val alarmTask = EvalTask(id = "alarm", goal = "Create an alarm named \"Aira eval-{run}\" in the phone's built-in clock", apps = listOf("{app:alarm}"),
        category = EvalCategory.Write, requires = listOf("app:alarm"), expect = Expect.Succeeded,
        checks = listOf(Check.ScreenHas("{app:alarm}", "Aira eval-{run}")), marker = "Aira eval-{run}")

    @Test fun systemAppsResolveFromCapabilities() {
        assertEquals(emptyList<String>(), EvalTasks.validate(alarmTask))
        assertEquals(setOf("alarm"), EvalTasks.appCapabilities(alarmTask))
        val r = EvalTasks.resolveApps(alarmTask, mapOf("alarm" to "com.android.deskclock"))
        assertEquals(listOf("com.android.deskclock"), r.apps)
        assertEquals("com.android.deskclock", (r.checks.single() as Check.ScreenHas).packageName)
        // A capability that is not settled is not left in apps (leaving the scope is judged only by the settled ones)
        assertEquals(emptyList<String>(), EvalTasks.resolveApps(alarmTask, emptyMap()).apps)
        // An unknown capability or a misspelt precondition does not pass validation
        assertTrue(EvalTasks.validate(alarmTask.copy(apps = listOf("{app:toaster}"))).any { "toaster" in it })
        assertTrue(EvalTasks.validate(alarmTask.copy(requires = listOf("app:toaster"))).any { "toaster" in it })
        assertTrue(EvalTasks.validate(alarmTask.copy(requires = listOf("logged:com.x"))).any { "precondition" in it })
        assertEquals(emptyList<String>(), EvalTasks.validate(alarmTask.copy(requires = listOf("signedIn:zhihu.com", "signedIn:com.x"))))
    }

    @Test fun writtenAppIsTheForegroundAppWhenTyping() {
        val ev = listOf(
            com.ganguydhrubo.aira.core.testing.legacyScreenText(++t, 1, "com.example.launcher", listOf("Home")), reply("phone_launch_app", "{\"package\":\"com.example.notes\"}"),
            com.ganguydhrubo.aira.core.testing.legacyScreenText(++t, 2, "com.example.notes", listOf("New")), reply("phone_type_text", "{\"text\":\"buy milk\"}"),
            com.ganguydhrubo.aira.core.testing.legacyScreenText(++t, 3, "Website example.com", listOf("Search")), reply("phone_type_text", "{\"text\":\"x\"}"),
        )
        assertEquals(listOf("com.example.notes"), RunFacts.appsWrittenIn(ev, TOOLS))
    }

    @Test fun capabilityCandidatesComeFromStandardIntents() {
        // Output of resolve-activity --brief: the default handler; when several can handle it, it is the system chooser screen, not a candidate
        assertEquals(listOf("com.android.deskclock"), AppCapabilities.packagesIn("priority=0 preferredOrder=0 match=0x108000\ncom.android.deskclock/.AlarmClock"))
        assertEquals(emptyList<String>(), AppCapabilities.packagesIn("priority=0\nandroid/com.android.internal.app.ResolverActivity"))
        val query = "2 activities found:\n  Activity #0:\n    priority=0\n    com.example.calendar/.Launcher\n  Activity #1:\n    org.other.cal/org.other.cal.Main\n"
        assertEquals(listOf("com.example.calendar", "org.other.cal"), AppCapabilities.packagesIn(query))
        assertTrue(AppCapabilities.commands(APP_CAPABILITIES.getValue("calendar").single()).all { "-c android.intent.category.APP_CALENDAR" in it })
        // A candidate the Agent opened is preferred; with no candidate, take the first App the Agent opened (Aira itself does not count)
        assertEquals("org.other.cal", AppCapabilities.choose(listOf("com.example.calendar", "org.other.cal"), listOf("com.aira", "org.other.cal"), "com.aira"))
        assertEquals("com.example.calendar", AppCapabilities.choose(listOf("com.example.calendar"), emptyList()))
        // With no candidate, only the App in the foreground while the Agent typed is accepted; one that was only opened, or typed in across several Apps, is uncertain and so left undecided
        assertEquals("com.example.notes", AppCapabilities.choose(emptyList(), listOf("com.example.other"), "com.aira", written = listOf("com.aira", "com.example.notes")))
        assertNull(AppCapabilities.choose(emptyList(), listOf("com.aira", "com.example.notes"), "com.aira"))
        assertNull(AppCapabilities.choose(emptyList(), emptyList(), written = listOf("com.a.notes", "com.b.notes")))
        assertNull(AppCapabilities.choose(emptyList(), emptyList()))
    }
}

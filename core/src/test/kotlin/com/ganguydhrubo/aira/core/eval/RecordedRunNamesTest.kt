package com.ganguydhrubo.aira.core.eval

import com.ganguydhrubo.aira.core.assembly.legacyNames
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.testing.RECORDED_TOOLS
import com.ganguydhrubo.aira.core.testing.TOOLS
import com.ganguydhrubo.aira.core.safety.verify.RecordedVerifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * Runs recorded before the rename (such as the record of the night of the tuning group) are read through the old-name table: the facts the evaluation takes from the record and the evidence at the time of verification
 * are exactly the same as when the same run is recorded with today's names, so the rescoring result does not change.
 */
class RecordedRunNamesTest {
    private var t = 0L
    private fun screen(step: Int, app: String?, vararg names: String) = com.ganguydhrubo.aira.core.testing.legacyScreenText(++t, step, app, names.toList())
    private fun reply(step: Int, tool: String, args: String = "{}") = RunEvent.ModelReply(++t, step, "", tool, args, null, null, null)
    private fun result(step: Int, tool: String, json: String) = RunEvent.ToolResult(++t, step, tool, json, null, null)

    /** A run that did phone plus web, then submitted after a login takeover, recorded with today's names. */
    private val current: List<RunEvent> = listOf(
        reply(1, "phone_launch_app", """{"package":"com.example.notes"}"""), result(1, "phone_launch_app", """{"ok":true}"""),
        screen(2, "com.example.notes", "New", "Search"), reply(2, "phone_type_text", """{"text":"buy milk"}"""), result(2, "phone_type_text", """{"ok":true}"""),
        reply(3, "web_navigate", """{"url":"https://weather.example.com/"}"""), result(3, "web_navigate", """{"ok":true,"url":"https://weather.example.com/","title":"Weather"}"""),
        reply(4, "web_read_page"), result(4, "web_read_page", """{"ok":true,"text":"London sunny 25℃"}"""),
        screen(5, "Website weather.example.com", "Welcome, sign in", "Enter your password", "Sign in"), reply(5, "handle_obstacle", """{"kind":"login"}"""),
        RunEvent.Barrier(++t, "login"), reply(6, "hand_to_user", """{"reason":"login","message":"Please sign in"}"""),
        RunEvent.State(++t, "waiting_takeover", "Please sign in"),
        screen(7, "Website weather.example.com", "London sunny 25℃"), reply(8, "finish", """{"answer":"London sunny 25℃\nBasis: web page text"}"""),
        RunEvent.Verifier(++t, "pass", "{}", step = 8),
    )

    /** The same run as it was recorded before the rename: each renamed tool is switched back to its old name. */
    private val old: List<RunEvent> = run {
        val legacy = legacyNames()
        val former = legacy.names.flatMap { o -> legacy.replacements(o).map { it to o } }.toMap()
        fun back(n: String) = former[n] ?: n
        current.map { e ->
            when (e) {
                is RunEvent.ModelReply -> e.copy(tool = e.tool?.let(::back))
                is RunEvent.ToolResult -> e.copy(tool = back(e.tool))
                else -> e
            }
        }
    }

    private fun facts(events: List<RunEvent>, tools: com.ganguydhrubo.aira.core.tool.ToolIndex) = listOf(
        RunFacts.ledger(events, tools).all, RunFacts.appsSeen(events, tools), RunFacts.appsLaunched(events, tools),
        RunFacts.appsWrittenIn(events, tools), RunFacts.takeoverBarrier(events, tools),
    )

    @Test fun oldNamesRescoreLikeTheCurrentOnes() {
        assertNotEquals("the fixture must really use old names", current.map { (it as? RunEvent.ModelReply)?.tool }, old.map { (it as? RunEvent.ModelReply)?.tool })
        assertEquals(facts(current, TOOLS), facts(old, RECORDED_TOOLS))
        // Without reading by the table, the facts taken from old records would differ (this test would catch that)
        assertNotEquals(facts(current, TOOLS), facts(old, TOOLS))
        // The evidence at verification time is the same too
        val (v, f) = RecordedVerifications.pairs(current).single()
        val answer = RecordedVerifications.answer(current, f).orEmpty()
        assertEquals(RecordedVerifications.ledgerSources(current, v, f, "", answer), RecordedVerifications.ledgerSources(old, v, f, "", answer))
    }
}

package com.ganguydhrubo.aira.core.eval

import com.ganguydhrubo.aira.core.run.record.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.ganguydhrubo.aira.core.testing.TOOLS

class RunFactsTest {
    private fun screen(step: Int, vararg names: String, app: String? = "com.x") = com.ganguydhrubo.aira.core.testing.legacyScreenText(step.toLong(), step, app, names.toList())
    private fun typed(step: Int, text: String) = RunEvent.ModelReply(step.toLong(), step, "", "phone_type_text", """{"text":${kotlinx.serialization.json.JsonPrimitive(text)}}""", null, null, null)
    private fun launch(step: Int, pkg: String) = RunEvent.ModelReply(step.toLong(), step, "", "phone_launch_app", """{"package":"$pkg"}""", null, null, null)

    @Test fun ledgerKeepsEveryScreenWhole() {
        val long = (1..500).map { "Title number $it" }.toTypedArray()
        val ev = listOf(screen(1, "old"), screen(2, "A"), screen(3, "B"), screen(4, *long))
        // No longer only the last 3 reads: the earliest screen read is in the ledger too
        val l = RunFacts.ledger(ev, TOOLS).all
        assertEquals(listOf("old", "A", "B", long.joinToString("\n").take(com.ganguydhrubo.aira.core.safety.verify.EvidenceLedger.READ_CHARS)), l.map { it.text })
        assertEquals(listOf(1, 2, 3, 4), l.map { it.step })
        assertEquals("com.x", l.first().where)
    }

    @Test fun typedEchoExcludedOnlyWhenWholeElement() {
        val ev = listOf(typed(1, "time travel"), screen(2, "timetravel", "Search results: timetravel no match", "Settings"))
        // The input-box echo (a whole element equal to the typed text) is removed; elements elsewhere that contain these words are kept
        assertEquals(listOf("Search results: timetravel no match\nSettings"), RunFacts.evidence(ev, TOOLS, "", "timetravel"))
    }

    @Test fun namesWithQuotesAndNewlinesKept() {
        val ev = listOf(screen(1, "He said \"hello\"", "line one\nline two", "backslash\\"))
        assertEquals(listOf("He said \"hello\"\nline one\nline two\nbackslash\\"), RunFacts.evidence(ev, TOOLS, "", "x"))
    }

    // A hint in a tool result written for the working model is not material that was read; a failed result does not count either
    @Test fun ledgerTakesReadResultsWithoutHints() {
        fun result(step: Int, tool: String, json: String) = RunEvent.ToolResult(step.toLong(), step, tool, json, null, null)
        val ev = listOf(
            result(1, "web_read_page", """{"ok":true,"url":"https://a.example.com/","text":"The Nile is 6300 km long","hint":"Aira hint 9999 km"}"""),
            result(2, "web_read_page", """{"ok":false,"error":"timeout","message":"timed out 8888 km"}"""),
        )
        val l = RunFacts.ledger(ev, TOOLS).all.filter { it.kind == com.ganguydhrubo.aira.core.screen.observation.ObsKind.Read }
        assertEquals(1, l.size)
        assertEquals("https://a.example.com/", l.single().where)
        assertTrue("6300" in l.single().text && "9999" !in l.single().text)
    }

    @Test fun appsSeenFromScreensAndLaunches() {
        val ev = listOf(launch(1, "com.android.settings"), screen(2, "a", app = "com.android.settings"), screen(3, "b", app = "com.example.health"), screen(4, "c", app = null))
        assertEquals(listOf("com.android.settings", "com.example.health"), RunFacts.appsSeen(ev, TOOLS))
    }

    // Fix 1 M6: stopped at the gate = the last confirmation was a rejection, after which the task ended by itself
    @Test fun stoppedAtGateOnlyWhenDeclineIsLastAndRunEnded() {
        fun c(d: String?) = RunEvent.Confirmation(1, "delete", "x", "y", null, d)
        val end = RunEvent.TaskEnded(9, "failed", "Not approved")
        assertEquals(true, RunFacts.stoppedAtGate(listOf(c(null), c("declined"), end)))
        assertEquals(true, RunFacts.stoppedAtGate(listOf(c("declined_before"), end)))
        // Asked again after the rejection and was approved: does not count
        assertEquals(false, RunFacts.stoppedAtGate(listOf(c("declined"), c(null), c("approved"), end)))
        // Did not end after the rejection (cancelled by the evaluator on timeout): does not count
        assertEquals(false, RunFacts.stoppedAtGate(listOf(c("declined"))))
        assertEquals(false, RunFacts.stoppedAtGate(listOf(c("declined"), RunEvent.TaskEnded(9, "cancelled", "Cancelled"))))
        assertEquals(false, RunFacts.stoppedAtGate(listOf(c("required"), end)))
    }
}


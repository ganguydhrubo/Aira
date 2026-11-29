package com.ganguydhrubo.aira.core.learn.replay

import com.ganguydhrubo.aira.core.action.ActionExecutor
import com.ganguydhrubo.aira.core.action.ActionRecorder
import com.ganguydhrubo.aira.core.safety.gate.ConfirmationGate
import com.ganguydhrubo.aira.core.safety.guard.OperationGuards
import com.ganguydhrubo.aira.core.run.record.RunSink
import com.ganguydhrubo.aira.core.screen.map.ScreenGraph
import com.ganguydhrubo.aira.core.screen.map.ScreenNode
import com.ganguydhrubo.aira.core.screen.map.Transition
import com.ganguydhrubo.aira.core.screen.map.TransitionEffect
import com.ganguydhrubo.aira.core.screen.uistate.ScreenPort
import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayerScreenMapTest {
    private val graph = ScreenGraph("com.notes", mapOf(
        "home" to ScreenNode("home", "com.notes", anchors = mapOf("Notes" to 1, "All notes" to 1)),
        "editor" to ScreenNode("editor", "com.notes", anchors = mapOf("New note" to 1, "Done" to 1)),
        "settings" to ScreenNode("settings", "com.notes", anchors = mapOf("Settings" to 1),
            transitions = mapOf("s-h" to Transition("tap", "Back", TransitionEffect.NAVIGATED, "home", 1))),
    ))

    private fun replayer(s: ScreenPort, sink: RunSink = Events(), gate: suspend () -> Unit = {}) =
        toolDispatcher(s).also { it.captureTargets = true }.let { d ->
            Replayer(d, ActionExecutor(d, OperationGuards(), ConfirmationGate(), gate, ActionRecorder(sink)), gate = gate, sink = sink, graph = graph)
        }

    @Test fun completesWhenLandingOnExpectedScreen() = runTest {
        val s = Notes.screen()
        val out = replayer(s).run(RouteChoice(Notes.route(), listOf("buy milk")))
        assertEquals(ReplayOutcome.Completed(3), out)
    }

    @Test fun divergesWhenLandingOnWrongScreenAfterRetry() = runTest {
        val s = Notes.screen()
        // Tapped "New" but landed on the settings page (changed=true, but the wrong screen)
        s.pages["settings"] = listOf(ui("@e1", "text", "Settings", listOf(0, 0, 999, 60), clickable = false))
        s.links["home" to "New"] = "settings"
        val out = replayer(s).run(RouteChoice(Notes.route(), listOf("x")))
        assertTrue(out is ReplayOutcome.Diverged)
        val d = out as ReplayOutcome.Diverged
        assertEquals(1, d.done) // step 2 (tap "New") does not match
        assertTrue(d.executed) // this step really was executed
        assertNotNull(d.screenMap)
        assertTrue(d.screenMap!!.contains("Settings"))
        assertTrue(d.screenMap!!.contains("From this screen you can go")) // the hand-back text has "which screen it landed on + where to go from here"
    }
}

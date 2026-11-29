package com.ganguydhrubo.aira.core.learn.replay

import com.ganguydhrubo.aira.core.action.ActionExecutor
import com.ganguydhrubo.aira.core.action.ActionRecorder
import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import com.ganguydhrubo.aira.core.safety.gate.ConfirmationGate
import com.ganguydhrubo.aira.core.safety.guard.OperationGuards
import com.ganguydhrubo.aira.core.run.Attendance
import com.ganguydhrubo.aira.core.run.RunOrigin
import com.ganguydhrubo.aira.core.run.RunProvenance
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Runs from non-Ui sources such as remote (MCP) and scheduled ones also replay routes as usual (TaskRun wires routes for all sources).
 * A payment step recorded in a route is always rejected in these runs right now (approval_unavailable of #217),
 * and Replayer should treat it as a mismatch and hand back to the model, rather than throwing
 * "unexpected refusal" and crashing the whole task like the case AgentLoop fixed (the RouteReplay contract: a problem with a route never affects the task).
 */
class ReplayerDeniedApprovalTest {
    @Test fun deniedPaymentStepHandsBackToTheModelInsteadOfCrashing() = runTest {
        val shop = listOf(
            ui("@e1", "text", "Order confirmation", listOf(0, 0, 999, 60), clickable = false),
            ui("@e2", "button", "Confirm payment", listOf(300, 800, 700, 900), rid = "n:id/pay"),
        )
        val s = PagedScreen(mapOf("shop" to shop), start = "shop").apply { pkg = "com.shop" }
        val step = RouteStep("phone_tap", "{}",
            Selector("button", "Confirm payment", "n:id/pay", listOf(300, 800, 700, 900), 0, true),
            Anchors("com.shop", listOf("Order confirmation", "Confirm payment")),
            Anchors("com.shop", listOf("Paid")))
        val route = Route("r-pay", "Buy {1}", 1, listOf("com.shop"), emptyMap(), listOf(step), lastUsedMs = 0)
        val sink = Events()
        val d: ToolDispatcher = toolDispatcher(s).also { it.captureTargets = true }
        // Replay keeps this run's provenance: payment from a remote source is always rejected (see ApprovalPolicy)
        val executor = ActionExecutor(d, OperationGuards(), ConfirmationGate(), {}, ActionRecorder(sink),
            provenance = RunProvenance(RunOrigin.Mcp, Attendance.Unattended))
        val out = Replayer(d, executor, gate = {}, sink = sink).run(RouteChoice(route, listOf("water")))
        assertTrue("denied payment step should hand back to the model, got $out", out is ReplayOutcome.Diverged)
        assertTrue("the denied tap must not run", s.taps.isEmpty())
    }

    /** For comparison: the same route in a Ui/present run goes through the existing confirmation_required path, handed back to the model as usual, without crashing. */
    @Test fun confirmationRequiredStepStillStopsForConfirmation() = runTest {
        val shop = listOf(
            ui("@e1", "text", "Order confirmation", listOf(0, 0, 999, 60), clickable = false),
            ui("@e2", "button", "Confirm payment", listOf(300, 800, 700, 900), rid = "n:id/pay"),
        )
        val s = PagedScreen(mapOf("shop" to shop), start = "shop").apply { pkg = "com.shop" }
        val step = RouteStep("phone_tap", "{}",
            Selector("button", "Confirm payment", "n:id/pay", listOf(300, 800, 700, 900), 0, true),
            Anchors("com.shop", listOf("Order confirmation", "Confirm payment")),
            Anchors("com.shop", listOf("Paid")))
        val route = Route("r-pay", "Buy {1}", 1, listOf("com.shop"), emptyMap(), listOf(step), lastUsedMs = 0)
        val sink = Events()
        val d: ToolDispatcher = toolDispatcher(s).also { it.captureTargets = true }
        val executor = ActionExecutor(d, OperationGuards(), ConfirmationGate(), {}, ActionRecorder(sink))
        val out = Replayer(d, executor, gate = {}, sink = sink).run(RouteChoice(route, listOf("water")))
        assertTrue("UI replay should stop for confirmation, got $out", out is ReplayOutcome.StoppedForConfirmation)
        assertTrue(s.taps.isEmpty())
    }
}

package com.ganguydhrubo.aira.browser

import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.task.TaskGate
import com.ganguydhrubo.aira.task.TaskService.Companion.isActive

/** What the bottom of the browser page is right now: the usual input bar, the half-screen conversation panel, or the folded small card. */
enum class PageAskMode { Bar, Panel, Card }

/**
 * How the block for asking Aira on the browser page is displayed (pure logic). [state] is the state of that job in this page's conversation right now (null if none),
 * [open] is that the panel is open (opened when the user asks, taps the small card open, or Aira needs a reply from you; folded when the user folds it or you act on the page).
 * - When the panel is open it is the panel;
 * - When folded and that job has not ended: a small card at the bottom (saying what it is doing right now); when you act on the page and it pauses, the card says "Paused" and at the top a bar "You are operating, Aira paused · Continue";
 * - Otherwise (no task, or it ended and was folded): the usual input bar.
 */
object PageAskModel {
    fun mode(state: TaskState?, open: Boolean): PageAskMode = when {
        open -> PageAskMode.Panel
        state != null && state.isActive() -> PageAskMode.Card
        else -> PageAskMode.Bar
    }

    /** You operate on the page by hand, and Aira stands by waiting for you to tap "Continue". */
    fun pausedForUser(state: TaskState?): Boolean =
        state is TaskState.Held && state.reason.code == "paused" && state.reason.why == TaskGate.USER_ON_PAGE

    /** A ring of glow lights up around the page: Aira is working (not waiting for you and not paused). */
    fun glow(state: TaskState?): Boolean = state is TaskState.Running

    /** Aira needs a reply from you (an answer, agreement, taking over, doing something by hand): when entering this from another state the panel opens by itself. */
    fun needsYou(state: TaskState?): Boolean = when (state) {
        is TaskState.WaitingInput, is TaskState.WaitingConfirmation, is TaskState.WaitingTakeover -> true
        is TaskState.Held -> state.reason.needsYou
        else -> false
    }

    /**
     * How the panel should change when the state goes from [before] to [after]: true opens, false folds, null leaves it alone.
     * When you act on the page and it pauses it folds into a small card (to get out of the page's way); when Aira newly needs a reply from you it opens.
     */
    fun follow(before: TaskState?, after: TaskState?): Boolean? = when {
        pausedForUser(after) && !pausedForUser(before) -> false
        needsYou(after) && !needsYou(before) -> true
        else -> null
    }
}

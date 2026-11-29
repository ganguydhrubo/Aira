package com.ganguydhrubo.aira.capsule

import android.util.Log
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import com.ganguydhrubo.aira.task.TaskRun
import com.ganguydhrubo.aira.task.TaskService
import com.ganguydhrubo.aira.ui.theme.animationsOff
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.ganguydhrubo.aira.capsule.CapsuleController.Touch
import com.ganguydhrubo.aira.capsule.CapsuleController.Companion.TAG

// Capsule: tapping, expanding and collapsing, and card actions
/** Tapping the capsule while a line is flashing on it: if the line says to open Aira, open it, otherwise just dismiss the line; this tap does not take part in single or double tap timing. */
internal fun CapsuleController.tapCapsule() {
    val n = note
    clearNote()
    if (n != null) {
        resetTaps()
        if (n.opensAira) open(null)
        return
    }
    val touch = capsuleTouch
    capsuleTouch = null
    val age = touch?.let { SystemClock.uptimeMillis() - it.at }
    if (touch == null || age == null || age !in 0..taps.timeoutMs) {
        // A screen reader runs onClick directly with no MotionEvent: it is one explicit single tap, and is not joined with earlier touches on the capsule into a double tap
        resetTaps()
        expand()
        return
    }
    tap(touch)
}

/** A real touch on the dot or the capsule: the two taps must be within the system time limit, near the same position and from the same source; a single tap still waits for the double-tap limit to pass before expanding. */
internal fun CapsuleController.tap(touch: Touch) {
    if (capturing) return
    when (taps.tap(touch.at, touch.x, touch.y, touch.source)) {
        DoubleTap.Tap.Double -> {
            tapJob?.cancel()
            previewScreen()
        }
        DoubleTap.Tap.First -> {
            tapJob?.cancel()
            tapJob = scope.launch {
                delay(taps.timeoutMs)
                if (taps.settle(SystemClock.uptimeMillis())) expand()
            }
        }
    }
}

/** Expand the card (the idle icon gives the idle card). Each expansion re-reads the idle card according to the conversation the user is in right now, and does not reuse the last one. */
internal fun CapsuleController.expand() {
    val v = view ?: return
    // Worth a reminder: a single tap writes the few picked notifications into the reminder conversation of today (one Aira message, no model call), and that conversation becomes the current conversation;
    // then the card is expanded as it is when idle, and what the card continues is that one. If writing failed (an error), it is expanded as usual. Double tap sends the screen, and long press to talk works the same as when idle
    if (v.kind == CapsuleKind.Notice) {
        scope.launch {
            com.ganguydhrubo.aira.proactive.NoticeHintList.openTalk(context)
            idle = loadIdle()
            open()
            refresh()
        }
        return
    }
    if (v.kind == CapsuleKind.Idle) {
        openIdle()
        return
    }
    open()
    refresh()
    scope.launch {
        val fresh = loadIdle()
        if (fresh != idle) {
            idle = fresh
            refresh()
        }
    }
}

/** Expand the card: first record the position of the dot right now, and the card grows out from that side. */
internal fun CapsuleController.open() {
    if (!expanded) anchorY = placedY + (window?.height ?: 0) / 2
    expanded = true
    closing = false
    syncWindowVisibility()
}

/** Back to that conversation in Aira (the same entry as tapping the notification). */
internal fun CapsuleController.open(conversationId: String?) {
    runCatching { context.startActivity(TaskService.openAppIntent(context, conversationId)) }
        .onFailure { Log.w(TAG, "could not open Aira from capsule", it) }
}

/** A tap outside the window: first close the enlarged picture, then collapse the card. */
internal fun CapsuleController.outside() {
    when {
        zoomed -> zoom(false)
        expanded -> collapse()
    }
}

internal fun CapsuleController.freshChat(fresh: Boolean) {
    idle = idle?.copy(fresh = fresh)
    refresh()
}

/** Collapse the card: the input box is closed right away (focus goes back to the app below), and the card really collapses only after it shrinks back to the position of the dot ([closed]); with animations off it collapses directly. */
internal fun CapsuleController.collapse() {
    if (!expanded) return
    closeInput()
    if (closing) return
    if (animationsOff(context) || card == null) {
        resetCard()
        refresh()
        return
    }
    closing = true
    syncWindowVisibility()
}

internal fun CapsuleController.closed() {
    if (!closing) return
    resetCard()
    refresh()
}

/** The origin of card scaling: the side where the dot is docked, with a height equal to where the dot center lies on the card (the top or bottom edge when it goes beyond the card). */
internal fun CapsuleController.cardOrigin(size: Size): TransformOrigin {
    val y = if (size.height > 0f) ((anchorY - cardTop) / size.height).coerceIn(0f, 1f) else 0f
    return TransformOrigin(if (dock.side == DockSide.Right) 1f else 0f, y)
}

internal fun CapsuleController.runFor(key: String): TaskRun? = tasks.runs.value.firstOrNull { it.key == key }

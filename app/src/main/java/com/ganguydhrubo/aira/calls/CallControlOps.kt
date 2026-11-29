package com.ganguydhrubo.aira.calls

import com.ganguydhrubo.aira.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.map
import com.ganguydhrubo.aira.calls.CallRuntime.Tracked
import com.ganguydhrubo.aira.calls.CallRuntime.Work
import com.ganguydhrubo.aira.calls.CallRuntime.Companion.CALL_CHANGED

// Call runtime: dialing, answering, key presses, hang-up and takeover
/** [ownerConversationId]: the conversation of the task that started this call; the task is identified at this point, and the front desk in the call reads its state. */
suspend fun CallRuntime.dial(
    number: String,
    simId: String? = null,
    task: CallTaskBrief? = null,
    ownerConversationId: String? = null,
): CallActionResult = onMain {
    val taskSnapshot = try {
        task?.validatedSnapshot()
    } catch (e: IllegalArgumentException) {
        return@onMain report(e.message ?: "This dial brief is invalid")
    }
    prerequisite()?.let { return@onMain report(it) }
    if (lockedDial != null) return@onMain report("Please cancel the scheduled lock-screen dial first")
    val normalized = CallPolicy.outgoingNumber(number) ?: return@onMain report("Only ordinary numbers are supported, not emergency numbers, short numbers or control codes")
    if (isEmergency(normalized) != false) return@onMain report("Emergency numbers or numbers whose safety cannot be confirmed cannot be dialed")
    if (liveCalls().isNotEmpty() || work != null || managedCallPresent() != false) {
        return@onMain report("A call already exists or idleness cannot be confirmed, call not placed")
    }
    readSims()
    prerequisite()?.let { return@onMain report(it) }
    if (lockedDial != null) return@onMain report("Please cancel the scheduled lock-screen dial first")
    if (liveCalls().isNotEmpty() || work != null || managedCallPresent() != false) {
        return@onMain report("A call already exists or idleness cannot be confirmed, call not placed")
    }
    val config = settings.state.value
    val picked = CallPolicy.chooseOutgoingSim(sims.map { it.info }, simId, config.defaultOutgoingSimId)
        ?: return@onMain report(when {
            simId == null && config.defaultOutgoingSimId != null -> "The saved default dialing SIM is no longer available, please choose again"
            sims.isEmpty() -> "No SIM is available for carrier calls"
            else -> "Please choose a valid SIM, or explicitly choose the system default SIM"
        })
    val sim = sims.single { it.info.id == picked.id }
    val ownerTask = ownerConversationId?.let { app.taskState.run(it)?.state }
    // A task dispatched by the front desk runs in a hidden sub-session, and the owner looks at its front-desk session
    val ownerConversation = ownerConversationId?.let { app.conversations.deskParent(it) ?: it }
    val attempt = Work(CallDirection.OUTGOING, config, requestedNumber = normalized, sim = sim, task = taskSnapshot,
        ownerTask = ownerTask, ownerConversationId = ownerConversation)
    startWork(attempt)
    awaitResult(attempt)
}

suspend fun CallRuntime.answer(expectedCallId: String? = null): CallActionResult = onMain {
    prerequisite()?.let { return@onMain report(it) }
    val call = liveCalls().singleOrNull()
    if (expectedCallId != null && call?.id != expectedCallId) return@onMain report(CALL_CHANGED)
    if (call == null || call.direction != CallDirection.INCOMING || call.phase != CallPhase.RINGING ||
        call.suppressed || !carrierCall(call.call)) {
        return@onMain report("There is no single-line carrier incoming call to answer")
    }
    work?.let {
        if (it.track === call && it.direction == CallDirection.INCOMING && it.stopReason.value == null) {
            // An explicit answer for this exact call takes priority over a scheduled answer.
            if (!it.answerSent) {
                it.manualAnswerRequested = true
                it.autoDelayEndsAt = null
                it.skipAutoDelay.complete(Unit)
                detail = app.getString(R.string.calls_notification_answer_preparing)
                publish()
            }
            return@onMain awaitResult(it)
        }
        return@onMain report("An AI call is already in progress")
    }
    val attempt = Work(CallDirection.INCOMING, settings.state.value, track = call, expectedCallId = expectedCallId)
    startWork(attempt)
    awaitResult(attempt)
}

/** Explicitly bound to the displayed carrier call; remains usable after AI handoff. */
suspend fun CallRuntime.sendDtmf(expectedCallId: String, digits: String): CallActionResult = onMain {
    val target = liveCalls().singleOrNull()?.takeIf { it.id == expectedCallId }
        ?: return@onMain fail(CALL_CHANGED)
    val result = sendCallDtmf(target, digits)
    CallActionResult(result.status == "submitted", dtmfMessage(result))
}

internal suspend fun CallRuntime.sendCallDtmf(target: Tracked, digits: String, owner: Work? = null): CallDtmfResult {
    fun owned(): Boolean = settings.state.value.enabled && tracked[target.call] === target &&
        target.phase == CallPhase.ACTIVE && liveCalls().singleOrNull() === target &&
        target.service.tracks(target.call) && carrierCall(target.call) &&
        (owner == null || (work === owner && owner.track === target && owner.bridging &&
            owner.stopReason.value == null && !target.suppressed && sameActiveMuteTarget(owner, target)))
    val result = try {
        dtmf.send(digits, stillOwned = ::owned,
            play = { digit -> target.call.playDtmfTone(digit) },
            stop = { target.call.stopDtmfTone() },
            budget = if (owner != null) target.dtmfBudget else null)
    } catch (cancelled: CancellationException) {
        recordDtmfStatus(target, owner, "Key sending stopped")
        throw cancelled
    }
    recordDtmfStatus(target, owner, dtmfMessage(result))
    return result
}

internal fun CallRuntime.recordDtmfStatus(target: Tracked, owner: Work?, message: String) {
    // Deliberately keep the keys out of transcript, history, notifications and logs.
    owner?.let { appendTranscript(it.transcript, "system", message) }
    if (tracked[target.call] === target && liveCalls().singleOrNull() === target) {
        if (liveTranscriptCallId == target.id) appendTranscript(liveTranscript, "system", message)
        if (target.phase == CallPhase.ACTIVE) detail = message
        publish()
    }
}

internal fun CallRuntime.dtmfMessage(result: CallDtmfResult): String = when (result.status) {
    "submitted" -> "Submitted ${result.sentDigits} keys, waiting for the other party to respond"
    "partial" -> "Submitted ${result.sentDigits}/${result.requestedDigits} keys, sending was interrupted"
    "invalid_digits" -> "Please enter 1 to 32 keys, only 0-9, * and #"
    "busy" -> "Keys are being sent, please try again later"
    "budget_exceeded" -> "The AI key-press limit for this call has been reached, you can take over manually and use the keypad"
    "unavailable" -> "The call or AI control changed, key sending stopped"
    else -> "Key sending could not be completed, please wait for the other party to respond and then try again"
}

suspend fun CallRuntime.hangup(expectedCallId: String? = null): CallActionResult = onMain {
    if (!settings.state.value.enabled || !armed) return@onMain report("The AI call is not ready yet")
    val call = liveCalls().singleOrNull()
    if (expectedCallId != null && call?.id != expectedCallId) return@onMain report(CALL_CHANGED)
    if (call == null || call.phase == CallPhase.DISCONNECTING || !carrierCall(call.call)) {
        return@onMain report("There is no single-line carrier call to hang up")
    }
    // Shared by local and validated remote hangup; stop keys before waiting for AI cleanup.
    dtmf.cancelPending()
    call.suppressed = true
    val active = cancelWork("The user hung up")
    val cleaned = awaitCleanup(active)
    val endedMessage = if (cleaned) "Android confirmed the call ended" else "Android confirmed the call ended; audio recovery is not yet confirmed"
    if (confirmedEnded(call)) return@onMain ok(endedMessage)
    if (!isCurrentCall(call, expectedCallId) || call.phase == CallPhase.DISCONNECTING) return@onMain report(CALL_CHANGED)
    if (runCatching {
            if (call.phase == CallPhase.RINGING) call.call.reject(false, null) else call.call.disconnect()
        }.isFailure) return@onMain report("Android could not send the hang-up request")
    val ended = waitFor(CallPolicy.CONTROL_TIMEOUT_MS) { confirmedEnded(call) } || confirmedEnded(call)
    if (ended) ok(endedMessage) else report("Android has not yet confirmed the call ended, please check the system phone screen")
}

suspend fun CallRuntime.cancelAutoAnswer(expectedCallId: String? = null): CallActionResult = onMain {
    val current = work
    val target = current?.track
    if (current == null || target == null || !isPendingAutoAnswer(current, target) ||
        !isCurrentCall(target, expectedCallId)) {
        return@onMain fail("There is no auto-answer to cancel")
    }
    val active = cancelWork("This AI answer was cancelled")
    if (!awaitCleanup(active)) return@onMain fail("AI answering was cancelled, cleanup is not yet confirmed")
    if (isCurrentCall(target, expectedCallId) && target.phase == CallPhase.RINGING) ok("AI answering was cancelled, the phone keeps ringing")
    else ok("This AI answer was cancelled")
}

suspend fun CallRuntime.takeover(): CallActionResult = takeover(null)

internal suspend fun CallRuntime.takeover(callId: String?): CallActionResult = onMain {
    val current = work
    if (current == null || (callId != null && callId != current.id)) return@onMain fail("This AI call has ended")
    dtmf.cancelPending()
    current.track?.suppressed = true
    val active = cancelWork(if (current.pendingRing) "This AI answer was cancelled" else "The AI was stopped and the call was handed to the system dialer")
    if (awaitCleanup(active)) ok(detail ?: "The AI was stopped")
    else report("The AI was stopped, call audio recovery is not yet confirmed, please check the system phone screen")
}

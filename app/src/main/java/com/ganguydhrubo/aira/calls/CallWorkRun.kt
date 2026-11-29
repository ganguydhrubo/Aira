package com.ganguydhrubo.aira.calls

import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.telecom.PhoneAccount
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.util.Log
import com.ganguydhrubo.aira.BuildConfig
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.voice.cascade.CallUse
import com.ganguydhrubo.aira.voice.cascade.CascadeCallProvider
import com.ganguydhrubo.aira.voice.model.VoiceErrorCategory
import com.ganguydhrubo.aira.voice.model.VoiceModelError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.ganguydhrubo.aira.calls.CallRuntime.CallProblem
import com.ganguydhrubo.aira.calls.CallRuntime.MediaStage
import com.ganguydhrubo.aira.calls.CallRuntime.Work
import com.ganguydhrubo.aira.calls.CallRuntime.Companion.MAX_MEDIA_DIAGNOSTICS
import com.ganguydhrubo.aira.calls.CallRuntime.Companion.PHONE_DTMF_PROMPT
import com.ganguydhrubo.aira.calls.CallRuntime.Companion.FAREWELL_ENDING
import com.ganguydhrubo.aira.calls.CallRuntime.Companion.TOKEN

// Call runtime: running one AI call, the wake lock and cancellation
internal fun CallRuntime.startWork(attempt: Work) {
    check(work == null)
    work = attempt
    detail = app.getString(
        if (attempt.automatic) R.string.calls_answer_pending else R.string.calls_notification_preparing,
    )
    if (attempt.automatic) {
        attempt.autoDelayEndsAt = SystemClock.elapsedRealtime() + attempt.config.autoAnswerDelaySeconds * 1_000L
    }
    attempt.job = scope.launch(start = CoroutineStart.LAZY) { runWork(attempt) }
    publish()
    attempt.job?.start()
}

internal suspend fun CallRuntime.waitAutoAnswerDelay(w: Work) {
    while (w.automatic) {
        val remaining = (w.autoDelayEndsAt ?: break) - SystemClock.elapsedRealtime()
        if (remaining <= 0L) break
        withTimeoutOrNull(minOf(1_000L, remaining)) { w.skipAutoDelay.await() }
        publish()
    }
    w.autoDelayEndsAt = null
    detail = app.getString(R.string.calls_notification_answer_preparing)
    publish()
}

/** A user-confirmed outgoing attempt owns a temporary lease, independent of auto-answer. */
internal suspend fun CallRuntime.ensureOutgoingForegroundService(w: Work) {
    if (standbyService == null) {
        if (!requestCallForegroundService(incoming = false)) {
            throw CallProblem(standbyStartError ?: "The outgoing-call background service could not start, call not placed")
        }
        if (!awaitCallForegroundReady(
                isStarting = { standbyStarting },
                isReady = { work === w && standbyService?.leaseAvailable == true },
            )) {
            throw CallProblem(standbyStartError ?: "Android did not confirm the outgoing-call background service started, call not placed")
        }
    }
    requireOutgoingForegroundService(w)
}

internal fun CallRuntime.requireOutgoingForegroundService(w: Work) {
    val leaseReady = standbyService?.leaseAvailable == true && CallStandbyService.notificationsAvailable(app)
    if (work !== w || !leaseReady || !hasOutgoingForegroundWork()) {
        throw CallProblem(standbyStartError ?: "The outgoing-call background service is unavailable, the AI did not carry out further actions")
    }
}

internal suspend fun CallRuntime.runWork(w: Work) {
    try {
        if (!notifications.show(w.id, detail.orEmpty(), ringing = w.direction == CallDirection.INCOMING)) {
            throw CallProblem("AI call notifications must be turned on so the call can be cancelled or taken over at any time")
        }
        if (!interactiveForeground()) acquireCallWakeLock(w, 20_000L)
        if (w.direction == CallDirection.OUTGOING) ensureOutgoingForegroundService(w)
        if (w.automatic) waitAutoAnswerDelay(w)
        prerequisite(ignoreWork = true)?.let { throw CallProblem(it) }
        validateTarget(w)
        val helper = shell ?: throw CallProblem("The Aira built-in helper is not connected")
        val migrated = realtimeController.migrated
        val standard = standardCalls
        // Standard call: the state of the owning task is given to the call front desk as a trailing note every turn, and the system prompt stays byte-identical
        val ownerBackground = w.ownerTask?.let(PhoneDesk::background)
        val provider = if (standard) CascadeCallProvider(cascade, CallUse.Phone, background = ownerBackground,
            meter = w.ownerConversationId?.let(app.conversations::meter)) else if (migrated) {
            try {
                realtimeController.callProvider()
            } catch (e: VoiceModelError) {
                throw CallProblem("The real-time voice configuration is unavailable, please check the voice model")
            }
        } else ProfileRealtimeProvider()
        val profile = if (migrated) {
            activeVoiceProfile()
        } else {
            voiceProfiles.get(w.config.activeVoiceProfileId)
                ?: throw CallProblem("The real-time voice configuration is unavailable, please choose again")
        }
        val credentials = if (standard) VolcRealtimeCredentials() else if (migrated) {
            try {
                realtimeController.credentials()
            } catch (e: VoiceModelError) {
                throw CallProblem("The real-time voice credentials are unavailable, please save them again")
            }
        } else {
            withContext(Dispatchers.IO) { voiceProfiles.credentials(profile.id) }
                ?: throw CallProblem("The real-time voice credentials are unavailable, please save them again")
        }
        if (!probeAudio()) throw CallProblem(audioDetail ?: "Two-way call audio is not available on this device")
        if (shell !== helper || w.config.audioMode != settings.state.value.audioMode) {
            throw CallProblem("The call audio settings changed, please try again")
        }
        validateTarget(w)
        val ownerRules = withContext(Dispatchers.IO) {
            runCatching { instructions.promptSnapshot() }
                .getOrElse { throw CallProblem("Cannot read the call brief, the AI did not operate the phone") }
        }
        validateTarget(w)
        // The existing call prompt comes first and the call front-desk instructions after; a real-time call writes the state of the owning task at the opening into the prompt, and pushes it again when it changes
        val systemPrompt = PhoneDesk.systemPrompt(
            CallPolicy.prompt(w.config.systemPrompt, w.direction, ownerRules, task = w.task) + PHONE_DTMF_PROMPT,
            task = w.task.takeIf { w.direction == CallDirection.OUTGOING },
            openingOwnerTask = if (standard) null else PhoneDesk.renderOwnerTask(w.ownerTask?.value),
            canCue = PhoneDesk.canCue(standard, profile.protocol),
        )
        try {
            provider.validate(profile, systemPrompt, enablePhoneDtmf = true)
        } catch (_: IllegalArgumentException) {
            throw CallProblem("The real-time voice configuration or this brief is invalid, the AI did not operate the phone; please check the configuration or shorten the brief")
        } catch (_: VoiceModelError) {
            throw CallProblem("The real-time voice configuration is unavailable, the AI did not operate the phone")
        }
        val session = startCallSession(
            direction = w.direction,
            connect = {
                validateSessionTarget(w, helper)
                w.mediaStage = MediaStage.VOLC_CONNECT
                val connected = withTimeoutOrNull(5_000L) {
                    provider.connect(profile, credentials, systemPrompt, enablePhoneDtmf = true)
                        .also { w.session = it } // Adopt before the timeout/cancellation boundary.
                } ?: throw CallProblem("The real-time voice connection timed out, the AI did not take over")
                if (!connected.setMuted(true)) throw CallProblem("The real-time voice service did not become ready")
                validateSessionTarget(w, helper)
                connected
            },
            awaitCarrier = {
                if (!withContext(Dispatchers.IO) { access.ready() }) {
                    armed = false
                    throw CallProblem("The system call-management permission is unavailable, the AI did not operate the phone")
                }
                prerequisite(ignoreWork = true)?.let { throw CallProblem(it) }
                val ringingCall = w.track
                if (w.automatic && ringingCall != null && (ringingCall.initialRingPolicy?.incomingScope == IncomingScope.STRANGERS ||
                        settings.state.value.incomingScope == IncomingScope.STRANGERS)) {
                    val number = ringingCall.number
                    if (number == null || !isUnsavedNumber(number) || ringingCall.number != number) {
                        throw CallProblem(app.getString(R.string.calls_strangers_note))
                    }
                }
                validateTarget(w)
                w.mediaStage = MediaStage.TELECOM_CONNECT
                if (w.direction == CallDirection.INCOMING) {
                    val target = w.track ?: throw CallProblem("The incoming call has ended")
                    w.answerSent = true
                    w.telecomActionIssued = true
                    detail = "Waiting for Android to confirm the answer"
                    if (runCatching { target.call.answer(VideoProfile.STATE_AUDIO_ONLY) }.isFailure) {
                        throw CallProblem("Android could not send the answer request")
                    }
                    publish()
                } else {
                    if (liveCalls().isNotEmpty() || managedCallPresent() != false) throw CallProblem("A call already exists or idleness cannot be confirmed, call not placed")
                    val sim = w.sim ?: throw CallProblem("No SIM is available")
                    val number = w.requestedNumber ?: throw CallProblem("No phone number is available")
                    // Recheck the chosen account before placing the call; Telecom must not fall
                    // back to another SIM if the selection disappeared during preparation.
                    readSims()
                    if (w.lockedDialTicket != null && !withContext(Dispatchers.IO) { access.ready() }) {
                        armed = false
                        throw CallProblem("The system call-management permission is unavailable, lock-screen dialing was not done")
                    }
                    if (sims.none { it.handle == sim.handle }) throw CallProblem("The chosen dialing SIM is no longer available, please choose again")
                    prerequisite(ignoreWork = true)?.let { throw CallProblem(it) }
                    if (liveCalls().isNotEmpty() || managedCallPresent() != false) throw CallProblem("A call already exists or idleness cannot be confirmed, call not placed")
                    if (isEmergency(number) != false) throw CallProblem("Cannot confirm that this number is safe to dial")
                    val extras = Bundle().apply {
                        putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, sim.handle)
                        putBundle(TelecomManager.EXTRA_OUTGOING_CALL_EXTRAS, Bundle().apply { putString(TOKEN, w.id) })
                    }
                    validateLockedDial(w)
                    requireOutgoingForegroundService(w)
                    w.placed = true
                    w.telecomActionIssued = true
                    val issued = try {
                        checkNotNull(telecom).placeCall(Uri.fromParts(PhoneAccount.SCHEME_TEL, number, null), extras)
                        true
                    } catch (_: SecurityException) {
                        false
                    } catch (_: RuntimeException) {
                        false
                    }
                    lockedDial?.takeIf { it.ticket === w.lockedDialTicket }?.let {
                        finishLockedDial(it, if (issued) "Waiting for Android to confirm the lock-screen dial" else "Android refused the lock-screen dial")
                    }
                    if (!issued) {
                        throw CallProblem("Android refused the dial")
                    }
                    if (!waitFor(CallPolicy.DIAL_TIMEOUT_MS) { w.track != null }) {
                        throw CallProblem("No Android call callback was received for this number, please check the system dialer")
                    }
                }
                val limit = if (w.direction == CallDirection.INCOMING) CallPolicy.CONTROL_TIMEOUT_MS else 55_000L
                if (!waitFor(limit) { w.track?.phase == CallPhase.ACTIVE }) {
                    throw CallProblem("Android did not confirm the call connected, the phone is left to the system")
                }
                val target = w.track ?: throw CallProblem("The call has ended")
                if (!carrierCall(target.call) || liveCalls().singleOrNull() !== target) {
                    throw CallProblem("The current call cannot be safely taken over by the AI")
                }
                w.activeAt = System.currentTimeMillis()
                w.activeElapsed = SystemClock.elapsedRealtime()
                acquireCallWakeLock(w)
                w.bridging = true
                detail = "Connected, setting up two-way audio"
                publish()
            },
        )
        runAudio(w, helper, session, pushOwnerTask = !standard, canCue = PhoneDesk.canCue(standard, profile.protocol))
    } catch (e: CancellationException) {
        // Coroutine cancellation may carry a secondary descriptor-close exception.
        if (BuildConfig.DEBUG) e.suppressed.take(MAX_MEDIA_DIAGNOSTICS).forEach { debugMediaException(w, it) }
        throw e
    } catch (e: CallProblem) {
        debugMediaException(w, e)
        w.stopReason.record(e.message ?: "The AI call was not ready")
    } catch (e: CallMediaFailure) {
        debugMediaException(w, e)
        if (w.stopReason.value == null) {
            w.stopReason.record(shellAudioFailure(w) ?: e.message ?: "The call audio was disconnected")
        }
    } catch (e: VolcRealtimeException) {
        debugMediaException(w, e)
        w.stopReason.record(when (e.kind) {
            VolcRealtimeException.Kind.AUTH -> "The real-time voice service rejected authentication, please check the call voice credentials and whether the service is activated"
            VolcRealtimeException.Kind.RATE_LIMITED -> "Real-time voice reached the service limit, the phone is left to the system"
            VolcRealtimeException.Kind.TIMEOUT, VolcRealtimeException.Kind.NETWORK -> "The real-time voice connection is unavailable, the phone is left to the system"
            VolcRealtimeException.Kind.BACKPRESSURE -> "Real-time audio is congested, the phone is left to the system"
            else -> "The real-time voice service could not continue, please check the call configuration"
        })
    } catch (e: VoiceModelError) {
        debugMediaException(w, e)
        w.stopReason.record(when (e.category) {
            VoiceErrorCategory.AUTH_FAILED -> "The real-time voice service rejected authentication, please check the call voice credentials and whether the service is activated"
            VoiceErrorCategory.RATE_LIMITED -> "Real-time voice reached the service limit, the phone is left to the system"
            VoiceErrorCategory.TIMEOUT, VoiceErrorCategory.NETWORK -> "The real-time voice connection is unavailable, the phone is left to the system"
            else -> "The real-time voice service could not continue, please check the call configuration"
        })
    } catch (e: Exception) {
        debugMediaException(w, e)
        w.stopReason.record("The AI audio connection failed, the phone is left to the system")
    } finally {
        withContext(NonCancellable) {
            w.mediaStage = MediaStage.RELEASE
            runCatching { w.session?.close() }.onFailure { debugMediaException(w, it) }
            val restored = try { restoreAudio(w) } finally { releaseCallWakeLock(w) }
            if (w.stopReason.value == FAREWELL_ENDING) {
                val target = w.track
                val ended = target != null && (confirmedEnded(target) ||
                    waitFor(CallPolicy.CONTROL_TIMEOUT_MS) { confirmedEnded(target) } || confirmedEnded(target))
                w.stopReason.refine(FAREWELL_ENDING, if (ended) "The call is wrapped up and Android has hung up"
                    else "The call is wrapped up, Android did not confirm hang-up, and it was handed back to the system")
            }
            val reason = w.stopReason.value ?: "The AI has exited, the phone is left to the system"
            if (BuildConfig.DEBUG) w.mediaCounters.playbackDiagnostic()?.let { Log.d("AiraCallMedia", "playback $it") }
            w.track?.let {
                if (w.telecomActionIssued) {
                    val answeredByAi = w.aiActive && w.direction == CallDirection.INCOMING
                    val summaryRequested = settings.state.value.summaryEnabled && w.transcript.isNotEmpty()
                    val record = CallRecord(w.id, it.number, w.direction, w.activeAt ?: it.createdAt,
                        System.currentTimeMillis(), reason, w.transcript.toList(), task = w.task,
                        audioReport = w.mediaCounters.recordReport(),
                        summaryStatus = if (summaryRequested) SummaryStatus.PENDING else SummaryStatus.NOT_REQUESTED)
                    scope.launch {
                        records.append(record)
                        if (answeredByAi) notifications.completed(w.id, record.number, w.direction,
                            summaryPending = summaryRequested)
                        if (summaryRequested) summarizeCall(w.id, record.transcript)
                    }
                }
            }
            if (work === w) {
                lockedDial?.takeIf { it.ticket === w.lockedDialTicket }?.let {
                    finishLockedDial(it, reason, cancelUnplacedWork = false)
                }
                work = null
                detail = if (restored) reason else "$reason; audio recovery is not yet confirmed"
                if (w.lockedDialTicket != null) lockedDialDetail = detail
                stopBackgroundStandbyIfUnneeded()
                if (w.telecomActionIssued && w.track?.phase == CallPhase.ACTIVE) notifications.handoff()
                else notifications.clear()
                publish()
            }
            w.result.complete(fail(detail ?: reason))
            w.cleaned.complete(restored)
        }
    }
}

/** Only a pending AI attempt or active call can hold a timed partial wake lock. */
internal fun CallRuntime.acquireCallWakeLock(w: Work, timeoutMs: Long = CallStandbyPolicy.activeWakeBudgetMs(w.config.maxCallSeconds)) {
    releaseCallWakeLock(w)
    runCatching {
        val power = app.getSystemService(PowerManager::class.java) ?: return
        val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Aira:ActiveCall")
        lock.setReferenceCounted(false)
        w.wakeLock = lock
        lock.acquire(timeoutMs)
    }.onFailure { debugMediaException(w, it) }
}

internal fun CallRuntime.releaseCallWakeLock(w: Work) {
    val lock = w.wakeLock ?: return
    w.wakeLock = null
    runCatching { if (lock.isHeld) lock.release() }.onFailure { debugMediaException(w, it) }
}

internal fun CallRuntime.cancelWork(reason: String): Work? {
    val active = work ?: return null
    active.stopReason.record(reason)
    active.track?.suppressed = true
    active.job?.cancel()
    publish()
    return active
}

internal suspend fun CallRuntime.awaitCleanup(w: Work?): Boolean =
    w == null || withTimeoutOrNull(CallPolicy.CONTROL_TIMEOUT_MS) { w.cleaned.await() } == true

internal suspend fun CallRuntime.awaitResult(w: Work): CallActionResult = try {
    w.result.await()
} catch (e: CancellationException) {
    if (!w.telecomActionIssued && !w.automatic && work === w) cancelWork("The action was cancelled, the phone is left to the system")
    throw e
}

internal suspend fun CallRuntime.waitFor(timeout: Long, test: () -> Boolean): Boolean =
    withTimeoutOrNull(timeout) { changes.first { test() }; true } == true

package com.ganguydhrubo.aira.voice

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * A hold-to-talk session: the two engines (the phone's built-in recognition and provider transcription) look the same to the UI:
 * the UI only collects [events], calls [release] on release and [cancel] on cancel, and need not care which engine is behind.
 */
sealed interface SpeechEvent {
    /** 0..1, for drawing the waveform. */
    data class Level(val value: Float) : SpeechEvent

    /** The full text heard up to now: [tail] is the last few words that may still change, and the rest is [stable]. */
    data class Partial(val stable: String, val tail: String) : SpeechEvent

    /** Provider: converting after release. */
    data object Converting : SpeechEvent

    /** The final text; an empty string = not understood. */
    data class Final(val text: String) : SpeechEvent

    data class Failed(val why: SpeechFailure) : SpeechEvent
}

sealed interface SpeechFailure {
    data object NoPermission : SpeechFailure
    data object Busy : SpeechFailure
    data object Network : SpeechFailure
    /** The local recorder could not start (the recording used for provider transcription): another app may be holding it; a recognition service initialisation failure is explained separately. */
    data object MicUnavailable : SpeechFailure
    /**
     * The recognition service reported a recording error (ERROR_AUDIO): even with the recording permission granted nothing may be recorded, for example when the system's master microphone-usage switch is off,
     * or the microphone was turned off separately in the system permission manager. The UI uses this to explain where to look.
     */
    data object AudioError : SpeechFailure
    /**
     * The recognition service says there is no permission, and it can be found out that it is the service itself (another app) that lacks the recording permission, not Aira (see [SpeechServiceMic]).
     * The UI explains accordingly and takes the user to that app's settings page.
     */
    data class ServiceNoPermission(val service: SpeechServiceTarget) : SpeechFailure
    data class Provider(val error: Exception) : SpeechFailure
    data class Unavailable(val why: SpeechEngineSpec.Why) : SpeechFailure
}

interface SpeechSession {
    /** Only one collector; each event is delivered once, and the flow ends after [SpeechEvent.Final]/[SpeechEvent.Failed] or after [cancel]. */
    val events: Flow<SpeechEvent>

    /** Whether words can appear as you speak (true for system and native streaming ASR, false for whole-file transcription). */
    val live: Boolean

    /**
     * Held for as long as you like: streaming recognition that uploads as you speak and does not gather a whole recording, is not subject to the 60-second cap of hold-to-talk, and has no countdown.
     * False by default (the phone's built-in recognition, whole-recording transcription and the other engines keep the cap as before).
     */
    val unlimited: Boolean get() = false

    /** Release: finish and give Final. */
    fun release()

    /** Drop it; idempotent. */
    fun cancel()
}

/**
 * The session's event outlet: an unbounded buffer, so nothing is lost if the UI starts collecting a little later; it is closed after the end event is sent.
 * On cancel, what has not yet been collected is dropped along with it - the user no longer wants this one, and a late result must not pop up.
 */
internal class SessionEvents {
    private val channel = Channel<SpeechEvent>(Channel.UNLIMITED)

    @Volatile
    var cancelled = false
        private set

    @Volatile
    var finished = false
        private set

    val flow: Flow<SpeechEvent> = channel.receiveAsFlow().filter { !cancelled }

    fun send(e: SpeechEvent) {
        if (!finished && !cancelled) channel.trySend(e)
    }

    /** Sends the last event and closes; does nothing if already ended or cancelled. Returns whether it really sent this time. */
    @Synchronized
    fun finish(e: SpeechEvent): Boolean {
        if (finished || cancelled) return false
        finished = true
        channel.trySend(e)
        channel.close()
        return true
    }

    /** Returns whether this was the first cancel. */
    @Synchronized
    fun cancel(): Boolean {
        if (cancelled) return false
        cancelled = true
        channel.close()
        return true
    }
}

/** A session that cannot be used from the start (no permission, engine unavailable): sends only one Failed. */
internal class FailedSession(why: SpeechFailure) : SpeechSession {
    private val out = SessionEvents().also { it.finish(SpeechEvent.Failed(why)) }
    override val events: Flow<SpeechEvent> = out.flow
    override val live = false
    override fun release() {}
    override fun cancel() { out.cancel() }
}

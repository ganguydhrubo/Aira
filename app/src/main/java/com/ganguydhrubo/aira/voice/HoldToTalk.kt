package com.ganguydhrubo.aira.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The hold-to-talk state machine: press, swipe up to cancel or send directly, release, finish at the limit, receive the session's events, and work out what the UI should show right now.
 * It touches neither the UI nor the gestures, and is shared by the chat input bar and the floating capsule; the session is opened by the caller and handed in ([press]),
 * events are received by the caller and passed in ([onEvent]), and [tick] is called periodically by the caller while held (timing, finishing at [maxMs]; no finishing when the session has no cap).
 * When the session ends by itself while the finger is still down (the phone's built-in recognition does not reopen after a stretch is spoken, or an error midway after words were already heard): the result is kept first,
 * and when the finger leaves it is handled by where the finger lands then - if it rests on cancel it is dropped, otherwise it is handed out; so words are not sent when the user wants to cancel.
 * Called on only one thread (the main thread).
 */
class HoldToTalk(private val clock: () -> Long, private val maxMs: Long = 60_000, private val minMs: Long = 500) {
    sealed interface State {
        data object Idle : State

        /**
         * While held (or just released and the phone's built-in recognition is still finishing): [stable] is the settled words, and [tail] is the last few words at the end that may still change.
         * [ended]: the finger is still down but the session has already ended and the result is kept waiting for release.
         * [sendArmed]: the finger is on "Release to send" (inside the "listening" card of the input field), and after release the words are sent directly and do not go into the input field.
         * [unlimited]: this time has no cap (see [SpeechSession.unlimited]) and no countdown.
         */
        data class Listening(
            val stable: String,
            val tail: String,
            val level: Float,
            val elapsedMs: Long,
            val cancelArmed: Boolean,
            val live: Boolean,
            val ended: Boolean = false,
            val sendArmed: Boolean = false,
            val unlimited: Boolean = false,
        ) : State

        /** Provider: converting to text after release. */
        data object Converting : State

        /** What the UI takes to fill the input field (sent directly when [send]) and then [reset]. */
        data class Done(val text: String, val send: Boolean = false) : State

        /** null = not understood (nothing was recognised, or the press was too short). */
        data class Problem(val why: SpeechFailure?) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private var session: SpeechSession? = null
    private var startedAt = 0L
    /** Already released (or at the limit) and handed to the session to finish; it is not called again for a later release or a later limit. */
    private var released = false
    /** The result the session already gave while the finger was still down (Done or Problem(null)), waiting for release to hand it out. */
    private var pending: State? = null
    /** On release the finger was on "Release to send": the final result arriving later is sent directly. */
    private var sendOnFinal = false

    fun press(session: SpeechSession) {
        // There is still a previous segment not finished (rare, for example the previous one is still converting): the user pressed again this time, so the previous one is dropped
        this.session?.cancel()
        this.session = session
        startedAt = clock()
        released = false
        pending = null
        sendOnFinal = false
        _state.value = State.Listening("", "", 0f, 0, cancelArmed = false, live = session.live, unlimited = session.unlimited)
    }

    /** The finger moved up [upPx] from the press point; past [thresholdPx] means "Release to cancel", and moving back restores it. */
    fun drag(upPx: Float, thresholdPx: Float) = armCancel(upPx > thresholdPx)

    /** Whether the finger is on "Cancel" right now; the floating capsule's landing point is not a swipe-up distance, and it tells it here directly. */
    fun armCancel(armed: Boolean) = aim(cancel = armed, send = false)

    /** Where the finger lands right now: cancel, send directly, or neither (release fills the input field). The two are never true at the same time, and cancel takes priority. */
    fun aim(cancel: Boolean, send: Boolean) {
        val s = _state.value as? State.Listening ?: return
        if (released) return
        val sending = send && !cancel
        if (cancel != s.cancelArmed || sending != s.sendArmed) _state.value = s.copy(cancelArmed = cancel, sendArmed = sending)
    }

    fun release() {
        val s = _state.value as? State.Listening ?: return
        if (released) return
        val early = pending
        val current = session
        if (current == null && early == null) return
        when {
            s.cancelArmed -> {
                current?.cancel()
                session = null
                pending = null
                _state.value = State.Idle
            }
            // A press that is too short is mostly an accidental touch: do not convert it (a provider's would also cost quota), and treat it as not understood
            clock() - startedAt < minMs -> {
                current?.cancel()
                session = null
                pending = null
                _state.value = State.Problem(null)
            }
            // The session ended while the finger was still down: only now is the kept result handed out
            early != null -> {
                pending = null
                _state.value = if (early is State.Done) early.copy(send = s.sendArmed) else early
            }
            current != null -> {
                released = true
                sendOnFinal = s.sendArmed
                current.release()
                // Provider: the recorder takes a short while to stop before the Converting event arrives; show converting at the moment of release, so the input field does not first flash back to the placeholder
                if (!s.live) _state.value = State.Converting
            }
        }
    }

    /** Called periodically while held: updates the elapsed time; at [maxMs] it is handled as a release - recording stops by itself at the limit and gives no separate notice, so without finishing the words would be lost. */
    fun tick() {
        val s = _state.value as? State.Listening ?: return
        if (released || (session == null && pending == null)) return
        val elapsed = clock() - startedAt
        if (!s.unlimited && elapsed >= maxMs) {
            _state.value = s.copy(elapsedMs = maxMs)
            release()
        } else if (elapsed != s.elapsedMs) {
            _state.value = s.copy(elapsedMs = elapsed)
        }
    }

    fun onEvent(e: SpeechEvent) {
        if (session == null) return
        val now = _state.value
        when (e) {
            // After converting to text a provider's engine may deliver one more volume late: only accepted while listening
            is SpeechEvent.Level -> if (now is State.Listening) _state.value = now.copy(level = e.value)
            is SpeechEvent.Partial -> if (now is State.Listening) _state.value = now.copy(stable = e.stable, tail = e.tail)
            SpeechEvent.Converting -> _state.value = State.Converting
            is SpeechEvent.Final -> {
                session = null
                val text = e.text.trim()
                val result = if (text.isEmpty()) State.Problem(null) else State.Done(text, send = released && sendOnFinal)
                if (released || now !is State.Listening) {
                    _state.value = result
                } else {
                    // Finger still down: keep it first, and the UI shows the words heard as usual; if on release it rests on cancel it is dropped, otherwise it is handed out
                    pending = result
                    _state.value = now.copy(stable = text, tail = "", level = 0f, ended = true)
                }
            }
            is SpeechEvent.Failed -> {
                session = null
                val result = State.Problem(e.why)
                // An error need not wait for release (nothing more will be heard even if held); only when the finger rests on cancel is it kept first, and releasing on cancel gives no more notice
                if (!released && now is State.Listening && now.cancelArmed) {
                    pending = result
                    _state.value = now.copy(level = 0f, ended = true)
                } else {
                    _state.value = result
                }
            }
        }
    }

    /** Leaving the page, rotating the screen or the app going to the background: this segment is dropped and it goes back to normal. Can be called repeatedly. */
    fun dispose() {
        session?.cancel()
        session = null
        released = false
        pending = null
        sendOnFinal = false
        _state.value = State.Idle
    }

    /** After the UI has used [State.Done]/[State.Problem] it goes back to normal; it is not touched while listening or converting. */
    fun reset() {
        val s = _state.value
        if (s is State.Done || s is State.Problem) _state.value = State.Idle
    }

    companion object {
        /**
         * The spoken words are appended after the words already in the input field: when both neighbours are CJK text or full-width punctuation they are joined directly,
         * otherwise a space is added in between (not added again when the existing text ends with whitespace).
         */
        fun join(existing: String, spoken: String): String {
            if (existing.isEmpty()) return spoken
            if (spoken.isEmpty()) return existing
            val left = existing.last()
            if (left.isWhitespace()) return existing + spoken
            return if (isCjk(left) && isCjk(spoken.first())) existing + spoken else "$existing $spoken"
        }

        private fun isCjk(ch: Char): Boolean {
            val block = Character.UnicodeBlock.of(ch)
            if (block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION ||
                block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS
            ) return true
            return when (Character.UnicodeScript.of(ch.code)) {
                Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
                Character.UnicodeScript.HANGUL, Character.UnicodeScript.BOPOMOFO -> true
                else -> false
            }
        }
    }
}

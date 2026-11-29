package com.ganguydhrubo.aira.capsule

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.voice.ui.VoiceCopy
import com.ganguydhrubo.aira.voice.HoldToTalk
import com.ganguydhrubo.aira.voice.SpeechChoice
import com.ganguydhrubo.aira.voice.SpeechFailure
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.ganguydhrubo.aira.capsule.CapsuleController.Companion.NOTE_SENT_MS
import com.ganguydhrubo.aira.capsule.CapsuleController.Companion.NOTE_SHORT_MS
import com.ganguydhrubo.aira.capsule.CapsuleController.Companion.NOTE_LONG_MS

// Capsule: press to talk, the talk result, and the hint bar
/** Whether one can talk on the capsule right now: there is a panel window, it is not the "you handle it" one, and voice input is not turned off. */
internal fun CapsuleController.canTalk(): Boolean = panelWindow != null && !isBar() && !edgeHidden &&
    (context.applicationContext as AiraApp).speech.choice.value != SpeechChoice.Off

/** Screen reader "Talk": if not talking, start (there is no finger, so it can only send); if talking, send. */
internal fun CapsuleController.toggleTalk() {
    if (talk.active && !talk.byTouch && !talk.released) talk.finish(CapsuleVoice.Drop.Send)
    else beginTalk(byTouch = false)
}

/**
 * Start talking: a pending single or double tap no longer counts. Who it is said to follows the card a single tap would expand (on the idle icon, the most recent conversation is read first, and the line at the top of the panel changes once it is read).
 * Without recording permission (the capsule cannot show a permission dialog) or when voice input is unavailable, it does not record; the capsule says one line, and tapping it opens Aira.
 */
internal fun CapsuleController.beginTalk(byTouch: Boolean) {
    val v = view ?: return
    // After release, while it is still processing it can be pressed again: the previous segment is dropped by talk.begin
    if (capturing || (talk.active && !talk.released) || !canTalk()) return
    resetTaps()
    wake()
    clearNote()
    val loading = if (v.kind == CapsuleKind.Idle || v.kind == CapsuleKind.Notice) scope.async { loadIdle() } else null
    when (val b = talk.begin(CapsuleVoice.title(CapsuleCards.of(model.cardRuns(), follow, idle)), byTouch)) {
        CapsuleTalk.Begin.Started -> {
            talkIdle?.cancel()
            talkIdle = loading
            loading?.let {
                scope.launch {
                    val chat = it.await()
                    if (talk.active && talkIdle === it) talk.title = CapsuleVoice.title(CapsuleCards.of(model.cardRuns(), follow, chat))
                }
            }
        }
        CapsuleTalk.Begin.NoPermission -> {
            loading?.cancel()
            showNote(tr(R.string.capsule_voice_need_mic), CapsuleKind.Failed, opensAira = true, NOTE_LONG_MS)
        }
        is CapsuleTalk.Begin.Unavailable -> {
            loading?.cancel()
            showNote(tr(R.string.capsule_voice_not_ready), CapsuleKind.Failed, opensAira = true, NOTE_LONG_MS)
        }
    }
}

/** Done speaking: send or open the card depending on where it was released; when nothing was heard or on error the capsule says one line (worded the same as the input bar). */
internal fun CapsuleController.spoken(drop: CapsuleVoice.Drop, state: HoldToTalk.State) {
    val idleJob = talkIdle
    talkIdle = null
    when (state) {
        is HoldToTalk.State.Done -> scope.launch {
            idleJob?.let { idle = it.await() }
            if (drop == CapsuleVoice.Drop.Edit) editSpoken(state.text) else sendSpoken(state.text)
        }
        is HoldToTalk.State.Problem -> {
            idleJob?.cancel()
            when (val why = state.why) {
                null -> showNote(VoiceCopy.NO_MATCH, CapsuleKind.Failed, opensAira = false, NOTE_SHORT_MS)
                SpeechFailure.NoPermission -> showNote(tr(R.string.capsule_voice_need_mic), CapsuleKind.Failed, opensAira = true, NOTE_LONG_MS)
                // What lacks permission is the recognition service: the capsule cannot explain it, so bring it into Aira (where pressing to talk gives an explanation and a button to its settings page)
                is SpeechFailure.ServiceNoPermission ->
                    showNote(tr(R.string.capsule_voice_service_need_mic), CapsuleKind.Failed, opensAira = true, NOTE_LONG_MS)
                is SpeechFailure.Unavailable -> showNote(tr(R.string.capsule_voice_not_ready), CapsuleKind.Failed, opensAira = true, NOTE_LONG_MS)
                else -> showNote(VoiceCopy.failure(why), CapsuleKind.Failed, opensAira = false, NOTE_LONG_MS)
            }
        }
        else -> idleJob?.cancel()
    }
}

/**
 * Releasing sends directly: to the conversation in the card that a single tap would expand (the same handling as a double tap sending the screen), and the capsule flashes "Interjected / Answered / Sent: ...".
 * When that card has no input box (needing take-over or approval), nothing is sent; the card is expanded and the text goes into the input box first.
 */
internal fun CapsuleController.sendSpoken(text: String) {
    val target = CapsuleCards.of(model.cardRuns(), follow, idle)
    val kind = target?.let(CapsuleCards::input)?.kind
    if (target == null || kind == null) {
        open()
        inputUi = inputUi.withSpoken(text)
        refresh()
        return
    }
    submit(target, kind, text, CapsuleCards.conversationOf(target), inputUi.followUpMode)
    showNote(CapsuleVoice.sent(kind, text), CapsuleKind.Done, opensAira = false, NOTE_SENT_MS)
    refresh()
}

/** Drag to "Edit" and release: expand the card with the text in the input box and the keyboard up, so you edit it and send it yourself. */
internal fun CapsuleController.editSpoken(text: String) {
    open()
    inputUi = inputUi.withSpoken(text)
    refresh()
    if (card?.let(CapsuleCards::input) != null) openInput()
}

internal fun CapsuleController.showNote(text: String, kind: CapsuleKind, opensAira: Boolean, ms: Long) {
    resetTaps()
    note = CapsuleNote(text, kind, opensAira, ++noteCount)
    wake()
    noteJob?.cancel()
    noteJob = scope.launch {
        delay(ms)
        note = null
        fade()
    }
}

internal fun CapsuleController.clearNote() {
    noteJob?.cancel()
    note = null
}

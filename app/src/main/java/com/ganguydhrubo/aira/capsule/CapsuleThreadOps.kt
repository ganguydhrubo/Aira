package com.ganguydhrubo.aira.capsule

import android.view.Choreographer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.ganguydhrubo.aira.chat.ConversationStore
import kotlinx.coroutines.withContext
import com.ganguydhrubo.aira.cap.phone.a11y.ScreenAccessibility
import com.ganguydhrubo.aira.task.ConfirmationNotifier
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.task.TaskService.Companion.isActive
import com.ganguydhrubo.aira.chat.ui.ScreenCopy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import com.ganguydhrubo.aira.capsule.CapsuleController.Companion.IME_SHRINK_JUMP_DP

// Capsule: loading the idle conversation, flipping through history, and fading out on a timer
/** Tapping the idle icon: first read which conversation the user is in right now ([loadIdle]), then expand (the back-and-forth is read by [updateThread]). */
internal fun CapsuleController.openIdle() {
    scope.launch {
        idle = loadIdle()
        open()
        refresh()
    }
}

/**
 * The conversation that the idle card continues: the one the user is in inside the App, and when there is no record the most recent one (see [CapsuleIdle]); if there is none at all, a new conversation is opened.
 * It does not guess from the time of conversation files: a newly opened conversation has no file yet, and what would be guessed is the previous one.
 */
internal suspend fun CapsuleController.loadIdle(): CardView.Chat = withContext(Dispatchers.IO) {
    runCatching {
        val store = ConversationStore.shared(context)
        val recent = store.list().firstOrNull()?.let { CardView.Chat(it.id, title = it.title?.let(ScreenCopy::plain)) }
        CapsuleIdle.chat(store.currentChat(), recent) { id ->
            // Same as the sidebar: the name the user gave or the first sentence
            (store.title(id) ?: store.turns(id).firstOrNull()?.userText)?.let(ScreenCopy::plain)
        }
    }.getOrElse { CardView.Chat(null) }
}

/**
 * The back-and-forth the conversation card needs: when the conversation changes it reads from the start (first the latest [CapsuleThreads.PAGE] turns); when a task in this conversation appears, ends or is removed it re-reads the recorded turns
 * (the turn is recorded into the conversation only after the task ends); at other times it only re-lays out by the current task (the text being answered keeps growing). Cleared when it is not a conversation card.
 */
internal fun CapsuleController.updateThread(chat: CardView.Chat?, runs: List<CapsuleRun>) {
    val id = chat?.target
    if (id == null) {
        threadJob?.cancel()
        threadOf = null
        past = null
        threadMark = null
        shownTurns = CapsuleThreads.PAGE
        // A new conversation on the idle card: the back-and-forth is empty
        thread = if (chat != null) ChatThread(emptyList()) else null
        return
    }
    val mark = runs.filter { it.conversationId == id }.map { it.key to it.state.isActive() }
    if (id != threadOf) {
        threadOf = id
        past = null
        shownTurns = CapsuleThreads.PAGE
        thread = null
    }
    if (mark != threadMark) {
        threadMark = mark
        loadPast(id)
    }
    rebuildThread()
}

/** Lays out the back-and-forth from the recorded turns and the task in the card right now; left empty when the recorded ones have not been read yet. */
internal fun CapsuleController.rebuildThread() {
    val id = threadOf ?: return
    val p = past ?: return
    val live = CapsuleThreads.liveTail(model.cardRuns(), id, p.mapNotNull { it.turn.runId }.toSet())
    val built = CapsuleThreads.build(p, shownTurns, live, tasks.summarizing.value) { CapsuleThreads.places(it.run.exchange?.activities.orEmpty(), ::appLabel) }
    thread = pastTitle?.let { built.copy(title = it) } ?: built
}

/** Reads in the background the turns recorded for conversation [id], together with the Apps and sites operated in the turns to be laid out (read from run records, and ones read are remembered), and re-lays out once read. */
internal fun CapsuleController.loadPast(id: String) {
    threadJob?.cancel()
    val known = HashMap(placesOf)
    val n = shownTurns
    threadJob = scope.launch {
        val (turns, found) = withContext(Dispatchers.IO) {
            val turns = runCatching { ConversationStore.shared(context).turns(id) }.getOrDefault(emptyList())
            turns to turns.takeLast(n).mapNotNull { it.runId }.filter { it !in known }.associateWith(::placesIn)
        }
        val title = withContext(Dispatchers.IO) { ConversationStore.shared(context).title(id) }
        placesOf += found
        if (threadOf != id) return@launch
        pastTitle = title
        past = turns.map { PastTurn(it, it.runId?.let(placesOf::get).orEmpty()) }
        rebuildThread()
    }
}

/** The Apps and sites operated in that run; empty when the record was cleared or cannot be read (treated as pure chat). Called on a background thread. */
internal fun CapsuleController.placesIn(runId: String): List<String> = runCatching {
    CapsuleThreads.places(runStore.events(runId).filterIsInstance<RunEvent.Activity>()) { ConfirmationNotifier.appLabel(context, it) }
}.getOrDefault(emptyList())

/** Scrolled to the top: lays out [CapsuleThreads.PAGE] more turns before (first reading the Apps they operated). */
internal fun CapsuleController.loadEarlier() {
    val id = threadOf ?: return
    val p = past ?: return
    if (p.size <= shownTurns) return
    shownTurns += CapsuleThreads.PAGE
    loadPast(id)
}

/** Follows the keyboard on the screen of the user: re-places when it pops up, collapses or changes height. The card is placed only by the tallest it gets in this round, and does not change repeatedly with the candidate row while typing (see [cardImeTop]). */
internal fun CapsuleController.watchIme(service: ScreenAccessibility) {
    imeJob?.cancel()
    imeJob = scope.launch {
        service.overlays().imeTop().collect {
            imeTop = it
            cardImeTop = CapsuleDocking.tallestImeTop(cardImeTop, it, dp(IME_SHRINK_JUMP_DP))
            place()
        }
    }
}

/** Computes again when the moment the model said arrives (a new sentence, shrinking after it is done, disappearing). */
internal fun CapsuleController.schedule(at: Long?) {
    tick?.cancel()
    tick = at?.let { t ->
        scope.launch {
            delay((t - System.currentTimeMillis()).coerceAtLeast(0L))
            ticks.value++
        }
    }
}

/** Touched: restores right away, and the timing restarts from now. */
internal fun CapsuleController.wake() {
    lastActive = System.currentTimeMillis()
    fade()
}

internal fun CapsuleController.fade() {
    fadeJob?.cancel()
    val v = view ?: return
    val idleFor = if (lastActive == 0L) CapsuleFade.IDLE_MS else (System.currentTimeMillis() - lastActive).coerceAtLeast(0L)
    val wantHidden = CapsuleEdge.hidden(last?.hideAtEdge == true, v.kind, v.pill, v.needCount,
        expanded || capturing, dragging, talk.active, note != null, idleFor)
    // Collapse: first let the dot play a collapse animation (open=false of [OverlayMotion]), and after it finishes [finishTuck] moves the window and the next frame switches to the half circle;
    // if it wakes up during collapsing (tapped, dragged, a new item arrives) the animation is played back
    if (tucking && !wantHidden) tucking = false
    if (tuckPending && !wantHidden) {
        // Woke up on the very frame just before switching to the half circle: the window moves back to its docked position, without switching to the half circle
        tuckJob?.cancel()
        tuckPending = false
        place()
    }
    val before = edgeHidden
    if (!wantHidden && edgeHidden) edgeHidden = false
    if (wantHidden && !edgeHidden && !tucking && !tuckPending) tucking = true
    alpha = if (expanded || dragging) 1f else CapsuleFade.alpha(v.kind, v.needCount, v.pill, idleFor, last?.opacity?.alpha ?: CapsuleIdleOpacity.DEFAULT.alpha)
    if (before != edgeHidden) {
        applyDrag()
        place()
    }
    if (!expanded && idleFor < CapsuleFade.IDLE_MS) fadeJob = scope.launch {
        delay(CapsuleFade.IDLE_MS - idleFor)
        fade()
    }
}

/**
 * After the collapse animation finishes: the dot has faded to invisible. First move the window off the screen (the picture has nothing at all on this frame),
 * and **on the next frame** switch to the half circle ([commitTuck]): the half circle is already on the solid edge as soon as it appears, and does not first flash at the docked position.
 * The window size does not change (the half circle and the dot share one window, see [CapsuleEdge.tuckedOffset]).
 */
internal fun CapsuleController.finishTuck() {
    if (!tucking) return
    tucking = false
    tuckPending = true
    place()
    tuckJob?.cancel()
    // When the overlay cannot get the next frame it must switch over all the same: it must not stay forever at "the dot has faded out and the half circle has not come out yet"
    tuckJob = scope.launch {
        delay(CapsuleController.TUCK_COMMIT_MS)
        commitTuck()
    }
    Choreographer.getInstance().postFrameCallback { commitTuck() }
}

/** The frame after [finishTuck]: the window is already off screen, and switches to the edge-hugging half circle. */
internal fun CapsuleController.commitTuck() {
    if (!tuckPending) return
    tuckJob?.cancel()
    if (dragging || view == null) {
        tuckPending = false
        place()
        return
    }
    tuckPending = false
    edgeHidden = true
    applyDrag()
    place()
}

/** Collects the picture only for the expanded task; stops when it changes to another one or collapses. */
internal fun CapsuleController.watchPreview(key: String?) {
    if (key == previewKey) return
    previewKey = key
    previewJob?.cancel()
    previewJob = null
    preview = null
    zoomed = false
    val run = key?.let(::runFor) ?: return
    previewJob = scope.launch {
        launch { run.frames.collect { if (it == null) preview = null } }
        run.frames.filterNotNull().previewFrames(same = ::sameFrame).flowOn(Dispatchers.Default).collect {
            preview = it.takeIf { run.frames.value != null }
        }
    }
}

/** The page kept running in the background card: collects the picture shown by that block (the same throttle as the small picture of the task card). */
internal fun CapsuleController.watchKept(id: Long) {
    val key = "kept:$id"
    if (key == previewKey) return
    previewKey = key
    previewJob?.cancel()
    preview = null
    zoomed = false
    previewJob = scope.launch {
        keeper.frames().filterNotNull().previewFrames(same = ::sameFrame).flowOn(Dispatchers.Default).collect { preview = it }
    }
}

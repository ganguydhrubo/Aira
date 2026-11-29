package com.ganguydhrubo.aira.capsule

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.chat.ConversationStore
import java.util.UUID
import kotlinx.coroutines.withContext
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.cap.phone.a11y.MainScreenCapture
import com.ganguydhrubo.aira.cap.phone.a11y.OverlayWindow
import com.ganguydhrubo.aira.cap.phone.a11y.ScreenAccessibility
import com.ganguydhrubo.aira.task.ConfirmationNotifier
import com.ganguydhrubo.aira.core.screen.user.CapturedScreen
import com.ganguydhrubo.aira.core.screen.user.UserScreenMessage
import com.ganguydhrubo.aira.task.TaskService
import com.ganguydhrubo.aira.chat.ui.FollowUpMode
import com.ganguydhrubo.aira.chat.ui.ScreenCopy
import com.ganguydhrubo.aira.chat.ui.screenThumbnail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.ganguydhrubo.aira.capsule.CapsuleController.Companion.TAG
import com.ganguydhrubo.aira.capsule.CapsuleController.Companion.IME_GONE_MS
import com.ganguydhrubo.aira.capsule.CapsuleController.Companion.IME_POLL_MS

// Capsule: the input box, sending, and the screenshot attachment
/** The input box was tapped: only now does the overlay accept the keyboard, and the keyboard comes up against it. */
internal fun CapsuleController.openInput() {
    if (inputUi.open) return
    cardWindow?.setFocusable(true)
    inputUi = inputUi.copy(open = true)
}

/** Collapse the input box and give focus back to the App below right away. */
internal fun CapsuleController.closeInput() {
    if (!inputUi.open) return
    inputUi = inputUi.copy(open = false)
    cardWindow?.setFocusable(false)
}

/** The back key: first collapse the input box, then close the enlarged picture, and finally collapse the card. */
internal fun CapsuleController.back() {
    when {
        inputUi.open -> closeInput()
        zoomed -> zoom(false)
        expanded -> collapse()
    }
}

/** Enlarge or close the picture; while enlarged the card cannot be dragged (there is no title bar). */
internal fun CapsuleController.zoom(on: Boolean) {
    zoomed = on
    applyDrag()
}

/**
 * Sends the words in the input box, going the same way as sending from the chat page (both are recorded into that conversation): while running or waiting on a condition it interjects into it,
 * when Aira asks you it is an answer, after it finishes it continues in the same conversation, and when idle it continues the most recent conversation or opens a new one; after the last two, the card follows the task of that conversation to watch the answer.
 */
internal fun CapsuleController.send() {
    val app = context.applicationContext as? com.ganguydhrubo.aira.AiraApp
    // Aira is paused: the words in the input box are left as they are, not cleared and not sent, and can still be sent after resuming
    if (com.ganguydhrubo.aira.settings.AiraPause.get(context).paused()) {
        android.widget.Toast.makeText(context, com.ganguydhrubo.aira.i18n.tr(com.ganguydhrubo.aira.R.string.pause_blocked_task), android.widget.Toast.LENGTH_LONG).show()
        return
    }
    if (app != null && app.teachReady && app.teach.blocksTasks()) {
        android.widget.Toast.makeText(context, com.ganguydhrubo.aira.i18n.tr(com.ganguydhrubo.aira.R.string.teach_blocked_task), android.widget.Toast.LENGTH_LONG).show()
        return
    }
    val text = inputUi.draft.trim()
    val shot = inputUi.screen?.shot
    val c = card ?: return
    val kind = CapsuleCards.input(c)?.kind ?: return
    if (text.isEmpty() && shot == null) return
    val mode = inputUi.followUpMode
    inputUi = CardInputUi()
    cardWindow?.setFocusable(false)
    if (shot != null) deliver(c, kind, shot, text, mode) else submit(c, kind, text, CapsuleCards.conversationOf(c), mode)
    refresh()
}

/** Sends [text] according to who the input box is handed to right now ([kind]); when starting to talk it goes into [conversationId] (a new one is opened when null). */
internal fun CapsuleController.submit(c: CardView, kind: CardInputKind, text: String, conversationId: String?, mode: FollowUpMode = FollowUpMode.Steer) {
    val run = when (c) {
        is CardView.Detail -> c.run.run
        is CardView.Chat -> c.run?.run
        is CardView.Kept -> null
    }
    when (kind) {
        CardInputKind.Steer -> run?.let {
            if (mode == FollowUpMode.Queue) {
                TaskService.enqueueFollowUp(context, it.conversationId, UUID.randomUUID().toString(), text)
            } else {
                TaskService.start(context, text, it.conversationId, messageId = UUID.randomUUID().toString())
            }
        }
        CardInputKind.Answer -> run?.let { TaskService.answer(context, text, it.key) }
        CardInputKind.Continue -> run?.let { startIn(it.conversationId, text) }
        CardInputKind.Start -> startIn(conversationId ?: ConversationStore.shared(context).newConversation(), text)
    }
}

/**
 * Sends the captured screen together with the note [words]: first saves it into the conversation this sentence is going to (a new conversation gets its number fixed now),
 * then writes it as a sentence with a screen ([UserScreenMessage]) and sends it as usual; if it cannot be saved it is not sent.
 */
internal fun CapsuleController.deliver(c: CardView, kind: CardInputKind, shot: CapturedScreen, words: String, mode: FollowUpMode = FollowUpMode.Steer) {
    val access = (context.applicationContext as AiraApp).appAccess.current()
    if (shot.sourcePackages.isEmpty() || shot.sourcePackages.any { !access.canShare(it) }) {
        inputUi = inputUi.copy(screen = null)
        android.widget.Toast.makeText(context, tr(R.string.appaccess_share_expired), android.widget.Toast.LENGTH_SHORT).show()
        return
    }
    val conversationId = CapsuleCards.conversationOf(c) ?: ConversationStore.shared(context).newConversation()
    scope.launch {
        val saved = runCatching { (context.applicationContext as AiraApp).userScreens.save(conversationId, shot) }
            .onFailure { Log.w(TAG, "could not save the screen", it) }.getOrNull() ?: return@launch
        val latest = (context.applicationContext as AiraApp).appAccess.current()
        if (shot.sourcePackages.any { !latest.canShare(it) }) {
            inputUi = inputUi.copy(screen = null)
            android.widget.Toast.makeText(context, tr(R.string.appaccess_share_expired), android.widget.Toast.LENGTH_SHORT).show()
            return@launch
        }
        submit(c, kind, UserScreenMessage.compose(saved.id, words), conversationId, mode)
        refresh()
    }
}

/**
 * The screenshot action by double tap or by a screen reader: expands the card a single tap would open, and attaches the current screen to the preview of the existing input box.
 * This only captures the screen and fills [PendingScreen], and neither saves into the conversation nor submits; after the user checks the preview and presses the existing send key, [send] calls [deliver].
 * When that card has no input box (needs take-over or approval) there is nowhere to preview, so it only expands, like a single tap.
 */
internal fun CapsuleController.previewScreen() {
    val v = view ?: return
    if (capturing) return
    scope.launch {
        if (v.kind == CapsuleKind.Idle || v.kind == CapsuleKind.Notice) idle = loadIdle()
        val target = CapsuleCards.of(model.cardRuns(), follow, idle)
        val kind = target?.let(CapsuleCards::input)?.kind
        if (target == null || kind == null) {
            expand()
            return@launch
        }
        CapsuleCards.conversationOf(target)?.let { follow = it }
        open()
        refresh()
        val shot = captureScreen() ?: return@launch
        val thumb = withContext(Dispatchers.Default) { shot.jpeg?.let(::screenThumbnail) }
        if (expanded) inputUi = inputUi.copy(screen = PendingScreen(shot, thumb))
    }
}

/** The screenshot button in the card: capture it and hang it above the input box, and adding a line is optional. */
internal fun CapsuleController.captureForCard() {
    if (capturing) return
    scope.launch {
        val shot = captureScreen() ?: return@launch
        val thumb = withContext(Dispatchers.Default) { shot.jpeg?.let(::screenThumbnail) }
        if (expanded) inputUi = inputUi.copy(screen = PendingScreen(shot, thumb))
    }
}

/**
 * Captures the screen of the user right now: if the input box is open it is collapsed first (waiting for the keyboard to go down), the overlay is hidden, and only after it is really off the screen is the capture taken; once done it comes right back, with a flash on the dot;
 * then the text on the screen is organized in the background. null when the foreground is Aira itself and the capture cannot be taken.
 */
internal suspend fun CapsuleController.captureScreen(): CapturedScreen? {
    val service = windowOn ?: return null
    val w = window ?: return null
    val c = cardWindow ?: return null
    capturing = true
    try {
        if (inputUi.open) {
            closeInput()
            withTimeoutOrNull(IME_GONE_MS) { while (imeTop != null) delay(IME_POLL_MS) }
        }
        // The empty window (the dot one when expanded, the card one when collapsed) draws nothing, and there is no need to wait for it
        suspend fun <T> OverlayWindow.hidden(block: suspend () -> T): T = if (height > 0) hiddenWhile(block) else block()
        val store = (context.applicationContext as AiraApp).appAccess
        val sources = MainScreenCapture.sourcePackages(service) ?: return null
        if (context.packageName in sources || !store.current().available) return null
        for (pkg in sources) {
            if (!store.current().canShare(pkg) && !com.ganguydhrubo.aira.cap.phone.a11y.requestScreenShare(service, store, pkg, appLabel(pkg))) return null
        }
        val capture = w.hidden { c.hidden {
            if (MainScreenCapture.sourcePackages(service) != sources || sources.any { !store.current().canShare(it) }) null
            else MainScreenCapture.shoot(service)
        } } ?: return null
        val (shot, read) = capture
        if (MainScreenCapture.sourcePackages(service) != sources || sources.any { !store.current().canShare(it) }) {
            (shot as? ScreenAccessibility.MainShot.Ok)?.bitmap?.recycle()
            return null
        }
        flash++
        wake()
        val area = service.overlays().area()
        val r = MainScreenCapture.build(service, shot, read, area.insetTop, area.insetBottom) { ConfirmationNotifier.appLabel(context, it) }
        if (sources.any { !store.current().canShare(it) } || MainScreenCapture.sourcePackages(service) != sources) return null
        val captured = (r as? MainScreenCapture.Result.Captured)?.shot ?: return null
        return CapturedScreen(captured.jpeg, captured.screen, sources)
    } finally {
        capturing = false
    }
}

/**
 * Starts saying [text] in conversation [conversationId]; when another task is running it is queued and not lost. The card follows this conversation;
 * the idle card also changes to follow this conversation (the title of a newly opened conversation is this sentence).
 */
internal fun CapsuleController.startIn(conversationId: String, text: String) {
    TaskService.start(context, text, conversationId)
    follow = conversationId
    idle = idle?.let { CardView.Chat(conversationId, title = if (it.target == conversationId) it.title else ScreenCopy.plain(text)) }
}

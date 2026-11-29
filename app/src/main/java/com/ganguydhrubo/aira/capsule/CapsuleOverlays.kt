package com.ganguydhrubo.aira.capsule

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.TransformOrigin
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.task.ConfirmationNotifier
import com.ganguydhrubo.aira.task.TaskService
import com.ganguydhrubo.aira.chat.ui.ChatCopy
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import com.ganguydhrubo.aira.ui.theme.animationsOff
import kotlinx.coroutines.delay

// Capsule: the UI of the card, the voice panel and the capsule itself
/** Inside the card window: the card when expanded; when collapsed, the window is first hidden explicitly and the content is cleared afterwards. After the power button in the title bar has been tapped, it turns into an exit confirmation.
 * For a non-standard scale the whole card is rendered with the [Density.zoomed] density: width, text and spacing scale proportionally; the height cap is still converted from the real screen height (toDp in the Provider). */
@Composable
internal fun CapsuleController.CardOverlay() {
    val c = card ?: return
    AiraTheme(reduceMotion = animationsOff(context)) {
        val scale = last?.cardScale ?: CapsuleCardScale.DEFAULT
        CompositionLocalProvider(
            LocalDensity provides LocalDensity.current.zoomed(scale.factor),
            LocalCapsuleCardScale provides scale,
        ) {
            val height = if (cardHeight > 0) with(LocalDensity.current) { cardHeight.toDp() } else Dp.Unspecified
            OverlayMotion(open = !closing, origin = ::cardOrigin, onClosed = ::closed, onOpened = {
                cardOut = true
                syncWindowVisibility()
            }) {
                if (quitConfirm) QuitCard(actions, height)
                else CapsuleCard(
                    c, preview, zoomed, actions, { elapsed(it) }, input = inputUi, thread = thread, height = height, onHandle = ::onHandle,
                    queuedCount = CapsuleCards.conversationOf(c)?.let { id ->
                        followUps.count { it.conversationId == id && !it.claimed && it.source == com.ganguydhrubo.aira.task.QueuedSource.Explicit }
                    } ?: 0,
                    onQueued = { CapsuleCards.conversationOf(c)?.let(::open) },
                )
            }
        }
    }
}

/** Inside the panel window: the full-screen layer while pressing to talk, sticking to the current position of the dot; nothing at other times. */
@Composable
internal fun CapsuleController.VoicePanelOverlay() {
    if (!talk.active) return
    val a = windowOn?.overlays()?.area()
    val top = placedY + room()
    val bottom = placedY + (window?.height ?: 0) - room()
    AiraTheme(reduceMotion = animationsOff(context)) {
        CapsuleVoicePanel(talk, top, bottom.coerceAtLeast(top), a?.insetTop ?: 0, a?.insetBottom ?: 0)
    }
}

/** Inside the window at the edge: the dot, the capsule or the strip; empty once the card is out, and when the card shrinks back the dot pops out from the edge at the same time. Shows the sentence when one flashes on the capsule. */
@Composable
internal fun CapsuleController.CapsuleOverlay() {
    val shown = view ?: return
    if (card != null && cardOut && !closing) return
    val n = note
    val v = if (n == null || shown.kind == CapsuleKind.HandedOver) shown
        else shown.copy(kind = n.kind, text = n.text, detail = null, count = 0, needCount = 0, pill = true, widthEpoch = -n.id)
    if (edgeHidden) {
        AiraTheme(reduceMotion = animationsOff(context)) {
            // The window is as big as the dot, and when hidden the whole thing moves off screen, leaving only the 20dp half circle against the solid edge:
            // the window size does not change when the state changes, so the system runs no window resize transition (which would make the capsule stay pinned to the edge first and only follow the finger after a moment)
            Box(
                Modifier.size(CapsuleController.BALL_DP.dp),
                contentAlignment = if (dock.side == DockSide.Right) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                CapsuleEdgeContent(dock.side, alpha) {
                    resetTaps()
                    wake()
                    place()
                }
            }
        }
        return
    }
    val talking = talk.active && !talk.released
    AiraTheme(reduceMotion = animationsOff(context)) {
        // When collapsing, play the collapse animation, and only after it finishes switch to the edge-hugging half circle ([finishTuck]); on the [tuckPending] frame do not release the dot again either.
        // Dragging out from the half circle goes straight to position (instant)
        OverlayMotion(open = !tucking && !tuckPending, origin = { TransformOrigin(if (dock.side == DockSide.Right) 1f else 0f, 0.5f) },
            onClosed = { finishTuck() }, instant = revealInstant) {
            CapsuleContent(
                v,
                onTap = ::tapCapsule,
                onSendScreen = ::previewScreen,
                flash = flash,
                onStop = { v.runKey?.let { TaskService.cancel(context, it) } },
                onHandBack = { v.runKey?.let { TaskService.handBack(context, runKey = it) } },
                side = dock.side,
                tapLabel = when {
                    n?.opensAira == true -> tr(R.string.capsule_voice_open)
                    v.kind == CapsuleKind.Idle -> CapsuleCopy.TALK
                    v.kind == CapsuleKind.Notice -> tr(R.string.notice_hint_open)
                    else -> CapsuleCopy.EXPAND
                },
                onSwapSide = if (v.kind == CapsuleKind.HandedOver) null else ::swapSide,
                alpha = alpha,
                holding = talking && talk.byTouch,
                onTalk = if (canTalk()) ::toggleTalk else null,
                talkLabel = tr(if (talking && !talk.byTouch) R.string.capsule_voice_send else R.string.capsule_voice_talk),
            )
        }
    }
}

/** Elapsed time, updated every second; null when elapsed time is not shown. */
@Composable
internal fun CapsuleController.elapsed(startedAt: Long?): String? {
    if (startedAt == null) return null
    val now by produceState(System.currentTimeMillis(), startedAt) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1_000L - value % 1_000L)
        }
    }
    return ChatCopy.clock(now - startedAt)
}

internal fun CapsuleController.appLabel(pkg: String): String = appLabels.getOrPut(pkg) { ConfirmationNotifier.appLabel(context, pkg) }

internal fun CapsuleController.reasonLabel(reason: String): String? = when (reason) {
    "captcha" -> R.string.takeover_reason_captcha
    "login" -> R.string.takeover_reason_login
    "access_blocked" -> R.string.takeover_reason_access_blocked
    "payment" -> R.string.takeover_reason_payment
    // "Needs your decision" repeated after "Needs you:", so use the words the model wrote
    else -> null
}?.let(context::getString)

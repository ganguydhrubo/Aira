package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.core.agent.QuoteMessage
import com.ganguydhrubo.aira.core.agent.AttachedPage
import com.ganguydhrubo.aira.core.screen.user.UserScreenMessage

/**
 * Whether turn [turn] (0-based) can be a branch point right now: the turn is in range, it has finished, and the conversation is not blocked ([blocked]: a task is running or queued,
 * it is being deleted, the input box is busy, and so on, worked out by the caller). Whether the menu shows "Branch from here" and whether tapping it does anything both depend only on this.
 */
internal fun canBranchAt(exchanges: List<Exchange>, turn: Int, blocked: Boolean): Boolean =
    !blocked && turn in exchanges.indices && exchanges[turn].status.branchable

/** Whether turn [turn] can be "asked again from here" right now: it can branch ([canBranchAt]), and what the user said in this turn is not empty. Both the menu and the action depend only on this. */
internal fun canRetryAt(exchanges: List<Exchange>, turn: Int, blocked: Boolean): Boolean =
    canBranchAt(exchanges, turn, blocked) && exchanges[turn].goal.isNotBlank()

/** The turn number inside a message key `<prefix><turn>`; null when it is not this kind of message. */
private fun turnOf(key: String, prefix: String): Int? =
    if (key.startsWith(prefix)) key.removePrefix(prefix).toIntOrNull() else null

/**
 * Whether the long-pressed message can be a branch point: returns the turn number only for an Aira answer (`r<turn>`) when [canBranchAt] holds, otherwise null.
 * The user words, interjections, status cards and process rows do not count.
 */
internal fun branchableTurn(exchanges: List<Exchange>, key: String, blocked: Boolean): Int? =
    turnOf(key, "r")?.takeIf { canBranchAt(exchanges, it, blocked) }

/** This turn has finished (success, failure and being stopped all count); running, waiting for you and queued ones do not. */
internal val ExchangeStatus.branchable: Boolean
    get() = when (this) {
        is ExchangeStatus.Done, is ExchangeStatus.Failed, is ExchangeStatus.Cancelled -> true
        else -> false
    }

/** The result of "ask again from here": the new conversation id, the prefilled text, and whether the original message carried attachments/screens that need adding again. */
data class BranchRetry(
    val conversationId: String,
    val prefill: String,
    val needsReattach: Boolean,
    val failures: List<com.ganguydhrubo.aira.chat.RetryAttachmentResult> = emptyList(),
    val screenNeedsReattach: Boolean = false,
)

/**
 * Which of the own messages of the user that was long-pressed can be "asked again from here": returns the turn number for `u<turn>` when [canRetryAt] holds, otherwise null.
 * Interjections (`m...`), answers and status cards do not count.
 */
internal fun retryableTurn(exchanges: List<Exchange>, key: String, blocked: Boolean): Int? =
    turnOf(key, "u")?.takeIf { canRetryAt(exchanges, it, blocked) }

/** The text of the original sentence that can be asked again: with the page description, quotes, attachment lines and screen lines removed; empty if only attachments/screens were sent. */
internal fun retryText(raw: String): String =
    UserScreenMessage.parse(AttachmentMessage.parse(QuoteMessage.words(AttachedPage.words(raw))).words).words.trim()

/** The original message carried attachments or screens: they are not attached automatically when asking again, and the UI uses this to prompt adding them again. */
internal fun needsReattach(raw: String): Boolean {
    val attached = AttachmentMessage.parse(QuoteMessage.words(AttachedPage.words(raw)))
    return attached.hasAttachments || UserScreenMessage.parse(attached.words).hasScreen
}

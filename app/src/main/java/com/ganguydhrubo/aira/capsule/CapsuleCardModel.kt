package com.ganguydhrubo.aira.capsule

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.cap.web.KeptPage
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.i18n.trPlural
import com.ganguydhrubo.aira.task.ConfirmationCopy
import com.ganguydhrubo.aira.task.ConfirmationNotifier
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.chat.ui.Exchange
import com.ganguydhrubo.aira.chat.ui.ExchangeStatus
import com.ganguydhrubo.aira.settings.ui.StatusCopy

/**
 * One item in the card: [kind]/[line] match how the capsule words that item; [startedAt] is present while running or waiting for a condition (used to show elapsed time);
 * [ahead]/[behind] are how many items are ahead of and behind it in the takeover queue (the main screen hands over one app at a time).
 */
data class CardRun(
    val run: CapsuleRun,
    val kind: CapsuleKind,
    val line: String,
    val startedAt: Long? = null,
    val ahead: Int = 0,
    val behind: Int = 0,
)

/**
 * What the card shows right now: the card says one thing, not a list (see [CapsuleCards.of] for how it is picked). If that item is currently operating an app or web page it is the task card ([Detail]),
 * otherwise it is the chat card of that conversation ([Chat]); with no task (the switch is "always show") it is also a chat card, without a task.
 */
sealed interface CardView {
    /** Task card: small screen, steps, what you need to do, and buttons. */
    data class Detail(val run: CardRun, val content: CardContent) : CardView

    /**
     * Chat card: the exchange of conversation [conversationId] (see [ChatThread]). With [run] it is the conversation that item belongs to, and [content] is how it looks now
     * (when it needs your answer or approval the buttons stay fixed under the conversation). Without a task it is an idle card: it continues the conversation the user is in right now ([current]); with no record it continues the most recent
     * one ([title] is its title); with [fresh] it is a new conversation; with no conversation at all [conversationId] is null and it can only start a new one.
     */
    data class Chat(
        val conversationId: String?,
        val run: CardRun? = null,
        val content: CardContent? = null,
        val title: String? = null,
        val fresh: Boolean = false,
        /**
         * True when the user is in this conversation in the app right now (see [CapsuleIdle]): a finished item still lingering in another conversation does not take the card over.
         * The fallback "continue the most recent conversation" card is false.
         */
        val current: Boolean = false,
    ) : CardView {
        /** Which conversation the card lists and which one sent text goes to: null for the new conversation of an idle card (the caller opens a new one). */
        val target: String? get() = if (fresh) null else conversationId
    }

    /** The page kept running in the background: live view, time left before it auto-closes, which conversation it came from, "Open conversation" and "Close page". No input box. */
    data class Kept(val page: KeptPage) : CardView
}

/** Who the text in the card bottom input goes to: a running task (interjection), an answer to a question from Aira, continuing the same conversation, or starting a chat when idle. */
enum class CardInputKind { Steer, Answer, Continue, Start }

data class CardInput(val hint: String, val kind: CardInputKind)

/** Content shown in the details by state; the buttons all map to existing actions of the task service. */
sealed interface CardContent {
    /** Working: the steps done so far (at most [CapsuleCards.STEPS]), the last one is what is being done now; Stop sits to the right of the input box. */
    data class Working(val steps: List<String>) : CardContent

    /**
     * Needs you to take over: [need] is the "Need you: ..." line, [body] is why (text written by the model; for payments it adds item, amount and address);
     * when queued behind other takeovers [canTakeOver] is false and [queueLine] states the order.
     */
    data class Takeover(val need: String, val body: String, val queueLine: String?, val canTakeOver: Boolean) : CardContent

    /** Needs your approval for an action that spends money (this one time only): same wording and numbering [key] as the confirmation card on the conversation page. */
    data class Confirm(val title: String, val body: String, val key: Int) : CardContent

    /** Aira asks you: with [options] they are listed as buttons; an answer without options is typed in Aira (typing in the card comes in the next step). */
    data class Question(val prompt: String, val options: List<String>) : CardContent

    /** Waiting for a condition: why it stopped; with [resumable] a "Continue" button is given. */
    data class Held(val why: String, val resumable: Boolean) : CardContent

    /** Done / failed / stopped: the answer is in the exchange of the chat card. */
    data class Result(val kind: CapsuleKind) : CardContent
}

/** Pure logic of card content: which item to pick, task card or chat card, what each state shows, which steps to take. */
object CapsuleCards {
    /** Most steps carried while working (only to cap memory): that section in the card is as tall as the small screen, older steps that do not fit scroll up. */
    const val STEPS = 50

    val QUEUED_AHEAD: String get() = tr(R.string.card_queued_ahead)

    /**
     * Which item to show when expanded (only one, no list, no switching inside the card; if others exist, look at the conversation page in Aira):
     * first the task of the conversation ([follow]) the user just spoke in from the card (in-progress first), so the user sees the answer in the card;
     * otherwise take the first of [runs] in order, since [CapsuleModel.cardRuns] already sorts those needing you (takeover, approval, answer) first, then in-progress ones,
     * and last those just finished but not yet gone; with none, the page left running in the background after a task ended ([kept]) is its card,
     * and with none of that it is [idle] (null means collapse). Whether the chosen item gets a task card or a chat card is in [taskCard].
     *
     * When [idle] is the conversation the user is in right now ([CardView.Chat.current]), a finished result lingering in another conversation does not take the card over:
     * otherwise starting a new conversation on the conversation page and tapping the capsule would still show the previous conversation result card.
     */
    fun of(runs: List<CardRun>, follow: String? = null, idle: CardView.Chat? = null, kept: KeptPage? = null): CardView? {
        val pick = follow?.let { f ->
            runs.firstOrNull { it.run.conversationId == f && it.kind.active } ?: runs.firstOrNull { it.run.conversationId == f }
        } ?: runs.firstOrNull()
        // Only displace one that is finished and lingering in another conversation; with none, the kept page is still its card as before (see the kept branch)
        val elsewhere = idle?.current == true && pick != null && !pick.kind.active && pick.run.conversationId != idle.conversationId
        if (elsewhere) return idle
        pick ?: return kept?.let(CardView::Kept) ?: idle
        return if (taskCard(pick)) CardView.Detail(pick, content(pick))
            else CardView.Chat(pick.run.conversationId, pick, content(pick))
    }

    /**
     * By current state, not by history: one not yet finished and currently operating an app or web page ([CapsuleRun.onScreen]) gets a task card;
     * all others (plain chat, already finished, including ones that operated an app and replied when done) get a chat card.
     */
    fun taskCard(r: CardRun): Boolean = r.kind.active && r.run.onScreen

    val HINT_STEER: String get() = tr(R.string.chat_placeholder_busy)
    val HINT_ANSWER: String get() = tr(R.string.card_hint_answer)
    val HINT_CONTINUE: String get() = tr(R.string.card_hint_continue)
    val HINT_START: String get() = tr(R.string.chat_empty_prompt)

    /** Whether the card bottom has an input box and who it goes to: none when it needs you to take over or approve (handle that first); an idle card starts a chat. */
    fun input(card: CardView): CardInput? = when (card) {
        is CardView.Chat -> card.content?.let(::inputFor) ?: CardInput(HINT_START, CardInputKind.Start).takeIf { card.run == null }
        is CardView.Detail -> inputFor(card.content)
        is CardView.Kept -> null
    }

    private fun inputFor(content: CardContent): CardInput? = when (content) {
        is CardContent.Working, is CardContent.Held -> CardInput(HINT_STEER, CardInputKind.Steer)
        is CardContent.Question -> CardInput(HINT_ANSWER, CardInputKind.Answer)
        is CardContent.Result -> CardInput(HINT_CONTINUE, CardInputKind.Continue)
        is CardContent.Takeover, is CardContent.Confirm -> null
    }

    /**
     * Which conversation the text in the card input (together with the captured screen) goes to: for a task card or a chat card with a task, the conversation that item belongs to; for an idle card, the conversation it continues;
     * null when a new conversation was chosen or none exists yet (the caller opens a new one).
     */
    fun conversationOf(card: CardView): String? = when (card) {
        is CardView.Detail -> card.run.run.conversationId
        is CardView.Chat -> card.run?.run?.conversationId ?: card.target
        is CardView.Kept -> card.page.conversationId
    }

    /** The stop button right of the input while a task is still running (working, Aira asks, waiting for a condition) stops which item; null otherwise. */
    fun stopKey(card: CardView): String? {
        val (run, content) = when (card) {
            is CardView.Detail -> card.run to card.content
            is CardView.Chat -> (card.run ?: return null) to (card.content ?: return null)
            is CardView.Kept -> return null
        }
        val live = content is CardContent.Working || content is CardContent.Question || content is CardContent.Held
        return run.run.key.takeIf { live }
    }

    fun content(r: CardRun): CardContent {
        val ex = r.run.exchange
        return when (val s = r.run.state) {
            is TaskState.WaitingTakeover -> CardContent.Takeover(
                need = r.line,
                body = listOfNotNull(s.message.trim().ifEmpty { null }, StatusCopy.paymentLines(s.item, s.amount, s.address)).joinToString("\n"),
                queueLine = when {
                    r.ahead > 0 -> QUEUED_AHEAD
                    r.behind > 0 -> trPlural(R.plurals.capsule_behind, r.behind)
                    else -> null
                },
                canTakeOver = r.ahead == 0 && r.kind == CapsuleKind.NeedTakeover,
            )
            is TaskState.WaitingConfirmation -> (ex?.status as? ExchangeStatus.NeedsConfirmation)
                ?.let { CardContent.Confirm(it.title, it.body, it.key) }
                // Before this Q&A could be derived (just started following) use the package name in place of the app name
                ?: CardContent.Confirm(
                    ConfirmationCopy.title(s.request), ConfirmationCopy.detail(s.request, s.request.app),
                    ConfirmationNotifier.requestKey(s),
                )
            is TaskState.WaitingInput -> CardContent.Question(s.prompt.trim(), s.options.orEmpty().filter(String::isNotBlank))
            is TaskState.Held -> CardContent.Held(s.reason.why.trim().ifEmpty { tr(R.string.capsule_hold) }, s.reason.resumable)
            is TaskState.Succeeded -> CardContent.Result(CapsuleKind.Done)
            is TaskState.Failed -> CardContent.Result(CapsuleKind.Failed)
            TaskState.Cancelled -> CardContent.Result(CapsuleKind.Cancelled)
            else -> CardContent.Working(steps(ex, r.line))
        }
    }

    /** The last [STEPS] steps (oldest first): what was actually done (same wording as the steps on the conversation page), with the sentence being done now appended when it differs from the last step. */
    fun steps(ex: Exchange?, line: String): List<String> {
        val done = ex?.steps.orEmpty().map { it.text }
        val all = if (line.isNotBlank() && done.lastOrNull() != line) done + line else done
        return all.takeLast(STEPS)
    }

    /** The small text at the top of the card saying what state this item is in. */
    fun status(kind: CapsuleKind): String = when (kind) {
        CapsuleKind.HandedOver -> tr(R.string.capsule_handed_over)
        CapsuleKind.NeedTakeover -> tr(R.string.takeover_title)
        CapsuleKind.NeedConfirm -> tr(R.string.chat_wait_approval)
        CapsuleKind.NeedAnswer -> tr(R.string.chat_wait_answer)
        CapsuleKind.NeedStep -> tr(R.string.takeover_title)
        CapsuleKind.Held -> tr(R.string.capsule_hold)
        CapsuleKind.Running -> tr(R.string.capsule_running)
        CapsuleKind.Done -> tr(R.string.capsule_done)
        CapsuleKind.Failed -> tr(R.string.capsule_failed)
        CapsuleKind.Cancelled -> tr(R.string.capsule_stopped)
        CapsuleKind.KeptPage -> tr(R.string.kept_capsule)
        CapsuleKind.Notice -> tr(R.string.notice_hint_title)
        CapsuleKind.Idle -> "Aira"
    }

    /** Whether to place the virtual-screen thumbnail beside this content (the item must also really have a picture): placed when working, needing takeover, or waiting for a condition. */
    fun showsScreen(content: CardContent): Boolean =
        content is CardContent.Working || content is CardContent.Takeover || content is CardContent.Held
}

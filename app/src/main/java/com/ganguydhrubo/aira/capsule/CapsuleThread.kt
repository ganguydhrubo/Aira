package com.ganguydhrubo.aira.capsule

import com.ganguydhrubo.aira.core.agent.isSitePlace
import com.ganguydhrubo.aira.core.agent.siteHost

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.core.agent.Conversation
import com.ganguydhrubo.aira.core.agent.DeskTurn
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.tool.PACKAGE_NAME_RE
import com.ganguydhrubo.aira.settings.ui.StatusCopy
import com.ganguydhrubo.aira.chat.ui.answerParts
import com.ganguydhrubo.aira.task.SteerNote
import com.ganguydhrubo.aira.chat.ui.steerLabel
import com.ganguydhrubo.aira.chat.ui.steersAroundDraft

/**
 * One item in the conversation card. [key] stays the same within one conversation (by the run record number when there is one, otherwise by the position of this turn in the conversation):
 * after loading a few earlier turns upward, or after the turn in progress is recorded into the conversation, the list stays in place by it.
 */
sealed interface ThreadItem {
    val key: String

    /** What you said (the original words and interjections made while a task is running): a small bubble on the right; [note] is the line under an interjection saying where it went ("Got it, the current task will be adjusted in the next step"), null if none. */
    data class User(override val key: String, val text: String, val note: String? = null) : ThreadItem

    /** One line of small text: the line that a turn which operated an App or a web page is folded into ("Done · Messages"), or the line for pure chat when it was not done, was stopped, or is still thinking. */
    data class Note(override val key: String, val text: String, val kind: CapsuleKind) : ThreadItem

    /**
     * The full text of the Aira answer (the original Markdown, laid out in the card); while [streaming] it is still being written.
     * When [cut] it is the part interrupted by an interjection (light colored as on the chat page, with a line below saying "Interrupted by your new message").
     */
    data class Answer(override val key: String, val text: String, val streaming: Boolean = false, val cut: Boolean = false) : ThreadItem
}

/** The back-and-forth of the conversation card, older on top and newer below; when [hasEarlier] there are earlier turns above not loaded yet; [title] is the title of the conversation (the first sentence). */
data class ChatThread(val items: List<ThreadItem>, val hasEarlier: Boolean = false, val title: String? = null) {
    /** Where it rests when opened: the latest thing you said is put at the top of the visible area, and reading starts from this question and answer; with nothing you said, from the start. */
    val anchor: Int get() = items.indexOfLast { it is ThreadItem.User }.coerceAtLeast(0)
}

/** A turn already recorded into the conversation, together with the Apps and sites it operated ([places], read from the run record; empty for pure chat or when the record was cleared). */
data class PastTurn(val turn: Turn, val places: List<String> = emptyList())

/**
 * How the back-and-forth of the conversation card is laid out (pure logic): the turns already recorded into the conversation (the same copy as the chat page, [com.ganguydhrubo.aira.chat.ConversationStore]) come first,
 * and the tasks in this conversation that are not recorded yet follow. A turn that operated an App keeps only one line and the answer, with no steps, picture or source.
 * First only the latest [PAGE] turns are laid out, and scrolling to the top lays out [PAGE] more turns before.
 */
object CapsuleThreads {
    const val PAGE = 10

    /**
     * [past] is all the turns recorded by this conversation, laying out the last [shown] turns; [live] are the tasks not yet recorded (see [liveTail]),
     * [livePlaces] gives the Apps and sites they operated; [summarizing] are the runs stopped whose note is still being written (run numbers).
     */
    fun build(
        past: List<PastTurn>, shown: Int, live: List<CardRun>, summarizing: Set<String> = emptySet(),
        livePlaces: (CardRun) -> List<String> = { emptyList() },
    ): ChatThread {
        val from = (past.size - shown).coerceAtLeast(0)
        val items = (from until past.size).flatMap { i -> pastItems(i, past[i], summarizing) } +
            live.flatMap { liveItems(it, livePlaces(it), summarizing) }
        val title = past.firstOrNull()?.turn?.userText ?: live.firstOrNull()?.run?.goal
        return ChatThread(items, hasEarlier = from > 0, title = title?.takeIf(String::isNotBlank))
    }

    /**
     * The tasks in this conversation ([conversationId]) shown in the card that are not recorded into the conversation yet: if a recorded turn carries the same run record number (it is in [recorded]) the recorded copy is used;
     * ones that ended without a record being opened (cancelled while queued) look only at the recorded copy. Finished ones come first (the one that finished first on top), and ones in progress come after.
     */
    fun liveTail(runs: List<CardRun>, conversationId: String, recorded: Set<String>): List<CardRun> {
        val mine = runs.filter { r ->
            r.run.conversationId == conversationId && (r.run.runId?.let { it !in recorded } ?: r.kind.active)
        }
        val (active, ended) = mine.partition { it.kind.active }
        return ended.reversed() + active
    }

    /** A recorded turn: what you said (and interjections), the line for when an App was operated, the answer or the reason it was not done; a stopped one is the note added after the stop. */
    fun pastItems(index: Int, t: PastTurn, summarizing: Set<String> = emptySet()): List<ThreadItem> {
        val turn = t.turn
        val base = turn.runId?.let { "r$it" } ?: "p$index"
        // The foreground replies and the foreground reports are both ordinary replies (a report turn has no user words, and no user bubble is drawn below)
        val kind = when {
            Conversation.replied(turn) -> CapsuleKind.Done
            turn.status == "cancelled" -> CapsuleKind.Cancelled
            else -> CapsuleKind.Failed
        }
        val answer = when (kind) {
            CapsuleKind.Done -> answerParts(turn.outcome).first
            CapsuleKind.Failed -> DeskTurn.failure(turn) ?: turn.outcome
            else -> Conversation.stopSummary(turn).orEmpty()
        }
        // The original words, then interjections; the reply that was already finished before the interjection and was interrupted by it is placed before it (the same as the chat page)
        val users = listOfNotNull(turn.userText.takeIf(String::isNotBlank)?.let { ThreadItem.User("$base-u0", it) }) +
            turn.steers.withIndex().filter { it.value.isNotBlank() }.flatMap { (i, text) ->
                listOfNotNull(
                    turn.finishedReplies.getOrNull(i)?.takeIf(String::isNotBlank)?.let { ThreadItem.Answer("$base-f${i + 1}", it) },
                    turn.interruptedReplies.getOrNull(i)?.takeIf(String::isNotBlank)?.let { ThreadItem.Answer("$base-c${i + 1}", it, cut = true) },
                    ThreadItem.User("$base-u${i + 1}", text),
                )
            }
        return users + ended(base, kind, t.places, answer, pending = kind == CapsuleKind.Cancelled && turn.runId in summarizing)
    }

    /** One not yet recorded into the conversation: while in progress the answer is written out as it goes, when waiting for your answer or approval it is that question, and when finished it is the same as the recorded one. */
    fun liveItems(r: CardRun, places: List<String>, summarizing: Set<String> = emptySet()): List<ThreadItem> {
        val run = r.run
        val base = run.runId?.let { "r$it" } ?: "l${run.key}"
        // While the task waits for the user to handle it, guidance takes effect only after continuing, so the small line under the interjection says so clearly
        val paused = r.kind == CapsuleKind.NeedTakeover || r.kind == CapsuleKind.NeedConfirm ||
            r.kind == CapsuleKind.NeedAnswer || r.kind == CapsuleKind.NeedStep || r.kind == CapsuleKind.Held
        // The original words, then interjections made while in progress (carrying where they went, in the same wording as the chat page); the reply already finished before the interjection and interrupted by it is placed before it.
        // An interjection not yet handed to the model is placed after the answer being written (the same as the chat page, see steersAroundDraft)
        fun steer(n: SteerNote) = listOfNotNull(
            n.finished?.takeIf(String::isNotBlank)?.let { ThreadItem.Answer("$base-f${n.id}", it) },
            n.interrupted?.takeIf(String::isNotBlank)?.let { ThreadItem.Answer("$base-c${n.id}", it, cut = true) },
            ThreadItem.User("$base-s${n.id}", n.text, steerLabel(n.state, paused)),
        )
        val (joined, waiting) = steersAroundDraft(run.steers)
        val user = listOfNotNull(run.goal.takeIf(String::isNotBlank)?.let { ThreadItem.User("$base-u0", it) }) + joined.flatMap(::steer)
        val rest = when (val s = run.state) {
            is TaskState.Succeeded -> ended(base, CapsuleKind.Done, places, s.answer)
            is TaskState.Failed -> ended(base, CapsuleKind.Failed, places, s.reason)
            TaskState.Cancelled -> ended(base, CapsuleKind.Cancelled, places, "", pending = run.runId in summarizing)
            else -> {
                val note = if (places.isNotEmpty()) ThreadItem.Note("$base-n", appLine(places, r.kind), r.kind) else null
                val answer = when (val c = CapsuleCards.content(r)) {
                    is CardContent.Question -> ThreadItem.Answer("$base-a", c.prompt)
                    is CardContent.Confirm -> ThreadItem.Answer("$base-a", c.title + "\n" + c.body)
                    is CardContent.Takeover -> ThreadItem.Answer("$base-a", listOf(c.need, c.body).filter(String::isNotBlank).joinToString("\n"))
                    is CardContent.Held -> ThreadItem.Note("$base-a", c.why, r.kind)
                    else -> run.exchange?.draft?.takeIf(String::isNotBlank)
                        ?.let { ThreadItem.Answer("$base-a", it, streaming = true) }
                        // No text yet: say what is being done right now (the line has already been said when in an App)
                        ?: ThreadItem.Note("$base-a", r.line, r.kind).takeIf { note == null && r.line.isNotBlank() }
                }
                listOfNotNull(note, answer)
            }
        }
        return user + rest + waiting.flatMap(::steer)
    }

    /**
     * A finished turn: the line for when an App was operated (for pure chat there is a line only when it was not done or was stopped), then the full answer.
     * When [pending] the note after the stop is still being written: under that line there is a line "Organizing what was done...".
     */
    private fun ended(base: String, kind: CapsuleKind, places: List<String>, answer: String, pending: Boolean = false): List<ThreadItem> {
        val line = when {
            places.isNotEmpty() -> appLine(places, kind)
            kind == CapsuleKind.Failed -> CapsuleCards.status(kind)
            kind == CapsuleKind.Cancelled -> CapsuleCards.status(kind)
            else -> null
        }
        val text = answer.trim()
        return listOfNotNull(
            line?.let { ThreadItem.Note("$base-n", it, kind) },
            if (pending && text.isEmpty()) ThreadItem.Note("$base-s", StatusCopy.STOP_SUMMARIZING, kind) else null,
            text.takeIf(String::isNotEmpty)?.let { ThreadItem.Answer("$base-a", it) },
        )
    }

    /** The line a turn that operated an App is folded into: "Done · Messages, Shop", "Trains · Not done"; at most two places are listed. */
    fun appLine(places: List<String>, kind: CapsuleKind): String {
        val where = places.take(2).joinToString(tr(R.string.list_sep)) + if (places.size > 2) tr(R.string.and_more) else ""
        val mark = if (kind == CapsuleKind.Done) "✓ " else ""
        return "$mark$where · ${CapsuleCards.status(kind)}"
    }

    /** The Apps and sites this turn actually operated (the activity object is a package name or "Site domain"), de-duplicated in order; a package name becomes the App name. */
    fun places(acts: List<RunEvent.Activity>, appLabel: (String) -> String): List<String> =
        acts.mapNotNull { a ->
            val t = a.target?.trim().orEmpty()
            when {
                t.isSitePlace() -> t.siteHost().trim().ifEmpty { null }
                PACKAGE_NAME_RE.matches(t) -> appLabel(t)
                else -> null
            }
        }.distinct()

    /** The object of the web screen in the run record is written as "Site <domain>". */
}

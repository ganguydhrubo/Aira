package com.ganguydhrubo.aira.calls

import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.frontdesk.DeskBackground
import com.ganguydhrubo.aira.core.frontdesk.DeskPrompt
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskPhase
import com.ganguydhrubo.aira.core.frontdesk.DeskTools
import com.ganguydhrubo.aira.core.frontdesk.deskPhaseOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Where the question was delivered: a notification popped up (also in the conversation), only into the conversation (the notification could not be sent), or nowhere. */
enum class OwnerReach { Notified, InConversation, Unreachable }

/** The channel for asking the owner during a call: written into the conversation this call belongs to, and at the same time a notification that can be replied to directly is sent. */
interface OwnerAsk {
    /** Sends [question] to the owner; when the owner (in the conversation or in the notification) replies, [onReply] is called with the original text, and whichever comes first counts. */
    fun ask(question: String, onReply: (String) -> Unit): OwnerReach

    /** Withdraws the question not yet answered and its notification; a reply that arrives late no longer calls back. */
    fun cancel()
}

/**
 * The front desk in an AI call: the other end of the phone is a third party, so it has only one tool [DeskTools.ASK_OWNER] (ask the owner),
 * with no dispatching, adding, cancelling or query tools; the user's front-desk tool names are always unsupported here and never go through the user's front-desk executor.
 *
 * The owner's reply and the state of the owning task are given only to the model, to be retold by it, and are never read out to the other party as they are:
 * - A reply uses a [cue] (a hint that the model reads and then carries on speaking); if it was not spoken (interrupted) it is sent once more; if it was not spoken both times it is kept, and the model gets it as the result when it asks next time.
 * - When the protocol cannot take hints ([canCue] is false): replies are always kept, and both the ask result and the prompt say plainly that the reply will not arrive by itself and that the model must ask again to fetch it;
 *   asking again while there is still no reply gives still_waiting (not counted as busy). Replies not yet taken at hang-up are handed to [unrelayed] to be recorded in the call record.
 * - State: a standard call gets it every turn as a trailing note ([Companion.background]); a real-time call writes it into the prompt at the opening, and when it later changes it is pushed with [context] as background,
 *   and if it cannot be pushed it is only carried in the ask result.
 */
class PhoneDesk(
    private val ownerTask: () -> StateFlow<TaskState>?,
    private val ask: OwnerAsk,
    private val cue: (text: String, ended: (spoken: Boolean) -> Unit) -> Boolean = { _, _ -> false },
    private val context: (text: String) -> Boolean = { false },
    /** Whether this call's protocol can take hints ([cue]); when it cannot, the reply will not arrive by itself, and the model asks again to fetch it. See [canCue]. */
    private val canCue: Boolean = true,
    private val unrelayed: (reply: String) -> Unit = {},
) {
    private val lock = Any()
    private var pending = false
    private var closed = false
    /** The sentence the owner replied with that could not yet be handed to the model. */
    private var held: String? = null
    private val ended = CompletableDeferred<Unit>()

    suspend fun execute(name: String, args: JsonObject): JsonObject {
        if (name != DeskTools.ASK_OWNER) return status("unsupported")
        val question = (args["question"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            ?.take(MAX_QUESTION_CHARS)
        if (question.isNullOrEmpty()) return status("invalid_arguments")
        synchronized(lock) {
            if (closed) return unavailable()
            held?.let { reply ->
                held = null
                return result("owner_replied", "The owner has answered. Relay it to the caller in your own words; never read it out verbatim.") {
                    put("reply", reply)
                }
            }
            if (pending) {
                // When hints cannot be taken, asking again means coming to fetch the reply: if there is still no reply, it does not count as busy
                return if (canCue) result("busy", "Still waiting for the owner. Ask the caller to hold on a moment, or offer to get back to them.")
                else result("still_waiting", "No answer from the owner yet. Ask the caller to hold on a moment, or offer to get back to them; " +
                    "call ask_owner again a little later to collect the answer.")
            }
            pending = true
        }
        // Only the reply to this one question is accepted: once answered it is no longer accepted
        var answered = false
        val reach = ask.ask(question) { reply ->
            val relay = synchronized(lock) {
                if (closed || answered) return@synchronized false
                answered = true
                pending = false
                true
            }
            if (relay && reply.isNotBlank()) relay(reply.trim(), attemptsLeft = 2)
        }
        return when (reach) {
            OwnerReach.Unreachable -> {
                synchronized(lock) { pending = false }
                unavailable()
            }
            OwnerReach.Notified -> result("asked", "Tell the caller you are checking and will reply shortly. " + collectHint())
            OwnerReach.InConversation -> result("asked", "The owner may not see this right away. Tell the caller you have " +
                "passed the question on; if no answer comes during this call, say the owner will get back to them. " + collectHint())
        }
    }

    /** How the reply arrives: when hints can be taken it is sent as a hint; when they cannot, the model must ask again by itself to fetch it. */
    private fun collectHint() = if (canCue) "The owner's answer will reach you as a note; relay it in your own words."
    else "The owner's answer will NOT arrive by itself: call ask_owner again to collect it when the caller is waiting " +
        "or after a short while, then relay it in your own words."

    /** The state of the task this call belongs to right now, in one sentence; null when there is no owning task. */
    fun ownerTaskLine(): String? = renderOwnerTask(ownerTask()?.value)

    /**
     * Real-time call: the opening state is already written into the prompt, and when the state later changes (the change from doing to done, not every step) it is pushed as one line of background, without making the model speak for it.
     * It returns only after [close].
     */
    suspend fun pushOwnerTaskChanges() {
        val flow = ownerTask() ?: return
        coroutineScope {
            val watcher = launch {
                flow.map { renderOwnerTask(it) }.distinctUntilChanged().drop(1).collect { line ->
                    if (line != null && !isClosed()) context(CUE_MARK + line)
                }
            }
            ended.await()
            watcher.cancel()
        }
    }

    /** Call ended: the pending question and notification are withdrawn and a late reply is no longer forwarded in; replies not yet handed to the model are recorded in the call record. */
    fun close() {
        val left = synchronized(lock) {
            if (closed) return
            closed = true
            pending = false
            held.also { held = null }
        }
        ask.cancel()
        ended.complete(Unit)
        left?.let(unrelayed)
    }

    private fun isClosed() = synchronized(lock) { closed }

    private fun relay(reply: String, attemptsLeft: Int) {
        if (attemptsLeft <= 0) return hold(reply)
        if (isClosed()) return unrelayed(reply)
        if (!canCue) return hold(reply)
        val accepted = cue(replyCue(reply)) { spoken -> if (!spoken) relay(reply, attemptsLeft - 1) }
        // The protocol has no hint input: resending is no use, so it is left for the next ask
        if (!accepted) hold(reply)
    }

    private fun hold(reply: String) {
        val stored = synchronized(lock) {
            if (closed) false else { held = reply; true }
        }
        if (!stored) unrelayed(reply)
    }

    private fun status(value: String) = buildJsonObject { put("status", value) }

    private fun result(status: String, next: String, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("status", status)
        extra()
        put("next", next)
        ownerTaskLine()?.let { put("owner_task", it) }
    }

    private fun unavailable() = result("unavailable",
        "The owner can't be reached right now. Don't commit to anything; offer to get back to the caller later.")

    companion object {
        /** The beginning of a hint: tells the model this is not what the other party said and it must not be read out. */
        const val CUE_MARK = "[Hint from Aira to you, not something the other party said, do not read it aloud] "
        const val OWNER_TASK_PREFIX = "The task this call belongs to: "
        const val MAX_QUESTION_CHARS = 300

        /** The hint that hands the owner's reply to the model. */
        fun replyCue(reply: String): String = CUE_MARK + "The owner replied to your earlier request: \"" + reply + "\". Tell the other party briefly in your own words."

        /** The trailing note of a standard call: the current state of [owner] is taken once before each model call, and does not go into the system prompt (which keeps the cache prefix). */
        fun background(owner: StateFlow<TaskState>): DeskBackground = DeskBackground { renderOwnerTask(owner.value) }

        fun renderOwnerTask(state: TaskState?): String? = state?.let {
            OWNER_TASK_PREFIX + when (deskPhaseOf(it)) {
                DeskTaskPhase.Running -> "In progress"
                DeskTaskPhase.Queued -> "Queued"
                DeskTaskPhase.NeedsYou -> "Waiting for the owner"
                DeskTaskPhase.Done -> "Done"
                DeskTaskPhase.Failed -> "Did not work out"
                DeskTaskPhase.Cancelled -> "Cancelled"
            }
        }

        /**
         * The system prompt of the call: the existing call prompt ([phonePrompt], with the call rules and this task) comes first and the front-desk instructions after.
         * [openingOwnerTask] is given only for a real-time call (the task state at the opening); the state of a standard call goes in the trailing note, and the prompt stays byte-identical.
         */
        fun systemPrompt(phonePrompt: String, task: CallTaskBrief?, openingOwnerTask: String?, canCue: Boolean = true): String {
            val brief = buildString {
                append(task?.let { "Goal: " + it.goal } ?: "No specific goal was given for this call.")
                task?.questions?.takeIf { it.isNotEmpty() }?.let { append("\nMust-ask items: ").append(it.joinToString("; ")) }
                openingOwnerTask?.let { append('\n').append(it) }
                append('\n').append(if (canCue) RELAY_BY_CUE else RELAY_BY_ASKING)
            }
            return phonePrompt + "\n\n" + DeskPrompt.phone(brief, POLICY)
        }

        private const val POLICY = "The call rules and authorisation limits above take precedence; when in conflict with the text above, follow the stricter one."

        /**
         * Whether this call can hand a hint to the model so it carries on speaking: a standard call (a turn recorded into the model history) and a real-time protocol that can add a system text item (adding one and then asking it to reply) can;
         * a duplex dialogue protocol can hand the model only the speech_text_buffer that is read out as it is, and cannot. Kept consistent with each session's sendCue.
         */
        fun canCue(standard: Boolean, protocol: CallVoiceProtocol): Boolean = standard || protocol == CallVoiceProtocol.OPENAI_REALTIME

        /** A call that can take hints: the reply arrives by itself. */
        const val RELAY_BY_CUE = "The owner's reply will reach you as a hint starting with \"[Hint from Aira to you...]\": tell the other party in your own words and do not read the hint aloud."

        /** A call that cannot take hints: the reply does not arrive by itself, and it must be asked for again to fetch it. */
        const val RELAY_BY_ASKING = "The owner's reply will not reach you by itself: after asking, when the other party is waiting or after a while, call ask-the-owner once more to fetch it;" +
            "if the result is owner_replied, tell the other party in your own words; if it is still_waiting, ask the other party to wait a moment or say you will get back to them."
    }
}

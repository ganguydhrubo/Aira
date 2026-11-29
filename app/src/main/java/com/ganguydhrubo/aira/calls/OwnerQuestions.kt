package com.ganguydhrubo.aira.calls

import com.ganguydhrubo.aira.core.agent.Turn
import com.ganguydhrubo.aira.frontdesk.DeskNotifier
import java.util.UUID

/**
 * Questions asked to the owner in a call that are not yet answered, one copy for the whole process: the question is written into the conversation this call belongs to (if there is one), and the owner says the next sentence in the conversation or replies in the notification,
 * whichever comes first counts, and the question is then cleared. The answer is also recorded into the conversation as a record. A call with no owning conversation can only be answered from the notification.
 * The conversation is written with the one-line kind the front desk's fallback write-back uses ([DeskNotifier.STATUS]), which in the conversation is a normal reply.
 */
class OwnerQuestions(
    private val write: (conversationId: String, turn: Turn) -> Unit,
    private val askedLine: (question: String, notified: Boolean) -> String,
    private val answeredLine: () -> String,
    private val withdrawnLine: () -> String,
) {
    class Handle(val token: String, val conversationId: String?, val question: String)

    private class Entry(val handle: Handle, val onAnswer: (String) -> Unit)

    private val open = LinkedHashMap<String, Entry>()

    /** Registers a question; [notified] false means the notification could not be sent, and the line in the conversation also reminds to turn it on. */
    fun open(conversationId: String?, question: String, notified: Boolean, onAnswer: (String) -> Unit): Handle {
        val handle = Handle(UUID.randomUUID().toString(), conversationId, question)
        synchronized(open) { open[handle.token] = Entry(handle, onAnswer) }
        conversationId?.let { write(it, Turn(userText = "", outcome = askedLine(question, notified), status = DeskNotifier.STATUS)) }
        return handle
    }

    /** The question not yet answered; null when answered or withdrawn. */
    fun question(token: String): String? = synchronized(open) { open[token]?.handle?.question }

    /** One answered in the notification; returns false when it does not match (already answered or withdrawn) or the reply is empty. */
    fun answer(token: String, text: String): Boolean {
        val reply = text.trim().takeIf { it.isNotEmpty() } ?: return false
        val entry = synchronized(open) { open.remove(token) } ?: return false
        deliver(entry, reply)
        return true
    }

    /** The user sent a sentence in conversation [conversationId]: if there is a waiting question there it counts as the answer (the most recently asked one) and true is returned; otherwise false, and it is handled as usual. */
    fun answerIn(conversationId: String, text: String): Boolean {
        val reply = text.trim().takeIf { it.isNotEmpty() } ?: return false
        val entry = synchronized(open) {
            open.values.lastOrNull { it.handle.conversationId == conversationId }?.also { open.remove(it.handle.token) }
        } ?: return false
        deliver(entry, reply)
        return true
    }

    /** Quietly withdraws it (used when it is replaced by a newly asked one: the new question's line is already written into the conversation). */
    fun cancel(token: String) {
        synchronized(open) { open.remove(token) }
    }

    /**
     * The call hung up and the question is not yet answered: it is withdrawn and a "withdrawn" line is added in the owning conversation, so the owner does not go and answer a question nobody is waiting for,
     * and a late reply also has context (what is typed in the conversation afterwards is handed to the front desk as usual). One already answered or withdrawn is not written again.
     */
    fun withdraw(token: String) {
        val entry = synchronized(open) { open.remove(token) } ?: return
        entry.handle.conversationId?.let { write(it, Turn(userText = "", outcome = withdrawnLine(), status = DeskNotifier.STATUS)) }
    }

    private fun deliver(entry: Entry, reply: String) {
        entry.handle.conversationId?.let { write(it, Turn(userText = reply, outcome = answeredLine(), status = DeskNotifier.STATUS)) }
        entry.onAnswer(reply)
    }
}

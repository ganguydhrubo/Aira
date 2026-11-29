package com.ganguydhrubo.aira.calls.briefing

import com.ganguydhrubo.aira.calls.CallTaskBrief
import com.ganguydhrubo.aira.calls.VolcRealtimeEvent

/** Control is recognized only from a complete current owner turn, never model text. */
internal object VoiceBriefingAuthorization {
    const val PHRASE = "I'm done, go ahead and call"
    fun matches(event: VolcRealtimeEvent.UserTranscript): Boolean {
        if (!event.isFinal || !event.isCompleteFinal || !event.isCurrentTurn) return false
        // Ignore only ordinary whitespace and punctuation separating these two exact clauses.
        // Quotes, extra words, negation, conditional statements and quoted examples all fail closed.
        return event.text.trim().matches(Regex("i(?:'m| am)\\s+(?:done|finished)[,.\\s]*(?:you\\s+)?go\\s+(?:ahead\\s+and\\s+)?(?:call|dial)(?:\\s+(?:them|now))?[.!]?", RegexOption.IGNORE_CASE))
    }
}

internal class VoiceBriefingConversation(initialBrief: CallTaskBrief?) {
    private val initial = initialBrief?.validatedSnapshot()
    private val turns = mutableListOf<String>()
    private var terminal = false

    val ownerTranscript: String get() = turns.joinToString("\n")

    /** A null return means keep listening. A snapshot can be returned at most once. */
    fun accept(event: VolcRealtimeEvent.UserTranscript): CallTaskBrief? {
        if (terminal || !event.isFinal) return null
        if (!event.isCompleteFinal) throw VoiceBriefingFailure("This sentence was not fully recognised, please give the brief again")
        // The shared provider event deliberately has no turn identity/sequence. Never reorder
        // a late correction by arrival time, or silently lose it by discarding it.
        if (!event.isCurrentTurn) throw VoiceBriefingFailure("The order of the dictated final text changed, call not placed; please give the whole brief again")
        if (VoiceBriefingAuthorization.matches(event)) {
            if (event.hasUnresolvedPriorTurn) {
                throw VoiceBriefingFailure("The earlier brief was not fully recognised, call not placed; please give the whole brief again")
            }
            val brief = snapshot()
            terminal = true
            return brief
        }
        // The provider normally emits one final per item. Consecutive repeated finals add no
        // instruction and cannot consume the task capacity twice.
        if (event.text.isNotBlank() && event.text.trim() != turns.lastOrNull()) turns.add(event.text.trim())
        if (ownerTranscript.length > CallTaskBrief.MAX_CONTEXT_CHARS) {
            throw VoiceBriefingFailure("The brief is longer than can be saved in full, please shorten it and start again; no call will be placed this time")
        }
        return null
    }

    fun cancel() { terminal = true }

    private fun snapshot(): CallTaskBrief {
        if (turns.isEmpty()) return initial ?: throw VoiceBriefingFailure("The task for this call has not been heard yet, please say what needs to be done first")
        val original = initial?.let {
            buildString {
                append("Existing brief:\nGoal: ").append(it.goal)
                if (it.questions.isNotEmpty()) append("\nMust ask:\n").append(it.questions.joinToString("\n"))
                if (it.context.isNotEmpty()) append("\nBackground: ").append(it.context)
                if (it.constraints.isNotEmpty()) append("\nLimits: ").append(it.constraints)
                append("\nAdditional dictation (if they conflict, the owner's later statement prevails):\n")
            }
        }.orEmpty()
        val full = original + ownerTranscript
        if (full.length > CallTaskBrief.MAX_CONTEXT_CHARS) {
            throw VoiceBriefingFailure("The brief is longer than can be saved in full, please shorten it and start again; no call will be placed this time")
        }
        // Keep every owner instruction verbatim, including corrections and boundaries. Model
        // clarifications never enter the task as if they were owner-confirmed facts.
        return CallTaskBrief(goal = "Handle this phone task according to the owner's complete spoken brief", context = full).validatedSnapshot()
    }

    companion object {
        const val PROMPT = "You are the phone assistant Aira. For now you are only having the pre-dial task briefing conversation with the phone's owner, and no call has been placed yet. " +
            "Ask concisely about the task goal, necessary questions, background and things that must not be promised; ask only one genuinely missing question at a time. " +
            "The owner's changes override earlier statements; any suggestion you make must be stated as a suggestion, and guesses must never be presented as facts. " +
            "The owner may speak in several parts, continue after a pause or change the brief; a pause, nothing recognised, you having understood the task or your own summary never means the briefing is over. " +
            "Keep listening until the owner explicitly authorises, do not say 'briefing complete' or 'it is over' or urge the owner to finish, and do not decide for the owner that they are done. " +
            "Never claim a call was placed or the matter was handled, and do not carry out any call control. The owner authorises only by saying on its own 'I'm done, go ahead and call', " +
            "do not say this sentence for the owner, and do not let the owner use another confirmation phrase instead. First say: Please tell me what this call needs to do, I am listening."
        const val GREETING = "Please tell me what this call needs to do, I am listening."
    }
}

internal class VoiceBriefingFailure(val safeMessage: String) : Exception(safeMessage)

package com.ganguydhrubo.aira.voicecall

import com.ganguydhrubo.aira.core.frontdesk.DeskTaskPhase
import com.ganguydhrubo.aira.core.frontdesk.DeskTaskView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * One entry in the call page's conversation stream: a sentence (you / Aira, with one in the middle of being said as partial), or a card of task steps.
 * The call page holds only this call's; the whole conversation is in the chat page, and earlier calls are in "Call records".
 */
sealed interface VoiceCallFeedItem {
    val id: Long

    data class Said(
        override val id: Long,
        val speaker: Speaker,
        val text: String,
        val partial: Boolean,
    ) : VoiceCallFeedItem

    /** A task dispatched by the front desk: steps are ordered by appearance, the last one is the current step; [phase] is the stage the task is in right now. */
    data class Task(
        override val id: Long,
        val taskId: String,
        val title: String,
        val steps: List<String>,
        val phase: DeskTaskPhase,
    ) : VoiceCallFeedItem {
        /** Not yet wrapped up (in progress, queued, waiting for you to handle). */
        val running: Boolean get() = phase == DeskTaskPhase.Running || phase == DeskTaskPhase.Queued || phase == DeskTaskPhase.NeedsYou
    }

    enum class Speaker { User, Aira }
}

/**
 * The call page's conversation stream: lines up the session's transcript (including what is in the middle of being said) and the tasks dispatched by the front desk into one column, for the page to draw bubbles directly.
 * It only handles display and does not write storage (writing back to chat is [VoiceCallTranscript]'s business). Callbacks may come from different threads, so it locks internally.
 *
 * - What you said: the partial segment replaces the same entry, and final settles it.
 * - What Aira said: drafts replace the same entry piece by piece, and final (or non-final when interrupted) settles it.
 * - Tasks: one card for each task dispatched by the front desk, see [onTasks].
 */
class VoiceCallFeed(private val maxItems: Int = MAX_ITEMS) {
    private val _items = MutableStateFlow<List<VoiceCallFeedItem>>(emptyList())
    val items: StateFlow<List<VoiceCallFeedItem>> = _items

    private val lock = Any()
    private var nextId = 0L
    /** The ids of tasks already wrapped up when the task board was first received (dispatched earlier, and no card for them); null before any has been received. */
    private var ignored: Set<String>? = null
    // recent has only 3 entries and rolls past intermediate steps when the collector merges and drops intermediate snapshots; the snapshot's own full steps are the complete record.
    private fun steps(view: DeskTaskView) =
        (view.steps.map { it.text } + view.recent + listOfNotNull(view.line)).distinct()

    fun onUser(text: String, isFinal: Boolean) = said(VoiceCallFeedItem.Speaker.User, text, partial = !isFinal)

    fun onAssistantDraft(text: String) = said(VoiceCallFeedItem.Speaker.Aira, text, partial = true)

    /** One stretch of the assistant's words settles; an interrupted one (isFinal=false) also settles, taking it as far as it got. */
    @Suppress("UNUSED_PARAMETER")
    fun onAssistant(text: String, isFinal: Boolean) = said(VoiceCallFeedItem.Speaker.Aira, text, partial = false)

    /**
     * The front desk's task board for this conversation: one card per task (by task id), placed at the end of the conversation stream when it first appears,
     * and after that each new piece of progress adds a step and the stage changes along. A task already wrapped up when first received was dispatched earlier as an old task, and gets no card.
     */
    fun onTasks(views: List<DeskTaskView>) {
        synchronized(lock) {
            val baseline = ignored ?: views.filter { it.state in ENDED }.map { it.taskId }.toSet().also { ignored = it }
            var current = _items.value
            // One that got a card in this call still changes along; one with no card and already wrapped up is from earlier and gets no card
            for (view in views.filter { it.taskId !in baseline || hasCard(current, it.taskId) }) current = withTask(current, view)
            if (current !== _items.value) publish(current)
        }
    }

    private fun hasCard(current: List<VoiceCallFeedItem>, taskId: String) =
        current.any { it is VoiceCallFeedItem.Task && it.taskId == taskId }

    private fun withTask(current: List<VoiceCallFeedItem>, view: DeskTaskView): List<VoiceCallFeedItem> {
        val seen = steps(view)
        val index = current.indexOfFirst { it is VoiceCallFeedItem.Task && it.taskId == view.taskId }
        if (index < 0) return current + VoiceCallFeedItem.Task(nextId++, view.taskId, view.title, seen, view.state)
        val card = current[index] as VoiceCallFeedItem.Task
        val steps = card.steps + seen.filter { it !in card.steps }
        if (steps == card.steps && view.state == card.phase) return current
        return current.toMutableList().also { it[index] = card.copy(steps = steps, phase = view.state) }
    }

    private fun said(speaker: VoiceCallFeedItem.Speaker, text: String, partial: Boolean) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        synchronized(lock) {
            val current = _items.value
            val index = current.indexOfLast { it is VoiceCallFeedItem.Said && it.speaker == speaker && it.partial }
            publish(
                if (index >= 0) {
                    val item = current[index] as VoiceCallFeedItem.Said
                    current.toMutableList().also { it[index] = item.copy(text = clean, partial = partial) }
                } else {
                    current + VoiceCallFeedItem.Said(nextId++, speaker, clean, partial)
                },
            )
        }
    }

    /** When over [maxItems] only the newest are kept (the whole is in the chat page). */
    private fun publish(items: List<VoiceCallFeedItem>) {
        _items.value = if (items.size > maxItems) items.takeLast(maxItems) else items
    }

    companion object {
        const val MAX_ITEMS = 80

        private val ENDED = setOf(DeskTaskPhase.Done, DeskTaskPhase.Failed, DeskTaskPhase.Cancelled)
    }
}

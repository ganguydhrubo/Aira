package com.ganguydhrubo.aira.memory

import android.content.Context
import com.ganguydhrubo.aira.chat.ConversationStore
import com.ganguydhrubo.aira.chat.ui.LearningActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Buttons for memory and skill hints on the result card; they act on the same in-process memory and personal skills ([memory]); reads and writes are on a background thread. */
class AppLearningActions(private val context: Context, private val memory: MemoryRuntime) : LearningActions {
    private val store get() = memory.store()
    private val skills get() = memory.skills()

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    override suspend fun undo(token: String) = io { store.undo(token) }
    override suspend fun approve(pendingId: String) = io { store.approve(pendingId) }
    override suspend fun forget(memoryId: String) = io { store.forget(memoryId).isSuccess }
    override fun viewSkill(draftId: String) = memory.requestOpen(MemoryOpen(draftId))
    // On restore, clear the old result, so the next little hiccup does not get it disabled again straight away
    override suspend fun restoreSkill(name: String) {
        io { skills.update(name) {
            it.copy(status = it.restoredStatus(), outcomes = emptyList())
        } }
    }
    override suspend fun deleteSkill(name: String) = io { skills.remove(name) }
    override suspend fun save(notes: RunNotes) {
        memory.publish(notes)
        io {
            runCatching {
                ConversationStore.shared(context).updateTurn(notes.conversationId, notes.runId) {
                    it.copy(memoryNotes = notes.memoryNotes, usedMemory = notes.usedMemory, skillNotes = notes.skillNotes)
                }
            }
        }
    }
}

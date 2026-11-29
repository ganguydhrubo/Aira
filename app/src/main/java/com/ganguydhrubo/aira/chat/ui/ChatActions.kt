package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.memory.RunNotes

/** What the UI can do with the task service; implemented by TaskService on a real device, and swapped for call recording in tests. */
interface TaskActions {
    fun start(goal: String, conversationId: String)
    /** A message inserted into a running task in its conversation; [messageId] is used to track where the message goes. */
    fun steer(conversationId: String, messageId: String, text: String) = start(text, conversationId)
    /** Queue the next one in this conversation while a task is running; persisted first, and returns false on failure. When [startIfIdle] is false it only writes to disk and does not start ahead of the original task. */
    fun enqueueFollowUp(conversationId: String, messageId: String, text: String, startIfIdle: Boolean = true): Boolean {
        start(text, conversationId)
        return true
    }
    /** Cancel a queued item that has not started; returns false if it has already started. */
    fun cancelFollowUp(conversationId: String, messageId: String): Boolean = false
    /** When this conversation is opened, take out the next one queued under it with no task running, and start it. */
    fun drainFollowUps(conversationId: String) {}
    fun withdrawSteer(conversationId: String, messageId: String): Boolean = false
    fun cancel()
    fun resume()
    fun takeOver()
    fun handBack()
    fun finishedMyself()
    fun skip()
    fun answer(text: String)
    /** [key] is the declaration this card belongs to. */
    fun approve(key: Int)
    fun decline(key: Int)
    /** With parallel tasks, make the service show the task of this conversation (display only: the outward state flow follows it). */
    fun show(conversationId: String) {}

    // With parallel tasks, in-app buttons carry the conversation on screen and act only on the tasks of that conversation; if it has no task any more the action is void. The default is the same as the version without a conversation.
    fun cancelIn(conversationId: String) = cancel()
    fun resumeIn(conversationId: String) = resume()
    fun takeOverIn(conversationId: String) = takeOver()
    fun handBackIn(conversationId: String) = handBack()
    fun finishedMyselfIn(conversationId: String) = finishedMyself()
    fun skipIn(conversationId: String) = skip()
    fun answerIn(conversationId: String, text: String) = answer(text)
    fun approveIn(conversationId: String, key: Int) = approve(key)
    fun declineIn(conversationId: String, key: Int) = decline(key)
    /** Toggle the sound of the current app of this conversation task (restore/mute again); does nothing if there is no task. */
    fun togglePipSoundIn(conversationId: String) {}
}

/** Buttons for memory and skill notices on a result card; implemented on a real device by the memory store and personal skills (reads and writes on a background thread), and swapped for call recording in tests. */
interface LearningActions {
    suspend fun undo(token: String): Boolean
    suspend fun approve(pendingId: String): Boolean
    /** When the undo token is no longer valid (after a restart), "No" directly deletes that pending approval entry. */
    suspend fun forget(memoryId: String): Boolean
    fun viewSkill(draftId: String)
    suspend fun restoreSkill(name: String)
    suspend fun deleteSkill(name: String)
    /** The notice changed (the row was removed after undo or approval): save it into the conversation and notify the UI. */
    suspend fun save(notes: RunNotes)
}

package com.ganguydhrubo.aira.personal

import android.graphics.Bitmap
import android.util.AtomicFile
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.capsule.previewFrames
import com.ganguydhrubo.aira.capsule.sameFrame
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.learn.memory.*
import com.ganguydhrubo.aira.core.model.ModelRole
import com.ganguydhrubo.aira.core.model.ModelSession
import com.ganguydhrubo.aira.core.personal.*
import com.ganguydhrubo.aira.core.run.RunPhase
import com.ganguydhrubo.aira.takeover.Takeover
import com.ganguydhrubo.aira.task.TaskRun
import com.ganguydhrubo.aira.task.TaskService
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

class FilePersonalStore(file: File) : PersonalStore {
    private val atomic = AtomicFile(file)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _state = MutableStateFlow(
        if (!file.exists() && !File(file.path + ".bak").exists()) PersonalState()
        else runCatching { decodePersonalState(json, atomic.openRead().bufferedReader().use { it.readText() }) }
            .getOrElse {
                // Preserve the corrupt input for recovery, never silently overwrite the only copy.
                file.copyTo(File(file.path + ".unreadable-" + System.currentTimeMillis()), overwrite = false)
                PersonalState(messages = listOf(PersonalMessage(UUID.randomUUID().toString(), "assistant",
                    "Chat history cannot be read right now. A backup of the original file has been kept. You can continue chatting; please keep the backup for recovery.", System.currentTimeMillis(), error = true, systemType = "history_unreadable")))
            }
    )
    override val state = _state.asStateFlow()

    @Synchronized override fun update(change: (PersonalState) -> PersonalState) {
        val next = change(_state.value)
        if (next == _state.value) return
        val stream = atomic.startWrite()
        try {
            stream.write(json.encodeToString(next).toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
        _state.value = next
    }
}

internal data class PersonalPhonePreview(val conversationId: String, val frame: Bitmap)

/** Process-owned chat coordinator; execution/approvals/recovery remain with TaskService. */
class PersonalRuntime(private val app: AiraApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val store = FilePersonalStore(File(app.filesDir, "personal/main-v1.json"))
    private val replays by lazy { PersonalReplayStore(File(app.filesDir, "personal/replays")) }
    private val actions = object : PersonalActions {
        override fun start(conversationId: String, goal: String) {
            app.conversations.setTitle(conversationId, goal.take(50))
            TaskService.start(app, goal, conversationId)
        }
        override fun revise(conversationId: String, instruction: String): String {
            val run = app.taskState.run(conversationId) ?: error("The task is not ready or has already ended. Please check the task details first.")
            require(run.state.value !is TaskState.Terminal) { "The task has ended. Please give a clear new task." }
            run.steer(instruction)
            return "The addition was passed to the original task."
        }
        override fun cancel(conversationId: String): String {
            val run = app.taskState.run(conversationId) ?: throw PersonalSystemException("stop_not_ready", "The task is not ready or has already ended. Open the task to check its details.")
            TaskService.cancel(app, run.key)
            return "Stop requested; waiting for the execution service to report the current progress."
        }
        override fun remember(text: String, quote: String): String {
            require(app.memory.settings().switches.value.useMemory) { "Memory is turned off. You can turn it on under Memory and skills." }
            require(Regex("remember|make a note|note down|write down|don't forget|do not forget|keep in mind|memorize", RegexOption.IGNORE_CASE).containsMatchIn(quote)) { "Only content that is explicitly asked to be remembered is stored in long-term memory." }
            val source = MemorySource("user_said", quote.take(4000), "personal-main", System.currentTimeMillis())
            val result = app.memory.store().add(MemoryKind.preference, text, emptyList(), source).getOrThrow()
            return "Saved: " + result.item.content
        }
        override fun memory(): String {
            if (!app.memory.settings().switches.value.useMemory) return "The user turned off long-term memory."
            return personalMemoryText(app.memory.store().items.value)
        }
    }
    val agent = PersonalAgent(store, scope, { app.tasks.modelFactory(app, ModelSession.of("personal-main")) }, actions)
    private val _error = MutableStateFlow<Throwable?>(null)
    val error = _error.asStateFlow()
    fun clearError() { _error.value = null }
    val state get() = agent.state

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun phonePreview(conversationIds: List<String>) = app.taskState.runs.flatMapLatest { runs ->
        val sources = conversationIds.mapNotNull { id ->
            runs.firstOrNull { it.conversationId == id }?.phoneFrames?.map { frame ->
                frame?.let { PersonalPhonePreview(id, it) }
            }
        }
        if (sources.isEmpty()) flowOf(null) else combine(sources) { previews -> previews.firstOrNull { it != null } }
    }

    internal suspend fun replayFrames(conversationId: String) = withContext(Dispatchers.IO) {
        replays.frames(conversationId)
    }

    init {
        scope.launch {
            while (isActive) {
                try { refresh() } catch (e: CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("PersonalAgent", "task refresh failed", e) }
                delay(if (state.value.tasks.any { !it.terminal }) 900L else 5000L)
            }
        }
        scope.launch {
            val recordingJobs = mutableMapOf<String, Job>()
            val activeIds = state.map { snapshot ->
                snapshot.tasks.filterNot { it.terminal }.mapTo(mutableSetOf()) { it.conversationId }
            }.distinctUntilChanged()
            combine(app.taskState.runs, activeIds) { runs, ids ->
                runs.filter { it.conversationId in ids }
            }.distinctUntilChanged().collect { runs ->
                val keys = runs.mapTo(mutableSetOf()) { it.key }
                recordingJobs.keys.filterNot { it in keys }.forEach { recordingJobs.remove(it)?.cancelAndJoin() }
                runs.forEach { run -> recordingJobs.getOrPut(run.key) { scope.launch { record(run) } } }
            }
        }
    }

    private suspend fun record(run: TaskRun) {
        val id = run.conversationId
        replays.begin(id)
        try {
            run.phoneFrames.filterNotNull().previewFrames(intervalMs = 500, same = ::sameFrame).collect { frame ->
                if (run.takeoverStage.value != Takeover.Stage.HandedOver && run.phoneFrames.value != null && !frame.isRecycled) {
                    val bytes = ByteArrayOutputStream()
                    if (frame.compress(Bitmap.CompressFormat.JPEG, 55, bytes)) replays.append(id, bytes.toByteArray())
                }
            }
        } finally {
            replays.end(id)
        }
    }
    private val submit = Mutex()
    suspend fun send(text: String) = submit.withLock { withContext(Dispatchers.IO) { agent.send(text) } }
    fun stop(id: String) {
        scope.launch {
            runCatching {
                val task = state.value.tasks.firstOrNull { it.id == id }
                    ?: throw PersonalSystemException("stop_not_ready", "The task is not ready or has already ended. Open the task to check its details.")
                actions.cancel(task.conversationId)
            }.onFailure { _error.value = it }
        }
    }

    private fun refresh() {
        state.value.tasks.filter { it.needsRefresh }.forEach { task ->
            val turns = app.conversations.turns(task.conversationId)
            val turn = turns.lastOrNull()
            if (turn != null) {
                val status = when (turn.status) {
                    "cancelled" -> "cancelled"
                    "failed" -> "failed"
                    else -> if (turn.result == "partial") "partial" else if (turn.result == "not_possible") "failed" else "completed"
                }
                agent.updateTask(task.id, status, result = turn.outcome, resultSystemType = turn.outcomeSystemType)
            } else {
                val run = app.taskState.run(task.conversationId)
                val current = run?.state?.value
                val pair = when (current) {
                    is TaskState.Running -> "running" to (current.narration ?: current.reason ?: current.note)
                    is TaskState.WaitingInput -> "needs_you" to current.prompt
                    is TaskState.WaitingConfirmation -> "needs_you" to "Your confirmation is needed. Open the task to respond."
                    is TaskState.WaitingTakeover -> "needs_you" to current.message
                    is TaskState.Held -> (if (current.reason.queued) "queued" else "paused") to current.reason.why
                    is TaskState.Terminal -> "finishing" to "Saving the result"
                    else -> "queued" to "Waiting to start"
                }
                val persisted = app.runStore.all().lastOrNull { it.threadId == task.conversationId }
                if (run == null && persisted?.phase == RunPhase.Interrupted) {
                    agent.updateTask(task.id, "failed", result = "The previous run was interrupted. Chat and task records have been preserved, and you can explain the request again.", resultSystemType = "task_interrupted")
                } else if (run == null && persisted?.phase == RunPhase.Ended && persisted.reply != null) {
                    agent.updateTask(task.id, if (persisted.runSucceeded == true) "completed" else "failed", result = persisted.reply)
                } else agent.updateTask(task.id, pair.first, pair.second, detailSystemType = when (current) {
                    is TaskState.WaitingConfirmation -> "wait_confirmation"
                    is TaskState.Terminal -> "saving"
                    null, TaskState.Idle -> "waiting"
                    else -> null
                })
            }
        }
    }
}

/**
 * Long-term memory shown to the personal assistant: pinned first, newer first, at most [PERSONAL_MEMORY_ITEMS] items and [max] characters.
 * Packed whole item by item: when the next one does not fit, stop there and never cut an item in the middle. Items that Aira inferred itself were not said by the user, so the mark goes at the very front of the item --
 * if it went at the back, the item that happens to be cut would keep only its content and lose this one note of its source.
 */
internal fun personalMemoryText(items: List<MemoryItem>, max: Int = PERSONAL_MEMORY_CHARS): String {
    val out = StringBuilder()
    for (m in items.filter { it.status == MemoryStatus.active }
        .sortedWith(compareByDescending<MemoryItem> { it.pinned }.thenByDescending { it.updatedAt }).take(PERSONAL_MEMORY_ITEMS)) {
        val line = if (m.source.type == MemoryContext.INFERRED) PERSONAL_INFERRED_MARK + m.content else m.content
        if (out.length + line.length + 1 > max) break
        if (out.isNotEmpty()) out.append('\n')
        out.append(line)
    }
    return out.toString()
}

internal const val PERSONAL_INFERRED_MARK = "(Aira's own inference, not stated by the user)"
private const val PERSONAL_MEMORY_ITEMS = 40
private const val PERSONAL_MEMORY_CHARS = 6500
